package com.camflow.e2e

import com.camflow.core.data.db.EventDao
import com.camflow.core.data.db.EventFolderEntity
import com.camflow.core.data.db.LocalStorageState
import com.camflow.core.data.db.PhotoDao
import com.camflow.core.data.db.PhotoItemEntity
import com.camflow.core.data.db.PresetDao
import com.camflow.core.data.db.PresetEntity
import com.camflow.core.data.db.StorageBreakdown
import com.camflow.core.data.db.UploadStatus
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Thread-safe, SQL-faithful pure-JVM in-memory store implementing real [EventDao], [PhotoDao],
 * and [PresetDao] with reactive [MutableStateFlow] emissions matching Room `@Query` predicates.
 */
class InMemoryFrameRelayDb {

    private val lock = Any()

    private var nextEventId: Long = 1L
    private var nextPhotoId: Long = 1L
    private var nextPresetId: Long = 1L

    private val events = LinkedHashMap<Long, EventFolderEntity>()
    private val photos = LinkedHashMap<Long, PhotoItemEntity>()
    private val presets = LinkedHashMap<Long, PresetEntity>()

    private val eventsFlow = MutableStateFlow<List<EventFolderEntity>>(emptyList())
    private val photosFlow = MutableStateFlow<List<PhotoItemEntity>>(emptyList())
    private val presetsFlow = MutableStateFlow<List<PresetEntity>>(emptyList())

    private val _vacuumCount = AtomicInteger(0)
    val vacuumCount: Int
        get() = _vacuumCount.get()

    private val _claimedUploadOrder = Collections.synchronizedList(mutableListOf<Long>())
    val claimedUploadOrder: List<Long>
        get() = synchronized(_claimedUploadOrder) { _claimedUploadOrder.toList() }

    fun resetClaimedUploadOrder() {
        synchronized(_claimedUploadOrder) { _claimedUploadOrder.clear() }
    }

    suspend fun clearAndVacuum() {
        synchronized(lock) {
            photos.clear()
            events.clear()
            presets.clear()
            _vacuumCount.incrementAndGet()
            emitAllLocked()
        }
    }

    suspend fun runInTransaction(block: suspend () -> Unit) {
        block()
    }

    val eventDao: EventDao = object : EventDao {
        override suspend fun insert(event: EventFolderEntity): Long = synchronized(lock) {
            val assignedId = if (event.id == 0L) nextEventId++ else {
                if (event.id in events) {
                    throw IllegalStateException("UNIQUE constraint failed: event_folders.id=${event.id}")
                }
                if (event.id >= nextEventId) nextEventId = event.id + 1L
                event.id
            }
            events[assignedId] = event.copy(id = assignedId)
            emitEventsLocked()
            assignedId
        }

        override suspend fun update(event: EventFolderEntity) {
            synchronized(lock) {
                if (event.id in events) {
                    events[event.id] = event
                    emitEventsLocked()
                }
            }
        }

        override suspend fun getById(eventId: Long): EventFolderEntity? = synchronized(lock) {
            events[eventId]
        }

        override suspend fun getAll(): List<EventFolderEntity> = synchronized(lock) {
            events.values.sortedByDescending { it.createdAtMillis }
        }

        override fun observeAll(): Flow<List<EventFolderEntity>> = eventsFlow

        override suspend fun setLocked(eventId: Long, isLocked: Boolean) {
            synchronized(lock) {
                val existing = events[eventId] ?: return
                events[eventId] = existing.copy(isLocked = isLocked)
                emitEventsLocked()
            }
        }

        override suspend fun updateDriveFolder(
            eventId: Long,
            driveFolderId: String,
            driveFolderUrl: String,
        ) {
            synchronized(lock) {
                val existing = events[eventId] ?: return
                events[eventId] = existing.copy(
                    driveFolderId = driveFolderId,
                    driveFolderUrl = driveFolderUrl,
                )
                emitEventsLocked()
            }
        }

        override suspend fun deleteById(eventId: Long): Int = synchronized(lock) {
            val removed = events.remove(eventId) ?: return@synchronized 0
            // ForeignKey.CASCADE on photos.eventId
            val removedPhotos = photos.values.filter { it.eventId == removed.id }.map { it.id }
            removedPhotos.forEach { photos.remove(it) }
            emitEventsLocked()
            if (removedPhotos.isNotEmpty()) emitPhotosLocked()
            1
        }

        override fun observeLockedEventCount(): Flow<Int> =
            eventsFlow.map { list -> list.count { it.isLocked } }.distinctUntilChanged()

        override suspend fun countLockedEvents(): Int = synchronized(lock) {
            events.values.count { it.isLocked }
        }
    }

