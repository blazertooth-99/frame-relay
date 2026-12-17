package com.camflow.core.upload

import com.camflow.core.data.db.EventDao
import com.camflow.core.data.db.PhotoDao
import com.camflow.core.data.db.PhotoItemEntity
import com.camflow.core.data.db.UploadStatus
import com.camflow.core.imaging.ExportResult
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock

const val MAX_CONCURRENT_UPLOADS: Int = 3

sealed interface UploadPoolError {
    data object None : UploadPoolError
    data object AuthExpired : UploadPoolError
    data object DriveQuotaFull : UploadPoolError
    data class NetworkOffline(val pendingCount: Int) : UploadPoolError
}

data class UploadPoolState(
    val activeUploads: Map<Long, UploadChunkProgress> = emptyMap(),
    val isPaused: Boolean = false,
    val poolError: UploadPoolError = UploadPoolError.None,
    val autoCleanupSuppressed: Boolean = false,
) {
    val isAutoCleanupSuppressed: Boolean
        get() = autoCleanupSuppressed
}

/**
 * Strict FIFO 3-slot upload pool backed by [Semaphore(3)] ordered by `createdAtMillis ASC`.
 *
 * Key guarantees:
 * - Strictly at most 3 concurrent uploads; item #4+ remains `PENDING`.
 * - Atomic `photoDao.markUploading(id)` claim prevents double-dispatching.
 * - On failure: persists `uploadSessionUri` + `uploadedBytes`, releases semaphore slot IMMEDIATELY
 *   so the other 2 slots stay unblocked, schedules exponential backoff (5s -> 15s -> 30s) outside
 *   the semaphore, and triggers WorkManager fallback.
 * - On 401: attempts 1 silent token refresh; if refresh fails, pauses pool with [UploadPoolError.AuthExpired]
 *   without burning retries.
 * - On 403 `storageQuotaExceeded`: pauses pool with [UploadPoolError.DriveQuotaFull] and sets
 *   `autoCleanupSuppressed = true` so local files remain protected.
 * - On MD5 mismatch: clears `uploadSessionUri` and `uploadedBytes` for clean restart.
 */
