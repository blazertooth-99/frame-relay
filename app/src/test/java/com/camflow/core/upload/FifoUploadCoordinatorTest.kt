package com.camflow.core.upload

import com.camflow.core.data.db.EventDao
import com.camflow.core.data.db.EventFolderEntity
import com.camflow.core.data.db.LocalStorageState
import com.camflow.core.data.db.PhotoDao
import com.camflow.core.data.db.PhotoItemEntity
import com.camflow.core.data.db.UploadStatus
import com.camflow.core.imaging.ExportResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

@OptIn(ExperimentalCoroutinesApi::class)
class FifoUploadCoordinatorTest {

    @Test
    fun `enforces strict max 3 concurrent uploads in FIFO order and uploads all 5`(
        @TempDir tempDir: Path,
    ) = runTest {
        val photos = (1L..5L).map { id ->
            val file = File(tempDir.toFile(), "DSC_$id.JPG").apply { writeBytes(ByteArray(256)) }
            photo(id = id, localFullPath = file.absolutePath, createdAtMillis = id * 100L)
        }
        val store = InMemoryQueueStore(photos)
        val photoDao = wirePhotoDao(store)
        val eventDao = mockEventDao()
        val tokenProvider = mockTokenProvider(initialToken = "valid-token")

        val started = (1L..5L).associateWith { CompletableDeferred<Unit>() }
        val releaseGates = (1L..5L).associateWith { CompletableDeferred<Unit>() }
        val launchOrder = Collections.synchronizedList(mutableListOf<Long>())
        val uploadedHookIds = Collections.synchronizedList(mutableListOf<Long>())
        val currentConcurrent = AtomicInteger(0)
        val maxObservedConcurrent = AtomicInteger(0)

        val uploader = fakeUploader { fileName, _ ->
            val id = fileName.removePrefix("DSC_").removeSuffix(".JPG").toLong()
            launchOrder.add(id)

            val active = currentConcurrent.incrementAndGet()
            maxObservedConcurrent.accumulateAndGet(active, ::maxOf)
            started.getValue(id).complete(Unit)

            try {
                releaseGates.getValue(id).await()
            } finally {
                currentConcurrent.decrementAndGet()
            }

            DriveUploadResult(
                driveFileId = "drive_$id",
                webViewLink = "https://drive.google.com/file/d/drive_$id/view",
                md5Checksum = "md5_$id",
            )
        }

        val coordinator = FifoUploadCoordinator(
            photoDao = photoDao,
            eventDao = eventDao,
            tokenProvider = tokenProvider,
            uploader = uploader,
            scope = backgroundScope,
            exportForUpload = { p -> fakeExport(p) },
            onPhotoUploaded = { p -> uploadedHookIds.add(p.id) },
        )

        coordinator.kick()

        // First 3 FIFO photos start immediately
        started.getValue(1L).await()
        started.getValue(2L).await()
        started.getValue(3L).await()
        runCurrent()

        assertEquals(3, maxObservedConcurrent.get())
        assertEquals(listOf(1L, 2L, 3L), launchOrder.toList())
        assertFalse(started.getValue(4L).isCompleted, "Photo #4 must remain PENDING while 3 slots are busy")
        assertFalse(started.getValue(5L).isCompleted, "Photo #5 must remain PENDING while 3 slots are busy")
        assertEquals(UploadStatus.PENDING, store.getById(4L)!!.uploadStatus)
        assertEquals(UploadStatus.PENDING, store.getById(5L)!!.uploadStatus)

        // Finish #1 -> #4 takes slot immediately
        releaseGates.getValue(1L).complete(Unit)
        started.getValue(4L).await()
        runCurrent()
        assertEquals(4L, launchOrder[3])
        assertFalse(started.getValue(5L).isCompleted)

        // Finish #2 -> #5 takes slot immediately
        releaseGates.getValue(2L).complete(Unit)
        started.getValue(5L).await()
        runCurrent()
        assertEquals(5L, launchOrder[4])

        // Finish remaining
        releaseGates.getValue(3L).complete(Unit)
        releaseGates.getValue(4L).complete(Unit)
        releaseGates.getValue(5L).complete(Unit)

        coordinator.drainPendingAndAwait()

        assertEquals(3, maxObservedConcurrent.get())
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), launchOrder.toList())
        (1L..5L).forEach { id ->
            val item = store.getById(id)!!
            assertEquals(UploadStatus.UPLOADED, item.uploadStatus)
            assertEquals("drive_$id", item.driveFileId)
        }
        assertEquals(setOf(1L, 2L, 3L, 4L, 5L), uploadedHookIds.toSet())
    }

    @Test
    fun `failure releases semaphore slot immediately for photo 4 and follows 5s 15s 30s backoff`(
        @TempDir tempDir: Path,
    ) = runTest {
        // Verify pure backoff schedule
        assertEquals(5_000L, UploadBackoffPolicy.delayForAttempt(1))
        assertEquals(15_000L, UploadBackoffPolicy.delayForAttempt(2))
        assertEquals(30_000L, UploadBackoffPolicy.delayForAttempt(3))
        assertEquals(30_000L, UploadBackoffPolicy.delayForAttempt(4))

        val photos = (1L..4L).map { id ->
            val file = File(tempDir.toFile(), "DSC_$id.JPG").apply { writeBytes(ByteArray(256)) }
            photo(id = id, localFullPath = file.absolutePath, createdAtMillis = id * 100L)
        }
        val store = InMemoryQueueStore(photos)
        val photoDao = wirePhotoDao(store)
        val eventDao = mockEventDao()
        val tokenProvider = mockTokenProvider(initialToken = "valid-token")

        val started = (1L..4L).associateWith { CompletableDeferred<Unit>() }
        val holdGates = (2L..4L).associateWith { CompletableDeferred<Unit>() }
        val photo1Attempts = AtomicInteger(0)
        val workFallbackCalls = AtomicInteger(0)

        val recordedBackoffs = Collections.synchronizedList(mutableListOf<Long>())
        val backoffNotified = Channel<Long>(Channel.UNLIMITED)
        val backoffRelease = Channel<Unit>(Channel.UNLIMITED)

        val uploader = fakeUploader { fileName, _ ->
            val id = fileName.removePrefix("DSC_").removeSuffix(".JPG").toLong()
            started.getValue(id).complete(Unit)

            if (id == 1L) {
                val attempt = photo1Attempts.incrementAndGet()
                if (attempt <= 3) {
                    throw IOException("Simulated 4G drop attempt $attempt")
                }
            } else {
                holdGates.getValue(id).await()
            }

            DriveUploadResult(
                driveFileId = "drive_$id",
                webViewLink = "https://drive.google.com/file/d/drive_$id/view",
                md5Checksum = "md5_$id",
            )
        }

        val coordinator = FifoUploadCoordinator(
            photoDao = photoDao,
            eventDao = eventDao,
            tokenProvider = tokenProvider,
            uploader = uploader,
            scope = backgroundScope,
            exportForUpload = { p -> fakeExport(p) },
            delayFn = { ms ->
                recordedBackoffs.add(ms)
                backoffNotified.send(ms)
                backoffRelease.receive()
            },
            onScheduleWorkFallback = { workFallbackCalls.incrementAndGet() },
        )

        coordinator.kick()

        // Photo #1 fails immediately and releases its slot -> Photo #4 MUST start even though backoff has NOT released!
        assertEquals(5_000L, backoffNotified.receive())
        started.getValue(2L).await()
        started.getValue(3L).await()
        started.getValue(4L).await()

        assertEquals(UploadStatus.FAILED, store.getById(1L)!!.uploadStatus)
        assertEquals(1, store.getById(1L)!!.retryCount)
        assertTrue(workFallbackCalls.get() >= 1, "WorkManager fallback must be scheduled on transient failure")

        // Complete photos 2, 3, 4
        holdGates.getValue(2L).complete(Unit)
        holdGates.getValue(3L).complete(Unit)
        holdGates.getValue(4L).complete(Unit)

        // Drive Photo #1 through backoff attempts 2 (15s), 3 (30s), then attempt 4 succeeds
        backoffRelease.send(Unit)
        assertEquals(15_000L, backoffNotified.receive())

        backoffRelease.send(Unit)
        assertEquals(30_000L, backoffNotified.receive())

        backoffRelease.send(Unit)
        runCurrent()
        coordinator.drainPendingAndAwait()

        assertEquals(listOf(5_000L, 15_000L, 30_000L), recordedBackoffs.toList())
        assertEquals(UploadStatus.UPLOADED, store.getById(1L)!!.uploadStatus)
        assertEquals(UploadStatus.UPLOADED, store.getById(2L)!!.uploadStatus)
        assertEquals(UploadStatus.UPLOADED, store.getById(3L)!!.uploadStatus)
        assertEquals(UploadStatus.UPLOADED, store.getById(4L)!!.uploadStatus)
        assertEquals(3, workFallbackCalls.get())
    }

    @Test
    fun `401 silent token refresh succeeds seamlessly without pausing pool`(
        @TempDir tempDir: Path,
    ) = runTest {
        val file = File(tempDir.toFile(), "DSC_1.JPG").apply { writeBytes(ByteArray(256)) }
        val store = InMemoryQueueStore(listOf(photo(id = 1L, localFullPath = file.absolutePath)))
        val photoDao = wirePhotoDao(store)
        val eventDao = mockEventDao()
        val tokenProvider = mockTokenProvider(initialToken = "stale-tok", refreshedToken = "fresh-tok")

        val uploader = fakeUploader { _, token ->
            if (token == "stale-tok") {
                throw DriveApiException.Unauthorized()
            }
            DriveUploadResult("drive_1", "https://drive.google.com/file/d/drive_1/view", "md5_1")
        }

        val coordinator = FifoUploadCoordinator(
            photoDao = photoDao,
            eventDao = eventDao,
            tokenProvider = tokenProvider,
            uploader = uploader,
            scope = backgroundScope,
            exportForUpload = { p -> fakeExport(p) },
        )

        coordinator.drainPendingAndAwait()

        assertEquals(UploadStatus.UPLOADED, store.getById(1L)!!.uploadStatus)
        assertFalse(coordinator.poolState.value.isPaused)
        assertEquals(UploadPoolError.None, coordinator.poolState.value.poolError)
        coVerify(exactly = 1) { tokenProvider.refreshAccessToken() }
    }

    @Test
    fun `401 when refresh returns null pauses pool with AuthExpired without burning retries`(
        @TempDir tempDir: Path,
    ) = runTest {
        val file = File(tempDir.toFile(), "DSC_1.JPG").apply { writeBytes(ByteArray(256)) }
        val store = InMemoryQueueStore(listOf(photo(id = 1L, localFullPath = file.absolutePath, retryCount = 0)))
        val photoDao = wirePhotoDao(store)
        val eventDao = mockEventDao()
        val tokenProvider = mockTokenProvider(initialToken = "stale-tok", refreshedToken = null)

        val uploader = fakeUploader { _, _ ->
            throw DriveApiException.Unauthorized()
        }

        val coordinator = FifoUploadCoordinator(
            photoDao = photoDao,
            eventDao = eventDao,
            tokenProvider = tokenProvider,
            uploader = uploader,
            scope = backgroundScope,
            exportForUpload = { p -> fakeExport(p) },
        )

        coordinator.drainPendingAndAwait()

        val state = coordinator.poolState.value
        assertTrue(state.isPaused)
        assertEquals(UploadPoolError.AuthExpired, state.poolError)
        assertEquals(UploadStatus.FAILED, store.getById(1L)!!.uploadStatus)
        assertEquals(0, store.getById(1L)!!.retryCount, "AuthExpired must not burn retry budget")
        coVerify(exactly = 1) { tokenProvider.refreshAccessToken() }
    }

    @Test
    fun `403 quota exceeded pauses pool and sets autoCleanupSuppressed true`(
        @TempDir tempDir: Path,
    ) = runTest {
        val file = File(tempDir.toFile(), "DSC_1.JPG").apply { writeBytes(ByteArray(256)) }
        val store = InMemoryQueueStore(listOf(photo(id = 1L, localFullPath = file.absolutePath)))
        val photoDao = wirePhotoDao(store)
        val eventDao = mockEventDao()
        val tokenProvider = mockTokenProvider(initialToken = "valid-tok")

        val uploader = fakeUploader { _, _ ->
            throw DriveApiException.QuotaExceeded()
        }

        val coordinator = FifoUploadCoordinator(
            photoDao = photoDao,
            eventDao = eventDao,
            tokenProvider = tokenProvider,
            uploader = uploader,
            scope = backgroundScope,
            exportForUpload = { p -> fakeExport(p) },
        )

        coordinator.drainPendingAndAwait()

        val state = coordinator.poolState.value
        assertTrue(state.isPaused)
        assertEquals(UploadPoolError.DriveQuotaFull, state.poolError)
        assertTrue(state.autoCleanupSuppressed)
        assertTrue(state.isAutoCleanupSuppressed)
        assertTrue(coordinator.isAutoCleanupSuppressed)
        assertEquals(UploadStatus.FAILED, store.getById(1L)!!.uploadStatus)
        assertEquals(0, store.getById(1L)!!.retryCount)
    }

    @Test
    fun `md5 mismatch clears uploadSessionUri and uploadedBytes for clean retry`(
        @TempDir tempDir: Path,
    ) = runTest {
        val file = File(tempDir.toFile(), "DSC_1.JPG").apply { writeBytes(ByteArray(256)) }
        val store = InMemoryQueueStore(
            listOf(
                photo(
                    id = 1L,
                    localFullPath = file.absolutePath,
                    uploadSessionUri = "https://upload.example/old-session",
                    uploadedBytes = 262_144L,
                ),
            ),
        )
        val photoDao = wirePhotoDao(store)
        val eventDao = mockEventDao()
        val tokenProvider = mockTokenProvider(initialToken = "valid-tok")
        val backoffBlocked = CompletableDeferred<Unit>()
        val fallbackCalls = AtomicInteger(0)

        val uploader = fakeUploader { _, _ ->
            throw Md5MismatchException(expectedMd5 = "aaa", actualMd5 = "bbb")
        }

        val coordinator = FifoUploadCoordinator(
            photoDao = photoDao,
            eventDao = eventDao,
            tokenProvider = tokenProvider,
            uploader = uploader,
            scope = backgroundScope,
            exportForUpload = { p -> fakeExport(p) },
            delayFn = { backoffBlocked.await() },
            onScheduleWorkFallback = { fallbackCalls.incrementAndGet() },
        )

        coordinator.drainPendingAndAwait()

        val failed = store.getById(1L)!!
        assertEquals(UploadStatus.FAILED, failed.uploadStatus)
        assertNull(failed.uploadSessionUri, "MD5 mismatch must clear session URI for clean retry")
        assertEquals(0L, failed.uploadedBytes, "MD5 mismatch must reset uploadedBytes to 0")
        assertEquals(1, failed.retryCount)
        assertEquals(1, fallbackCalls.get())
    }

    @Test
    fun `tether notification text format and stuck upload crash recovery`(@TempDir tempDir: Path) = runTest {
        assertEquals(
            "FrameRelay Tether · 2 uploading · 5 pending",
            TetherForegroundService.formatNotificationText(uploadingCount = 2, pendingCount = 5),
        )

        val file = File(tempDir.toFile(), "DSC_9.JPG").apply { writeBytes(ByteArray(256)) }
        val store = InMemoryQueueStore(
            listOf(
                photo(
                    id = 9L,
                    localFullPath = file.absolutePath,
                    uploadStatus = UploadStatus.UPLOADING,
                ),
            ),
        )
        val photoDao = wirePhotoDao(store)
        val eventDao = mockEventDao()
        val tokenProvider = mockTokenProvider(initialToken = "valid-tok")

        val uploader = fakeUploader { _, _ ->
            DriveUploadResult("drive_9", "https://drive.google.com/file/d/drive_9/view", "md5_9")
        }

        val coordinator = FifoUploadCoordinator(
            photoDao = photoDao,
            eventDao = eventDao,
            tokenProvider = tokenProvider,
            uploader = uploader,
            scope = backgroundScope,
            exportForUpload = { p -> fakeExport(p) },
        )

        val recovered = coordinator.recoverStuckUploads()
        assertEquals(1, recovered)
        coordinator.drainPendingAndAwait()
        assertEquals(UploadStatus.UPLOADED, store.getById(9L)!!.uploadStatus)
    }

    @Test
    fun `dao exception during claimNextPendingPhoto releases permit once and preserves max 3 concurrency`(
        @TempDir tempDir: Path,
    ) = runTest {
        val photos = (1L..5L).map { id ->
            val file = File(tempDir.toFile(), "DSC_$id.JPG").apply { writeBytes(ByteArray(256)) }
            photo(id = id, localFullPath = file.absolutePath, createdAtMillis = id * 100L)
        }
        val store = InMemoryQueueStore(photos)
        val photoDao = wirePhotoDao(store)
        val pollCalls = AtomicInteger(0)
        coEvery { photoDao.getNextPendingFifo() } answers {
            if (pollCalls.incrementAndGet() == 1) {
                throw IllegalStateException("Simulated transient SQLite busy error")
            }
            store.getNextPendingFifo()
        }

        val started = (1L..5L).associateWith { CompletableDeferred<Unit>() }
        val gates = (1L..5L).associateWith { CompletableDeferred<Unit>() }
        val currentConcurrent = AtomicInteger(0)
        val maxObservedConcurrent = AtomicInteger(0)

        val uploader = fakeUploader { fileName, _ ->
            val id = fileName.removePrefix("DSC_").removeSuffix(".JPG").toLong()
            val active = currentConcurrent.incrementAndGet()
            maxObservedConcurrent.accumulateAndGet(active, ::maxOf)
            started.getValue(id).complete(Unit)
            try {
                gates.getValue(id).await()
            } finally {
                currentConcurrent.decrementAndGet()
            }
            DriveUploadResult("drive_$id", "https://drive.google.com/file/d/drive_$id/view", "md5_$id")
        }

        val coordinator = FifoUploadCoordinator(
            photoDao = photoDao,
            eventDao = mockEventDao(),
            tokenProvider = mockTokenProvider(initialToken = "valid-tok"),
            uploader = uploader,
            scope = backgroundScope,
            exportForUpload = { p -> fakeExport(p) },
        )

        // First kick hits transient DAO exception -> must release permit ONCE (not twice!)
        coordinator.kick()
        runCurrent()

        // Subsequent kick must still enforce strict max-3 permits (no permit inflation / crash)
        coordinator.kick()
        started.getValue(1L).await()
        started.getValue(2L).await()
        started.getValue(3L).await()
        runCurrent()

        assertEquals(3, maxObservedConcurrent.get())
        assertFalse(started.getValue(4L).isCompleted, "Slot count must remain capped at 3 after DAO error")

        gates.values.forEach { it.complete(Unit) }
        coordinator.drainPendingAndAwait()

        assertEquals(3, maxObservedConcurrent.get())
        (1L..5L).forEach { id ->
            assertEquals(UploadStatus.UPLOADED, store.getById(id)!!.uploadStatus)
        }
    }

    @Test
    fun `distinct temp export file is cleaned up on failure while original file stays intact`(
        @TempDir tempDir: Path,
    ) = runTest {
        val originalFile = File(tempDir.toFile(), "DSC_1.JPG").apply { writeBytes(ByteArray(256)) }
        val exportSubDir = File(tempDir.toFile(), "exports/photo_1").apply { mkdirs() }
        val tempExportFile = File(exportSubDir, "DSC_1_fast_2048.jpg").apply { writeBytes(ByteArray(128)) }

        val store = InMemoryQueueStore(listOf(photo(id = 1L, localFullPath = originalFile.absolutePath)))
        val photoDao = wirePhotoDao(store)
        val backoffBlocked = CompletableDeferred<Unit>()

        val coordinator = FifoUploadCoordinator(
            photoDao = photoDao,
            eventDao = mockEventDao(),
            tokenProvider = mockTokenProvider(initialToken = "valid-tok"),
            uploader = fakeUploader { _, _ -> throw IOException("Upload dropped") },
            scope = backgroundScope,
            exportForUpload = {
                ExportResult(
                    exportFile = tempExportFile,
                    width = 2048,
                    height = 1365,
                    sizeBytes = tempExportFile.length(),
                    md5Hex = "md5_temp",
                )
            },
            delayFn = { backoffBlocked.await() },
        )

        coordinator.drainPendingAndAwait()

        assertEquals(UploadStatus.FAILED, store.getById(1L)!!.uploadStatus)
        assertTrue(originalFile.exists(), "Original local photo MUST NEVER be deleted")
        assertFalse(tempExportFile.exists(), "Temp export file MUST be cleaned up in finally even on failure")
    }

    @Test
    fun `pause preserves autoCleanupSuppressed when DriveQuotaFull is followed by AuthExpired`() = runTest {
        val coordinator = FifoUploadCoordinator(
            photoDao = mockk(relaxed = true),
            eventDao = mockEventDao(),
            tokenProvider = mockTokenProvider(initialToken = "valid-tok"),
            uploader = fakeUploader { _, _ -> DriveUploadResult("id", "url", null) },
            scope = backgroundScope,
            exportForUpload = { p -> fakeExport(p) },
        )

        coordinator.pause(error = UploadPoolError.DriveQuotaFull, suppressAutoCleanup = true)
        coordinator.pause(error = UploadPoolError.AuthExpired, suppressAutoCleanup = false)

        assertTrue(coordinator.poolState.value.isPaused)
        assertTrue(
            coordinator.poolState.value.autoCleanupSuppressed,
            "DriveQuotaFull autoCleanupSuppressed must survive a concurrent AuthExpired pause",
        )

        coordinator.resume()
        assertFalse(coordinator.poolState.value.isPaused)
        assertFalse(coordinator.poolState.value.autoCleanupSuppressed)
    }

    @Test
    fun `drainPendingAndAwait completes cleanly without lost wakeups on multi-threaded Dispatchers IO`(
        @TempDir tempDir: Path,
    ) = runBlocking {
        val photos = (1L..12L).map { id ->
            val file = File(tempDir.toFile(), "DSC_$id.JPG").apply { writeBytes(ByteArray(256)) }
            photo(id = id, localFullPath = file.absolutePath, createdAtMillis = id * 100L)
        }
        val store = InMemoryQueueStore(photos)
        val photoDao = wirePhotoDao(store)
        val currentConcurrent = AtomicInteger(0)
        val maxObservedConcurrent = AtomicInteger(0)
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        try {
            val coordinator = FifoUploadCoordinator(
                photoDao = photoDao,
                eventDao = mockEventDao(),
                tokenProvider = mockTokenProvider(initialToken = "valid-tok"),
                uploader = fakeUploader { fileName, _ ->
                    val id = fileName.removePrefix("DSC_").removeSuffix(".JPG").toLong()
                    val active = currentConcurrent.incrementAndGet()
                    maxObservedConcurrent.accumulateAndGet(active, ::maxOf)
                    try {
                        yield()
                        DriveUploadResult("drive_$id", "https://drive.google.com/file/d/drive_$id/view", "md5_$id")
                    } finally {
                        currentConcurrent.decrementAndGet()
                    }
                },
                scope = ioScope,
                exportForUpload = { p -> fakeExport(p) },
            )

            withTimeout(10_000L) {
                coordinator.drainPendingAndAwait()
            }

            assertTrue(maxObservedConcurrent.get() in 1..MAX_CONCURRENT_UPLOADS)
            (1L..12L).forEach { id ->
                assertEquals(UploadStatus.UPLOADED, store.getById(id)!!.uploadStatus)
            }
            coordinator.stop()
        } finally {
            ioScope.cancel()
        }
    }

    private fun fakeUploader(
        handler: suspend (fileName: String, accessToken: String) -> DriveUploadResult,
    ): DriveFileUploader = object : DriveFileUploader {
        override suspend fun uploadFile(
            file: File,
            fileName: String,
            driveFolderId: String,
            accessToken: String,
            existingSessionUri: String?,
            startOffsetBytes: Long,
            expectedMd5Hex: String?,
            onSessionCreated: suspend (String) -> Unit,
            onChunkUploaded: suspend (uploadedBytes: Long, totalBytes: Long) -> Unit,
        ): DriveUploadResult = handler(fileName, accessToken)
    }

    private fun fakeExport(photo: PhotoItemEntity): ExportResult {
        val f = File(photo.localFullPath!!)
        return ExportResult(
            exportFile = f,
            width = 2048,
            height = 1365,
            sizeBytes = f.length(),
            md5Hex = "md5_${photo.id}",
        )
    }

    private fun mockEventDao(): EventDao {
        val dao = mockk<EventDao>(relaxed = true)
        coEvery { dao.getById(1L) } returns EventFolderEntity(
            id = 1L,
            name = "Wedding Event",
            driveFolderId = "drive_folder_1",
            driveFolderUrl = "https://drive.google.com/drive/folders/drive_folder_1",
        )
        return dao
    }

    private fun mockTokenProvider(
        initialToken: String?,
        refreshedToken: String? = null,
    ): DriveTokenProvider {
        val provider = mockk<DriveTokenProvider>(relaxed = true)
        coEvery { provider.getAccessToken() } returns initialToken
        coEvery { provider.refreshAccessToken() } returns refreshedToken
        coEvery { provider.isSignedIn() } returns (initialToken != null)
        return provider
    }

    private fun wirePhotoDao(store: InMemoryQueueStore): PhotoDao {
        val dao = mockk<PhotoDao>(relaxed = true)
        coEvery { dao.getById(any()) } answers { store.getById(firstArg()) }
        coEvery { dao.getNextPendingFifo() } answers { store.getNextPendingFifo() }
        coEvery { dao.markUploading(any()) } answers { store.markUploading(firstArg()) }
        coEvery { dao.updateUploadProgress(any(), any(), any()) } answers {
            store.updateUploadProgress(arg(0), arg<String?>(1), arg(2))
        }
        coEvery { dao.markUploaded(any(), any(), any(), any()) } answers {
            store.markUploaded(arg(0), arg(1), arg(2), arg(3))
        }
        coEvery { dao.markFailed(any(), any(), any(), any(), any()) } answers {
            store.markFailed(arg(0), arg<String?>(1), arg(2), arg(3), arg(4))
        }
        coEvery { dao.requeueFailedToPending(any()) } answers { store.requeueFailedToPending(firstArg()) }
        coEvery { dao.requeueAllFailedToPending() } answers { store.requeueAllFailedToPending() }
        coEvery { dao.recoverStuckUploadingToPending() } answers { store.recoverStuckUploadingToPending() }
        coEvery { dao.countByUploadStatus(any()) } answers { store.countByStatus(firstArg()) }
        return dao
    }

    private fun photo(
        id: Long,
        localFullPath: String,
        uploadStatus: UploadStatus = UploadStatus.PENDING,
        uploadSessionUri: String? = null,
        uploadedBytes: Long = 0L,
        retryCount: Int = 0,
        createdAtMillis: Long = 1_700_000_000_000L + id,
    ): PhotoItemEntity = PhotoItemEntity(
        id = id,
        eventId = 1L,
        fileName = "DSC_$id.JPG",
        captureDateKey = "2026-12-17",
        localFullPath = localFullPath,
        fullFileSizeBytes = 256L,
        uploadStatus = uploadStatus,
        localState = LocalStorageState.LOCAL_FULL,
        uploadSessionUri = uploadSessionUri,
        uploadedBytes = uploadedBytes,
        retryCount = retryCount,
        createdAtMillis = createdAtMillis,
    )

    private class InMemoryQueueStore(initial: List<PhotoItemEntity>) {
        private val lock = Any()
        private val photos = linkedMapOf<Long, PhotoItemEntity>().apply {
            initial.forEach { put(it.id, it) }
        }

        fun getById(id: Long): PhotoItemEntity? = synchronized(lock) { photos[id] }

        fun getNextPendingFifo(): PhotoItemEntity? = synchronized(lock) {
            photos.values
                .filter {
                    it.uploadStatus == UploadStatus.PENDING &&
                        it.localState != LocalStorageState.LOCAL_TRASH &&
                        it.localState != LocalStorageState.THUMB_ONLY
                }
                .minByOrNull { it.createdAtMillis }
        }

        fun markUploading(id: Long): Int = synchronized(lock) {
            val current = photos[id] ?: return 0
            if (current.uploadStatus != UploadStatus.PENDING ||
                current.localState == LocalStorageState.LOCAL_TRASH ||
                current.localState == LocalStorageState.THUMB_ONLY
            ) {
                return 0
            }
            photos[id] = current.copy(uploadStatus = UploadStatus.UPLOADING, lastError = null)
            1
        }

        fun updateUploadProgress(id: Long, sessionUri: String?, uploadedBytes: Long): Int = synchronized(lock) {
            val current = photos[id] ?: return 0
            photos[id] = current.copy(uploadSessionUri = sessionUri, uploadedBytes = uploadedBytes)
            1
        }

        fun markUploaded(id: Long, driveFileId: String, driveFileUrl: String, uploadedBytes: Long): Int =
            synchronized(lock) {
                val current = photos[id] ?: return 0
                photos[id] = current.copy(
                    uploadStatus = UploadStatus.UPLOADED,
                    driveFileId = driveFileId,
                    driveFileUrl = driveFileUrl,
                    uploadedBytes = uploadedBytes,
                    uploadSessionUri = null,
                    lastError = null,
                )
                1
            }

        fun markFailed(
            id: Long,
            sessionUri: String?,
            uploadedBytes: Long,
            retryCount: Int,
            lastError: String,
        ): Int = synchronized(lock) {
            val current = photos[id] ?: return 0
            photos[id] = current.copy(
                uploadStatus = UploadStatus.FAILED,
                uploadSessionUri = sessionUri,
                uploadedBytes = uploadedBytes,
                retryCount = retryCount,
                lastError = lastError,
            )
            1
        }

        fun requeueFailedToPending(id: Long): Int = synchronized(lock) {
            val current = photos[id] ?: return 0
            if (current.uploadStatus != UploadStatus.FAILED) return 0
            photos[id] = current.copy(uploadStatus = UploadStatus.PENDING)
            1
        }

        fun requeueAllFailedToPending(): Int = synchronized(lock) {
            var count = 0
            photos.keys.toList().forEach { key ->
                val current = photos[key]!!
                if (current.uploadStatus == UploadStatus.FAILED) {
                    photos[key] = current.copy(uploadStatus = UploadStatus.PENDING)
                    count++
                }
            }
            count
        }

        fun recoverStuckUploadingToPending(): Int = synchronized(lock) {
            var count = 0
            photos.keys.toList().forEach { key ->
                val current = photos[key]!!
                if (current.uploadStatus == UploadStatus.UPLOADING) {
                    photos[key] = current.copy(uploadStatus = UploadStatus.PENDING)
                    count++
                }
            }
            count
        }

        fun countByStatus(status: UploadStatus): Int = synchronized(lock) {
            photos.values.count { it.uploadStatus == status }
        }
    }
}