    val photoDao: PhotoDao = object : PhotoDao {
        override suspend fun insert(photo: PhotoItemEntity): Long = synchronized(lock) {
            val assignedId = if (photo.id == 0L) nextPhotoId++ else {
                if (photo.id in photos) {
                    throw IllegalStateException("UNIQUE constraint failed: photos.id=${photo.id}")
                }
                if (photo.id >= nextPhotoId) nextPhotoId = photo.id + 1L
                photo.id
            }
            photos[assignedId] = photo.copy(id = assignedId)
            emitPhotosLocked()
            assignedId
        }

        override suspend fun update(photo: PhotoItemEntity) {
            synchronized(lock) {
                if (photo.id in photos) {
                    photos[photo.id] = photo
                    emitPhotosLocked()
                }
            }
        }

        override suspend fun getById(photoId: Long): PhotoItemEntity? = synchronized(lock) {
            photos[photoId]
        }

        override suspend fun getByIds(photoIds: List<Long>): List<PhotoItemEntity> = synchronized(lock) {
            val idSet = photoIds.toSet()
            photos.values.filter { it.id in idSet }
        }

        override suspend fun getByEventId(eventId: Long): List<PhotoItemEntity> = synchronized(lock) {
            photos.values
                .filter { it.eventId == eventId }
                .sortedByDescending { it.createdAtMillis }
        }

        override suspend fun getNextPendingFifo(): PhotoItemEntity? = synchronized(lock) {
            photos.values
                .asSequence()
                .filter {
                    it.uploadStatus == UploadStatus.PENDING &&
                        it.localState != LocalStorageState.LOCAL_TRASH &&
                        it.localState != LocalStorageState.THUMB_ONLY
                }
                .sortedWith(compareBy<PhotoItemEntity> { it.createdAtMillis }.thenBy { it.id })
                .firstOrNull()
        }

        override suspend fun getPendingFifoBatch(limit: Int): List<PhotoItemEntity> = synchronized(lock) {
            if (limit <= 0) return@synchronized emptyList()
            photos.values
                .asSequence()
                .filter {
                    it.uploadStatus == UploadStatus.PENDING &&
                        it.localState != LocalStorageState.LOCAL_TRASH &&
                        it.localState != LocalStorageState.THUMB_ONLY
                }
                .sortedWith(compareBy<PhotoItemEntity> { it.createdAtMillis }.thenBy { it.id })
                .take(limit)
                .toList()
        }

        override suspend fun getByCaptureDateKey(eventId: Long, dateKey: String): List<PhotoItemEntity> =
            synchronized(lock) {
                photos.values
                    .filter { it.eventId == eventId && it.captureDateKey == dateKey }
                    .sortedByDescending { it.createdAtMillis }
            }

        override suspend fun getDistinctCaptureDates(eventId: Long): List<String> = synchronized(lock) {
            photos.values
                .asSequence()
                .filter { it.eventId == eventId && it.localState != LocalStorageState.LOCAL_TRASH }
                .map { it.captureDateKey }
                .distinct()
                .sortedDescending()
                .toList()
        }

        override suspend fun getStorageBreakdown(eventId: Long?): StorageBreakdown = synchronized(lock) {
            computeStorageBreakdown(photos.values, eventId)
        }

        override fun observeStorageBreakdown(eventId: Long?): Flow<StorageBreakdown> =
            photosFlow.map { list -> computeStorageBreakdown(list, eventId) }.distinctUntilChanged()

        override suspend fun getTrashItems(): List<PhotoItemEntity> = synchronized(lock) {
            photos.values
                .filter { it.localState == LocalStorageState.LOCAL_TRASH }
                .sortedByDescending { it.trashedAtMillis ?: Long.MIN_VALUE }
        }

        override fun observeTrashItems(): Flow<List<PhotoItemEntity>> =
            photosFlow.map { list ->
                list.filter { it.localState == LocalStorageState.LOCAL_TRASH }
                    .sortedByDescending { it.trashedAtMillis ?: Long.MIN_VALUE }
            }

        override suspend fun getExpiredTrash(cutoffMillis: Long): List<PhotoItemEntity> = synchronized(lock) {
            photos.values.filter {
                it.localState == LocalStorageState.LOCAL_TRASH &&
                    it.trashedAtMillis != null &&
                    it.trashedAtMillis <= cutoffMillis
            }
        }

        override suspend fun getUploadedLocalFullNewestFirst(): List<PhotoItemEntity> = synchronized(lock) {
            photos.values
                .filter {
                    it.uploadStatus == UploadStatus.UPLOADED &&
                        it.localState == LocalStorageState.LOCAL_FULL
                }
                .sortedByDescending { it.createdAtMillis }
        }

        override suspend fun updateLocalState(
            photoId: Long,
            localState: LocalStorageState,
            trashedAtMillis: Long?,
        ): Int = synchronized(lock) {
            val existing = photos[photoId] ?: return@synchronized 0
            photos[photoId] = existing.copy(
                localState = localState,
                trashedAtMillis = trashedAtMillis,
            )
            emitPhotosLocked()
            1
        }

        override suspend fun moveToTrash(photoIds: List<Long>, trashedAtMillis: Long): Int =
            synchronized(lock) {
                var updated = 0
                for (id in photoIds) {
                    val existing = photos[id] ?: continue
                    photos[id] = existing.copy(
                        localState = LocalStorageState.LOCAL_TRASH,
                        trashedAtMillis = trashedAtMillis,
                    )
                    updated++
                }
                if (updated > 0) emitPhotosLocked()
                updated
            }

        override suspend fun restoreFromTrash(photoIds: List<Long>): Int = synchronized(lock) {
            var updated = 0
            for (id in photoIds) {
                val existing = photos[id] ?: continue
                if (existing.localState == LocalStorageState.LOCAL_TRASH) {
                    photos[id] = existing.copy(
                        localState = LocalStorageState.LOCAL_FULL,
                        trashedAtMillis = null,
                    )
                    updated++
                }
            }
            if (updated > 0) emitPhotosLocked()
            updated
        }

        override suspend fun convertToThumbOnly(photoId: Long): Int = synchronized(lock) {
            val existing = photos[photoId] ?: return@synchronized 0
            photos[photoId] = existing.copy(
                localFullPath = null,
                fullFileSizeBytes = 0L,
                localState = LocalStorageState.THUMB_ONLY,
                trashedAtMillis = null,
            )
            emitPhotosLocked()
            1
        }

        override suspend fun countActiveUploadsForEvent(eventId: Long): Int = synchronized(lock) {
            photos.values.count {
                it.eventId == eventId &&
                    (it.uploadStatus == UploadStatus.PENDING ||
                        it.uploadStatus == UploadStatus.UPLOADING ||
                        it.uploadStatus == UploadStatus.FAILED)
            }
        }

        override suspend fun countByUploadStatus(status: UploadStatus): Int = synchronized(lock) {
            photos.values.count { it.uploadStatus == status }
        }

        override fun observeQueuePhotos(): Flow<List<PhotoItemEntity>> =
            photosFlow.map { list ->
                list.filter {
                    (it.uploadStatus == UploadStatus.UPLOADING ||
                        it.uploadStatus == UploadStatus.PENDING ||
                        it.uploadStatus == UploadStatus.FAILED) &&
                        it.localState != LocalStorageState.LOCAL_TRASH &&
                        it.localState != LocalStorageState.THUMB_ONLY
                }.sortedWith(
                    compareBy<PhotoItemEntity> {
                        when (it.uploadStatus) {
                            UploadStatus.UPLOADING -> 0
                            UploadStatus.PENDING -> 1
                            else -> 2
                        }
                    }.thenBy { it.createdAtMillis },
                )
            }

        override fun observeActiveQueueCount(): Flow<Int> =
            photosFlow.map { list ->
                list.count {
                    (it.uploadStatus == UploadStatus.PENDING || it.uploadStatus == UploadStatus.UPLOADING) &&
                        it.localState != LocalStorageState.LOCAL_TRASH &&
                        it.localState != LocalStorageState.THUMB_ONLY
                }
            }.distinctUntilChanged()

        override suspend fun countActiveQueuePhotos(): Int = synchronized(lock) {
            photos.values.count {
                (it.uploadStatus == UploadStatus.PENDING || it.uploadStatus == UploadStatus.UPLOADING) &&
                    it.localState != LocalStorageState.LOCAL_TRASH &&
                    it.localState != LocalStorageState.THUMB_ONLY
            }
        }

        override suspend fun markUploading(photoId: Long): Int = synchronized(lock) {
            val existing = photos[photoId] ?: return@synchronized 0
            if (existing.uploadStatus != UploadStatus.PENDING ||
                existing.localState == LocalStorageState.LOCAL_TRASH ||
                existing.localState == LocalStorageState.THUMB_ONLY
            ) {
                return@synchronized 0
            }
            photos[photoId] = existing.copy(
                uploadStatus = UploadStatus.UPLOADING,
                lastError = null,
            )
            _claimedUploadOrder.add(photoId)
            emitPhotosLocked()
            1
        }

        override suspend fun updateUploadProgress(
            photoId: Long,
            uploadSessionUri: String?,
            uploadedBytes: Long,
        ): Int = synchronized(lock) {
            val existing = photos[photoId] ?: return@synchronized 0
            photos[photoId] = existing.copy(
                uploadSessionUri = uploadSessionUri,
                uploadedBytes = uploadedBytes,
            )
            emitPhotosLocked()
            1
        }

        override suspend fun markUploaded(
            photoId: Long,
            driveFileId: String,
            driveFileUrl: String,
            uploadedBytes: Long,
        ): Int = synchronized(lock) {
            val existing = photos[photoId] ?: return@synchronized 0
            photos[photoId] = existing.copy(
                uploadStatus = UploadStatus.UPLOADED,
                driveFileId = driveFileId,
                driveFileUrl = driveFileUrl,
                uploadedBytes = uploadedBytes,
                uploadSessionUri = null,
                lastError = null,
            )
            emitPhotosLocked()
            1
        }

        override suspend fun markFailed(
            photoId: Long,
            uploadSessionUri: String?,
            uploadedBytes: Long,
            retryCount: Int,
            lastError: String,
        ): Int = synchronized(lock) {
            val existing = photos[photoId] ?: return@synchronized 0
            photos[photoId] = existing.copy(
                uploadStatus = UploadStatus.FAILED,
                uploadSessionUri = uploadSessionUri,
                uploadedBytes = uploadedBytes,
                retryCount = retryCount,
                lastError = lastError,
            )
            emitPhotosLocked()
            1
        }

        override suspend fun requeueFailedToPending(photoId: Long): Int = synchronized(lock) {
            val existing = photos[photoId] ?: return@synchronized 0
            if (existing.uploadStatus != UploadStatus.FAILED ||
                existing.localState == LocalStorageState.LOCAL_TRASH ||
                existing.localState == LocalStorageState.THUMB_ONLY
            ) {
                return@synchronized 0
            }
            photos[photoId] = existing.copy(uploadStatus = UploadStatus.PENDING)
            emitPhotosLocked()
            1
        }

        override suspend fun requeueAllFailedToPending(): Int = synchronized(lock) {
            var count = 0
            for ((id, existing) in photos.entries.toList()) {
                if (existing.uploadStatus == UploadStatus.FAILED &&
                    existing.localState != LocalStorageState.LOCAL_TRASH &&
                    existing.localState != LocalStorageState.THUMB_ONLY
                ) {
                    photos[id] = existing.copy(uploadStatus = UploadStatus.PENDING)
                    count++
                }
            }
            if (count > 0) emitPhotosLocked()
            count
        }

        override suspend fun recoverStuckUploadingToPending(): Int = synchronized(lock) {
            var count = 0
            for ((id, existing) in photos.entries.toList()) {
                if (existing.uploadStatus == UploadStatus.UPLOADING) {
                    photos[id] = existing.copy(uploadStatus = UploadStatus.PENDING)
                    count++
                }
            }
            if (count > 0) emitPhotosLocked()
            count
        }

        override suspend fun updateEditRecipe(photoId: Long, editRecipeJson: String?): Int =
            synchronized(lock) {
                val existing = photos[photoId] ?: return@synchronized 0
                photos[photoId] = existing.copy(editRecipeJson = editRecipeJson)
                emitPhotosLocked()
                1
            }

        override suspend fun updateEditRecipeBatch(photoIds: List<Long>, editRecipeJson: String?): Int =
            synchronized(lock) {
                var updated = 0
                for (id in photoIds) {
                    val existing = photos[id] ?: continue
                    photos[id] = existing.copy(editRecipeJson = editRecipeJson)
                    updated++
                }
                if (updated > 0) emitPhotosLocked()
                updated
            }

        override suspend fun updateStarred(photoId: Long, isStarred: Boolean): Int = synchronized(lock) {
            val existing = photos[photoId] ?: return@synchronized 0
            photos[photoId] = existing.copy(isStarred = isStarred)
            emitPhotosLocked()
            1
        }

        override suspend fun enqueueForUpload(photoId: Long): Int = synchronized(lock) {
            val existing = photos[photoId] ?: return@synchronized 0
            val eligibleStatus = existing.uploadStatus == UploadStatus.UNREVIEWED ||
                existing.uploadStatus == UploadStatus.FAILED ||
                existing.uploadStatus == UploadStatus.REJECTED
            val eligibleState = existing.localState != LocalStorageState.LOCAL_TRASH &&
                existing.localState != LocalStorageState.THUMB_ONLY
            if (!eligibleStatus || !eligibleState) return@synchronized 0
            photos[photoId] = existing.copy(uploadStatus = UploadStatus.PENDING, lastError = null)
            emitPhotosLocked()
            1
        }

        override suspend fun enqueueBatchForUpload(photoIds: List<Long>): Int = synchronized(lock) {
            var updated = 0
            for (id in photoIds) {
                val existing = photos[id] ?: continue
                val eligibleStatus = existing.uploadStatus == UploadStatus.UNREVIEWED ||
                    existing.uploadStatus == UploadStatus.FAILED ||
                    existing.uploadStatus == UploadStatus.REJECTED
                val eligibleState = existing.localState != LocalStorageState.LOCAL_TRASH &&
                    existing.localState != LocalStorageState.THUMB_ONLY
                if (eligibleStatus && eligibleState) {
                    photos[id] = existing.copy(uploadStatus = UploadStatus.PENDING, lastError = null)
                    updated++
                }
            }
            if (updated > 0) emitPhotosLocked()
            updated
        }

        override suspend fun rejectAndMoveToTrash(photoId: Long, trashedAtMillis: Long): Int =
            synchronized(lock) {
                val existing = photos[photoId] ?: return@synchronized 0
                if (existing.uploadStatus == UploadStatus.UPLOADING ||
                    existing.localState != LocalStorageState.LOCAL_FULL
                ) {
                    return@synchronized 0
                }
                val nextStatus = if (existing.uploadStatus == UploadStatus.UPLOADED) {
                    UploadStatus.UPLOADED
                } else {
                    UploadStatus.REJECTED
                }
                photos[photoId] = existing.copy(
                    uploadStatus = nextStatus,
                    localState = LocalStorageState.LOCAL_TRASH,
                    trashedAtMillis = trashedAtMillis,
                )
                emitPhotosLocked()
                1
            }

        override suspend fun updatePinnedStateBatch(
            photoIds: List<Long>,
            localState: LocalStorageState,
        ): Int = synchronized(lock) {
            var updated = 0
            for (id in photoIds) {
                val existing = photos[id] ?: continue
                if (existing.localState == LocalStorageState.LOCAL_FULL ||
                    existing.localState == LocalStorageState.KEPT_PINNED
                ) {
                    photos[id] = existing.copy(localState = localState, trashedAtMillis = null)
                    updated++
                }
            }
            if (updated > 0) emitPhotosLocked()
            updated
        }

        override suspend fun getFailedPhotos(): List<PhotoItemEntity> = synchronized(lock) {
            photos.values
                .filter { it.uploadStatus == UploadStatus.FAILED }
                .sortedBy { it.createdAtMillis }
        }

        override suspend fun deleteById(photoId: Long): Int = synchronized(lock) {
            if (photos.remove(photoId) != null) {
                emitPhotosLocked()
                1
            } else {
                0
            }
        }

        override suspend fun deleteByEventId(eventId: Long): Int = synchronized(lock) {
            val matching = photos.values.filter { it.eventId == eventId }.map { it.id }
            matching.forEach { photos.remove(it) }
            if (matching.isNotEmpty()) emitPhotosLocked()
            matching.size
        }

        override fun observeByEventNewestFirst(eventId: Long): Flow<List<PhotoItemEntity>> =
            photosFlow.map { list ->
                list.filter { it.eventId == eventId && it.localState != LocalStorageState.LOCAL_TRASH }
                    .sortedByDescending { it.createdAtMillis }
            }

        override fun observeByEventOldestFirst(eventId: Long): Flow<List<PhotoItemEntity>> =
            photosFlow.map { list ->
                list.filter { it.eventId == eventId && it.localState != LocalStorageState.LOCAL_TRASH }
                    .sortedBy { it.createdAtMillis }
            }

        override fun observeByEventLargestFirst(eventId: Long): Flow<List<PhotoItemEntity>> =
            photosFlow.map { list ->
                list.filter { it.eventId == eventId && it.localState != LocalStorageState.LOCAL_TRASH }
                    .sortedWith(
                        compareByDescending<PhotoItemEntity> { it.fullFileSizeBytes }
                            .thenByDescending { it.createdAtMillis },
                    )
            }

        override fun observeByEventStarredFirst(eventId: Long): Flow<List<PhotoItemEntity>> =
            photosFlow.map { list ->
                list.filter { it.eventId == eventId && it.localState != LocalStorageState.LOCAL_TRASH }
                    .sortedWith(
                        compareByDescending<PhotoItemEntity> { it.isStarred }
                            .thenByDescending { it.createdAtMillis },
                    )
            }
    }