class FifoUploadCoordinator(
    private val photoDao: PhotoDao,
    private val eventDao: EventDao,
    private val tokenProvider: DriveTokenProvider,
    private val uploader: DriveFileUploader,
    private val scope: CoroutineScope,
    private val exportForUpload: suspend (PhotoItemEntity) -> ExportResult,
    private val driveApiClient: DriveApiClient? = null,
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    private val onScheduleWorkFallback: () -> Unit = {},
    private val onPhotoUploaded: suspend (PhotoItemEntity) -> Unit = {},
    private val deleteTempExportFile: (File) -> Unit = { file -> runCatching { file.delete() } },
) {
    private val uploadSlots = Semaphore(permits = MAX_CONCURRENT_UPLOADS)
    private val dispatchSignals = Channel<Unit>(capacity = Channel.CONFLATED)
    private val folderCreationMutex = Mutex()
    private val dispatcherStartLock = Any()

    private var dispatcherJob: Job? = null
    private val activeWorkerJobs = ConcurrentHashMap<Long, Job>()
    private val backoffJobs = ConcurrentHashMap<Long, Job>()

    private val inFlightCount = MutableStateFlow(0)
    private val dispatcherIdle = MutableStateFlow(true)
    private val stateVersion = MutableStateFlow(0L)

    private val _poolState = MutableStateFlow(UploadPoolState())
    val poolState: StateFlow<UploadPoolState> = _poolState.asStateFlow()

    val isAutoCleanupSuppressed: Boolean
        get() = _poolState.value.autoCleanupSuppressed

    /**
     * Ensures the FIFO dispatcher coroutine is running and wakes it to claim pending items.
     */
    fun kick() {
        ensureDispatcherStarted()
        dispatchSignals.trySend(Unit)
    }

    fun start() = kick()

    fun pause() = pause(error = null, suppressAutoCleanup = null)

    fun pause(
        error: UploadPoolError? = null,
        suppressAutoCleanup: Boolean? = null,
    ) {
        cancelAllBackoffJobs()
        _poolState.update { current ->
            current.copy(
                isPaused = true,
                poolError = error ?: current.poolError,
                autoCleanupSuppressed = current.autoCleanupSuppressed || (suppressAutoCleanup ?: false),
            )
        }
        notifyStateChanged()
    }

    fun resume() {
        _poolState.update { current ->
            current.copy(
                isPaused = false,
                poolError = UploadPoolError.None,
                autoCleanupSuppressed = false,
            )
        }
        notifyStateChanged()
        kick()
    }

    suspend fun retryFailed(): Int {
        cancelAllBackoffJobs()
        val requeued = photoDao.requeueAllFailedToPending()
        if (!_poolState.value.isPaused) {
            kick()
        }
        return requeued
    }

    suspend fun recoverStuckUploads(): Int {
        val recovered = photoDao.recoverStuckUploadingToPending()
        if (recovered > 0 && !_poolState.value.isPaused) {
            kick()
        }
        return recovered
    }

    suspend fun countPendingUploads(): Int = photoDao.countByUploadStatus(UploadStatus.PENDING)

    suspend fun countFailedUploads(): Int = photoDao.countByUploadStatus(UploadStatus.FAILED)

    /**
     * Kicks the pool and suspends until all currently pending/in-flight items settle
     * (either uploaded, failed, or pool paused).
     */
    suspend fun drainPendingAndAwait() {
        if (_poolState.value.isPaused) return
        kick()
        while (currentCoroutineContext().isActive) {
            val version = stateVersion.value
            val paused = _poolState.value.isPaused
            val idle = inFlightCount.value == 0 && dispatcherIdle.value
            if (idle && (paused || photoDao.getNextPendingFifo() == null)) {
                return
            }
            if (!paused && inFlightCount.value < MAX_CONCURRENT_UPLOADS) {
                dispatchSignals.trySend(Unit)
            }
            stateVersion.first { it != version }
        }
    }

    fun stop() {
        cancelAllBackoffJobs()
        synchronized(dispatcherStartLock) {
            dispatcherJob?.cancel()
            dispatcherJob = null
        }
        activeWorkerJobs.values.forEach { it.cancel() }
        activeWorkerJobs.clear()
        dispatcherIdle.value = true
        notifyStateChanged()
    }

    private fun ensureDispatcherStarted() {
        synchronized(dispatcherStartLock) {
            val existing = dispatcherJob
            if (existing != null && existing.isActive) return
            dispatcherJob = scope.launch {
                dispatchLoop()
            }
        }
    }

    private suspend fun dispatchLoop() {
        while (currentCoroutineContext().isActive) {
            dispatchSignals.receive()
            if (_poolState.value.isPaused) {
                dispatcherIdle.value = true
                notifyStateChanged()
                continue
            }

            dispatcherIdle.value = false
            try {
                while (currentCoroutineContext().isActive && !_poolState.value.isPaused) {
                    uploadSlots.acquire()
                    var permitHandedToWorker = false
                    try {
                        val claimed = try {
                            if (_poolState.value.isPaused) {
                                null
                            } else {
                                claimNextPendingPhoto()
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            null
                        }

                        if (claimed == null) {
                            break
                        }

                        launchUploadWorker(claimed)
                        permitHandedToWorker = true
                    } finally {
                        if (!permitHandedToWorker) {
                            uploadSlots.release()
                        }
                    }
                }
            } finally {
                dispatcherIdle.value = true
                notifyStateChanged()
            }
        }
    }

    private fun launchUploadWorker(photo: PhotoItemEntity) {
        val released = AtomicBoolean(false)
        inFlightCount.update { it + 1 }

        fun releaseSlotOnce() {
            if (released.compareAndSet(false, true)) {
                removeActiveUpload(photo.id)
                inFlightCount.update { (it - 1).coerceAtLeast(0) }
                uploadSlots.release()
                dispatchSignals.trySend(Unit)
                notifyStateChanged()
            }
        }

        val workerJob = scope.launch(start = CoroutineStart.ATOMIC) {
            try {
                processClaimedPhoto(photo)
            } finally {
                releaseSlotOnce()
            }
        }
        activeWorkerJobs[photo.id] = workerJob
        workerJob.invokeOnCompletion {
            activeWorkerJobs.remove(photo.id, workerJob)
            releaseSlotOnce()
        }
    }

    private suspend fun claimNextPendingPhoto(): PhotoItemEntity? {
        var lastRejectedId: Long? = null
        repeat(MAX_CLAIM_ATTEMPTS) {
            val candidate = photoDao.getNextPendingFifo() ?: return null
            if (candidate.id == lastRejectedId) {
                return null
            }
            val updated = photoDao.markUploading(candidate.id)
            if (updated > 0) {
                return candidate.copy(uploadStatus = UploadStatus.UPLOADING, lastError = null)
            }
            lastRejectedId = candidate.id
        }
        return null
    }

    private suspend fun processClaimedPhoto(photo: PhotoItemEntity) {
        var currentSessionUri = photo.uploadSessionUri
        var currentUploadedBytes = photo.uploadedBytes
        val initialUploadedBytes = photo.uploadedBytes
        val startedAtMs = nowMillis()

        setActiveProgress(
            UploadChunkProgress(
                photoId = photo.id,
                uploadedBytes = currentUploadedBytes,
                totalBytes = photo.fullFileSizeBytes.coerceAtLeast(0L),
                bytesPerSec = 0L,
            ),
        )

        // 1. Acquire access token (attempt 1 silent refresh if missing/expired)
        var accessToken = tokenProvider.getAccessToken()
        var refreshedOnce = false
        if (accessToken.isNullOrBlank()) {
            refreshedOnce = true
            accessToken = tokenProvider.refreshAccessToken()
        }
        if (accessToken.isNullOrBlank()) {
            pause(error = UploadPoolError.AuthExpired, suppressAutoCleanup = false)
            photoDao.markFailed(
                photoId = photo.id,
                uploadSessionUri = currentSessionUri,
                uploadedBytes = currentUploadedBytes,
                retryCount = photo.retryCount,
                lastError = "Google Drive authentication expired",
            )
            return
        }

        // 2. Non-destructive export off Main Thread
        val exportResult = try {
            exportForUpload(photo)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val nextRetry = photo.retryCount + 1
            photoDao.markFailed(
                photoId = photo.id,
                uploadSessionUri = currentSessionUri,
                uploadedBytes = currentUploadedBytes,
                retryCount = nextRetry,
                lastError = t.message ?: "Export failed",
            )
            return
        }

        setActiveProgress(
            UploadChunkProgress(
                photoId = photo.id,
                uploadedBytes = currentUploadedBytes,
                totalBytes = exportResult.sizeBytes,
                bytesPerSec = 0L,
            ),
        )

        // Wrap steps 3-4 in finally so distinct temp export files are always cleaned up
        // even on failure or cancellation (never deleting original local photo).
        try {
            // 3. Upload with 1 silent token refresh on HTTP 401
            val uploadResult = try {
                var result: DriveUploadResult? = null
                while (result == null) {
                    try {
                        val driveFolderId = resolveDriveFolderId(photo.eventId, accessToken!!)
                        result = uploader.uploadFile(
                            file = exportResult.exportFile,
                            fileName = photo.fileName,
                            driveFolderId = driveFolderId,
                            accessToken = accessToken!!,
                            existingSessionUri = currentSessionUri,
                            startOffsetBytes = currentUploadedBytes,
                            expectedMd5Hex = exportResult.md5Hex,
                            onSessionCreated = { sessionUri ->
                                currentSessionUri = sessionUri
                                photoDao.updateUploadProgress(
                                    photoId = photo.id,
                                    uploadSessionUri = sessionUri,
                                    uploadedBytes = currentUploadedBytes,
                                )
                            },
                            onChunkUploaded = { uploadedBytes, totalBytes ->
                                currentUploadedBytes = uploadedBytes
                                photoDao.updateUploadProgress(
                                    photoId = photo.id,
                                    uploadSessionUri = currentSessionUri,
                                    uploadedBytes = uploadedBytes,
                                )
                                val elapsedMs = (nowMillis() - startedAtMs).coerceAtLeast(1L)
                                val deltaBytes = (uploadedBytes - initialUploadedBytes).coerceAtLeast(0L)
                                val bytesPerSec = (deltaBytes * 1_000L) / elapsedMs
                                setActiveProgress(
                                    UploadChunkProgress(
                                        photoId = photo.id,
                                        uploadedBytes = uploadedBytes,
                                        totalBytes = totalBytes,
                                        bytesPerSec = bytesPerSec,
                                    ),
                                )
                            },
                        )
                    } catch (unauth: DriveApiException.Unauthorized) {
                        if (!refreshedOnce) {
                            refreshedOnce = true
                            val refreshed = tokenProvider.refreshAccessToken()
                            if (!refreshed.isNullOrBlank()) {
                                accessToken = refreshed
                                continue
                            }
                        }
                        pause(error = UploadPoolError.AuthExpired, suppressAutoCleanup = false)
                        photoDao.markFailed(
                            photoId = photo.id,
                            uploadSessionUri = currentSessionUri,
                            uploadedBytes = currentUploadedBytes,
                            retryCount = photo.retryCount,
                            lastError = unauth.message ?: "Google Drive unauthorized (401)",
                        )
                        return
                    }
                }
                result
            } catch (ce: CancellationException) {
                throw ce
            } catch (quota: DriveApiException.QuotaExceeded) {
                pause(error = UploadPoolError.DriveQuotaFull, suppressAutoCleanup = true)
                photoDao.markFailed(
                    photoId = photo.id,
                    uploadSessionUri = currentSessionUri,
                    uploadedBytes = currentUploadedBytes,
                    retryCount = photo.retryCount,
                    lastError = quota.message ?: "Google Drive storage quota exceeded (403)",
                )
                return
            } catch (mismatch: Md5MismatchException) {
                val nextRetry = photo.retryCount + 1
                photoDao.markFailed(
                    photoId = photo.id,
                    uploadSessionUri = null,
                    uploadedBytes = 0L,
                    retryCount = nextRetry,
                    lastError = mismatch.message ?: "MD5 checksum mismatch",
                )
                onScheduleWorkFallback()
                scheduleBackoffRequeue(
                    photoId = photo.id,
                    delayMs = UploadBackoffPolicy.delayForAttempt(nextRetry),
                )
                return
            } catch (rateLimited: DriveApiException.RateLimited) {
                val nextRetry = photo.retryCount + 1
                photoDao.markFailed(
                    photoId = photo.id,
                    uploadSessionUri = currentSessionUri,
                    uploadedBytes = currentUploadedBytes,
                    retryCount = nextRetry,
                    lastError = rateLimited.message ?: "Google Drive rate limited (429)",
                )
                val policyDelay = UploadBackoffPolicy.delayForAttempt(nextRetry)
                val serverDelay = rateLimited.retryAfterSeconds?.coerceAtLeast(0L)?.times(1_000L) ?: 0L
                onScheduleWorkFallback()
                scheduleBackoffRequeue(
                    photoId = photo.id,
                    delayMs = maxOf(policyDelay, serverDelay),
                )
                return
            } catch (transient: DriveApiException.TransientHttpError) {
                handleTransientFailure(
                    photo = photo,
                    sessionUri = currentSessionUri,
                    uploadedBytes = currentUploadedBytes,
                    errorMessage = transient.message ?: "Transient HTTP ${transient.code}",
                )
                return
            } catch (permanent: DriveApiException.PermanentHttpError) {
                val nextRetry = photo.retryCount + 1
                photoDao.markFailed(
                    photoId = photo.id,
                    uploadSessionUri = currentSessionUri,
                    uploadedBytes = currentUploadedBytes,
                    retryCount = nextRetry,
                    lastError = permanent.message ?: "Permanent HTTP ${permanent.code}",
                )
                return
            } catch (io: IOException) {
                handleTransientFailure(
                    photo = photo,
                    sessionUri = currentSessionUri,
                    uploadedBytes = currentUploadedBytes,
                    errorMessage = io.message ?: "Network I/O error",
                )
                return
            } catch (t: Throwable) {
                val nextRetry = photo.retryCount + 1
                photoDao.markFailed(
                    photoId = photo.id,
                    uploadSessionUri = currentSessionUri,
                    uploadedBytes = currentUploadedBytes,
                    retryCount = nextRetry,
                    lastError = t.message ?: "Unexpected upload error",
                )
                return
            }

            // 4. Mark UPLOADED atomically and notify Task 4 external display hook
            photoDao.markUploaded(
                photoId = photo.id,
                driveFileId = uploadResult.driveFileId,
                driveFileUrl = uploadResult.webViewLink,
                uploadedBytes = exportResult.sizeBytes,
            )

            val uploadedEntity = photoDao.getById(photo.id) ?: photo.copy(
                uploadStatus = UploadStatus.UPLOADED,
                driveFileId = uploadResult.driveFileId,
                driveFileUrl = uploadResult.webViewLink,
                uploadedBytes = exportResult.sizeBytes,
                uploadSessionUri = null,
                lastError = null,
            )
            try {
                onPhotoUploaded(uploadedEntity)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Downstream display notifications must never invalidate a completed cloud upload.
            }
        } finally {
            cleanupExportFileIfDistinct(
                exportFile = exportResult.exportFile,
                originalFullPath = photo.localFullPath,
            )
        }
    }

    private fun cleanupExportFileIfDistinct(exportFile: File, originalFullPath: String?) {
        val isOriginal = originalFullPath != null && runCatching {
            exportFile.canonicalPath == File(originalFullPath).canonicalPath
        }.getOrElse {
            exportFile.absolutePath == File(originalFullPath).absolutePath
        }
        if (!isOriginal) {
            deleteTempExportFile(exportFile)
        }
    }

    private fun notifyStateChanged() {
        stateVersion.update { it + 1L }
    }

    private suspend fun handleTransientFailure(
        photo: PhotoItemEntity,
        sessionUri: String?,
        uploadedBytes: Long,
        errorMessage: String,
    ) {
        val nextRetry = photo.retryCount + 1
        photoDao.markFailed(
            photoId = photo.id,
            uploadSessionUri = sessionUri,
            uploadedBytes = uploadedBytes,
            retryCount = nextRetry,
            lastError = errorMessage,
        )
        onScheduleWorkFallback()
        scheduleBackoffRequeue(
            photoId = photo.id,
            delayMs = UploadBackoffPolicy.delayForAttempt(nextRetry),
        )
    }

    /**
     * Schedules an asynchronous backoff requeue OUTSIDE the 3-slot semaphore so the
     * failed worker releases its slot immediately for photo #4+.
     */
    private fun scheduleBackoffRequeue(photoId: Long, delayMs: Long) {
        if (_poolState.value.isPaused) return
        backoffJobs.remove(photoId)?.cancel()
        val job = scope.launch {
            delayFn(delayMs)
            if (!_poolState.value.isPaused) {
                val requeued = photoDao.requeueFailedToPending(photoId)
                if (requeued > 0) {
                    kick()
                }
            }
        }
        backoffJobs[photoId] = job
        job.invokeOnCompletion { backoffJobs.remove(photoId, job) }
    }

    private fun cancelAllBackoffJobs() {
        backoffJobs.values.forEach { it.cancel() }
        backoffJobs.clear()
    }

    private suspend fun resolveDriveFolderId(eventId: Long, accessToken: String): String {
        val existing = eventDao.getById(eventId)
            ?: throw DriveApiException.PermanentHttpError(
                code = 404,
                message = "Event folder $eventId not found in local database",
            )
        existing.driveFolderId?.takeIf { it.isNotBlank() }?.let { return it }

        val client = driveApiClient
            ?: throw DriveApiException.PermanentHttpError(
                code = 400,
                message = "Event folder $eventId has no driveFolderId and no DriveApiClient is configured",
            )

        return folderCreationMutex.withLock {
            val rechecked = eventDao.getById(eventId)
            rechecked?.driveFolderId?.takeIf { it.isNotBlank() }?.let { return@withLock it }

            val created = client.createPublicEventFolder(existing.name, accessToken)
            eventDao.updateDriveFolder(eventId, created.folderId, created.webViewLink)
            created.folderId
        }
    }

    private fun setActiveProgress(progress: UploadChunkProgress) {
        _poolState.update { current ->
            current.copy(activeUploads = current.activeUploads + (progress.photoId to progress))
        }
    }

    private fun removeActiveUpload(photoId: Long) {
        _poolState.update { current ->
            if (photoId !in current.activeUploads) {
                current
            } else {
                current.copy(activeUploads = current.activeUploads - photoId)
            }
        }
    }

    companion object {
        private const val MAX_CLAIM_ATTEMPTS = 8
    }
}