    val presetDao: PresetDao = object : PresetDao {
        override suspend fun insert(preset: PresetEntity): Long = synchronized(lock) {
            val assignedId = if (preset.id == 0L) nextPresetId++ else {
                if (preset.id >= nextPresetId) nextPresetId = preset.id + 1L
                preset.id
            }
            presets[assignedId] = preset.copy(id = assignedId)
            emitPresetsLocked()
            assignedId
        }

        override suspend fun getById(presetId: Long): PresetEntity? = synchronized(lock) {
            presets[presetId]
        }

        override suspend fun getAll(): List<PresetEntity> = synchronized(lock) {
            presets.values.sortedByDescending { it.createdAtMillis }
        }

        override fun observeAll(): Flow<List<PresetEntity>> = presetsFlow

        override suspend fun deleteById(presetId: Long): Int = synchronized(lock) {
            if (presets.remove(presetId) != null) {
                emitPresetsLocked()
                1
            } else {
                0
            }
        }
    }

    private fun computeStorageBreakdown(
        items: Collection<PhotoItemEntity>,
        eventId: Long?,
    ): StorageBreakdown {
        var uploadedBytes = 0L
        var keptBytes = 0L
        var pendingBytes = 0L
        var trashBytes = 0L
        var totalBytes = 0L

        for (photo in items) {
            if (eventId != null && photo.eventId != eventId) continue
            when (photo.localState) {
                LocalStorageState.LOCAL_FULL -> {
                    if (photo.uploadStatus == UploadStatus.UPLOADED) {
                        uploadedBytes += photo.fullFileSizeBytes
                    } else {
                        pendingBytes += photo.fullFileSizeBytes
                    }
                }
                LocalStorageState.KEPT_PINNED -> keptBytes += photo.fullFileSizeBytes
                LocalStorageState.LOCAL_TRASH -> trashBytes += photo.fullFileSizeBytes
                LocalStorageState.THUMB_ONLY -> Unit
            }
            totalBytes += photo.fullFileSizeBytes + photo.thumbFileSizeBytes
        }

        return StorageBreakdown(
            uploadedBytes = uploadedBytes,
            keptBytes = keptBytes,
            pendingBytes = pendingBytes,
            trashBytes = trashBytes,
            totalBytes = totalBytes,
        )
    }

    private fun emitAllLocked() {
        emitEventsLocked()
        emitPhotosLocked()
        emitPresetsLocked()
    }

    private fun emitEventsLocked() {
        eventsFlow.value = events.values.sortedByDescending { it.createdAtMillis }
    }

    private fun emitPhotosLocked() {
        photosFlow.value = photos.values.toList()
    }

    private fun emitPresetsLocked() {
        presetsFlow.value = presets.values.sortedByDescending { it.createdAtMillis }
    }
}
