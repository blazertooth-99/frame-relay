package com.camflow.core.data.storage

import androidx.room.withTransaction
import com.camflow.core.data.db.CamFlowDatabase
import com.camflow.core.data.db.EventDao
import com.camflow.core.data.db.LocalStorageState
import com.camflow.core.data.db.PhotoDao
import com.camflow.core.data.db.PhotoItemEntity
import com.camflow.core.data.db.UploadStatus
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class TrashMoveResult(
    val movedIds: List<Long>,
    val skippedIds: List<Long>,
)

data class PurgeResult(
    val convertedToThumbOnlyIds: List<Long>,
    val deletedRecordIds: List<Long>,
    val freedBytes: Long,
)

data class CleanUploadedResult(
    val convertedToThumbOnlyIds: List<Long>,
    val freedBytes: Long,
)

data class LocalDeleteResult(
    val convertedToThumbOnlyIds: List<Long>,
    val skippedProtectedIds: List<Long>,
    val freedBytes: Long,
)

/**
 * Manages the 4-state local cache/trash lifecycle (`LOCAL_FULL`, `KEPT_PINNED`, `THUMB_ONLY`, `LOCAL_TRASH`).
 *
 * Non-negotiable safety invariants:
 * - Never deletes Google Drive files (local disk & Room metadata only).
 * - Never trashes or auto-cleans `KEPT_PINNED`, active uploads (`PENDING`, `UPLOADING`, `FAILED`), or locked events.
 * - `THUMB_ONLY` clears `localFullPath` & `fullFileSizeBytes = 0` while preserving `thumbPath` & `driveFileUrl`.
 * - `resetAndVacuumDb` refuses while any upload worker is active.
 */
class EventStorageManager(
    private val photoDao: PhotoDao,
    private val eventDao: EventDao,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit = { block -> block() },
    private val runClearAndVacuum: suspend () -> Unit = {},
    private val deletePhysicalFile: (String) -> Boolean = { path ->
        val file = File(path)
        !file.exists() || file.delete()
    },
) {
    /**
     * Returns only photos for `(eventId, dateKey)` that are safe to bulk-select for deletion:
     * `localState == LOCAL_FULL` AND `uploadStatus !in {PENDING, UPLOADING, FAILED}` AND event not locked.
     */
    suspend fun selectDeletableByDate(eventId: Long, dateKey: String): List<PhotoItemEntity> {
        val event = eventDao.getById(eventId)
        if (event?.isLocked == true) return emptyList()

        return photoDao.getByCaptureDateKey(eventId, dateKey).filter { photo ->
            photo.localState == LocalStorageState.LOCAL_FULL &&
                photo.uploadStatus !in ACTIVE_UPLOAD_STATUSES
        }
    }

    /**
     * Moves eligible photos to `LOCAL_TRASH` with `trashedAtMillis = nowMillis`.
     * Enforces safety lock: skips `KEPT_PINNED`, `THUMB_ONLY`, `LOCAL_TRASH`,
     * active uploads (`PENDING`, `UPLOADING`, `FAILED`), and any photo in a locked event.
     */
    suspend fun moveToTrashSafe(
        photoIds: List<Long>,
        nowMillis: Long = System.currentTimeMillis(),
    ): TrashMoveResult {
        if (photoIds.isEmpty()) return TrashMoveResult(emptyList(), emptyList())

        val photos = fetchPhotosByIdsChunked(photoIds)
        val lockCache = mutableMapOf<Long, Boolean>()
        val eligibleIds = mutableListOf<Long>()
        val skippedIds = mutableListOf<Long>()

        for (photo in photos) {
            val isEventLocked = lockCache.getOrPut(photo.eventId) {
                eventDao.getById(photo.eventId)?.isLocked == true
            }
            val isProtected = isEventLocked ||
                photo.localState != LocalStorageState.LOCAL_FULL ||
                photo.uploadStatus in ACTIVE_UPLOAD_STATUSES

            if (isProtected) {
                skippedIds += photo.id
            } else {
                eligibleIds += photo.id
            }
        }

        if (eligibleIds.isNotEmpty()) {
            for (chunk in eligibleIds.chunked(SQLITE_BIND_CHUNK_SIZE)) {
                photoDao.moveToTrash(chunk, nowMillis)
            }
        }
        return TrashMoveResult(movedIds = eligibleIds, skippedIds = skippedIds)
    }

    /**
     * Deletes local full-resolution JPGs for eligible `UPLOADED` + `LOCAL_FULL` photos in unlocked events,
     * converting them to `THUMB_ONLY` while preserving `thumbPath` & `driveFileUrl`.
     * Strictly protects `KEPT_PINNED`, `THUMB_ONLY`, `LOCAL_TRASH`, `PENDING`, `UPLOADING`, `FAILED`,
     * `UNREVIEWED`, `REJECTED`, and locked events. Never touches Google Drive.
     */
    suspend fun deleteLocalKeepThumbSafe(photoIds: List<Long>): LocalDeleteResult {
        if (photoIds.isEmpty()) return LocalDeleteResult(emptyList(), emptyList(), 0L)

        val photos = fetchPhotosByIdsChunked(photoIds)
        val lockCache = mutableMapOf<Long, Boolean>()
        val convertedIds = mutableListOf<Long>()
        val skippedIds = mutableListOf<Long>()
        var freedBytes = 0L

        for (photo in photos) {
            val isEventLocked = lockCache.getOrPut(photo.eventId) {
                eventDao.getById(photo.eventId)?.isLocked == true
            }
            val isProtected = isEventLocked ||
                photo.localState != LocalStorageState.LOCAL_FULL ||
                photo.uploadStatus != UploadStatus.UPLOADED

            if (isProtected) {
                skippedIds += photo.id
            } else {
                val fullDeleted = deleteFileOnIo(photo.localFullPath)
                if (fullDeleted) {
                    freedBytes += photo.fullFileSizeBytes
                }
                photoDao.convertToThumbOnly(photo.id)
                convertedIds += photo.id
            }
        }

        return LocalDeleteResult(
            convertedToThumbOnlyIds = convertedIds,
            skippedProtectedIds = skippedIds,
            freedBytes = freedBytes,
        )
    }

    /**
     * Toggles `KEPT_PINNED` <-> `LOCAL_FULL` for eligible photos (ignores `THUMB_ONLY` and `LOCAL_TRASH`).
     * Chunks SQLite `IN` binds by 500 to stay safely below SQLite parameter limits.
     */
    suspend fun setPinnedSafe(photoIds: List<Long>, pinned: Boolean): List<Long> {
        if (photoIds.isEmpty()) return emptyList()

        val photos = fetchPhotosByIdsChunked(photoIds)
        val eligibleIds = photos
            .filter {
                it.localState == LocalStorageState.LOCAL_FULL ||
                    it.localState == LocalStorageState.KEPT_PINNED
            }
            .map { it.id }

        if (eligibleIds.isEmpty()) return emptyList()

        val targetState = if (pinned) LocalStorageState.KEPT_PINNED else LocalStorageState.LOCAL_FULL
        for (chunk in eligibleIds.chunked(SQLITE_BIND_CHUNK_SIZE)) {
            photoDao.updatePinnedStateBatch(chunk, targetState)
        }
        return eligibleIds
    }

    /**
     * Restores `LOCAL_TRASH` photos back to `LOCAL_FULL` and clears `trashedAtMillis`.
     */
    suspend fun restoreFromTrash(photoIds: List<Long>): Int {
        if (photoIds.isEmpty()) return 0
        var totalRestored = 0
        for (chunk in photoIds.distinct().chunked(SQLITE_BIND_CHUNK_SIZE)) {
            totalRestored += photoDao.restoreFromTrash(chunk)
        }
        return totalRestored
    }

    /**
     * Auto-purges `LOCAL_TRASH` items older than 24 hours.
     * Uploaded items transition to `THUMB_ONLY` (preserving `thumbPath` & `driveFileUrl`).
     * Non-uploaded items are removed from disk and Room cleanly. Never touches Google Drive.
     */
    suspend fun purgeTrashOlderThan24h(nowMillis: Long = System.currentTimeMillis()): PurgeResult {
        val cutoffMillis = nowMillis - TRASH_RETENTION_MILLIS
        val expired = photoDao.getExpiredTrash(cutoffMillis)
        return purgeTrashItems(expired)
    }

    /**
     * Immediately empties all items in `LOCAL_TRASH`. Never touches Google Drive.
     */
    suspend fun emptyTrashNow(): PurgeResult {
        val trashItems = photoDao.getTrashItems()
        return purgeTrashItems(trashItems)
    }

    /**
     * Frees local full-resolution JPGs for unlocked `UPLOADED` + `LOCAL_FULL` photos
     * older than the newest [keepLastN] items, converting them to `THUMB_ONLY`.
     */
    suspend fun cleanUploadedToThumbOnly(keepLastN: Int = DEFAULT_KEEP_LAST_N): CleanUploadedResult {
        val safeKeep = keepLastN.coerceAtLeast(0)
        val candidates = photoDao.getUploadedLocalFullNewestFirst()
        if (candidates.isEmpty()) return CleanUploadedResult(emptyList(), 0L)

        val lockCache = mutableMapOf<Long, Boolean>()
        val unlockedCandidates = candidates.filter { photo ->
            val locked = lockCache.getOrPut(photo.eventId) {
                eventDao.getById(photo.eventId)?.isLocked == true
            }
            !locked
        }

        val toClean = unlockedCandidates.drop(safeKeep)
        val convertedIds = mutableListOf<Long>()
        var freedBytes = 0L

        for (photo in toClean) {
            val fullDeleted = deleteFileOnIo(photo.localFullPath)
            if (fullDeleted) {
                freedBytes += photo.fullFileSizeBytes
            }
            photoDao.convertToThumbOnly(photo.id)
            convertedIds += photo.id
        }

        return CleanUploadedResult(
            convertedToThumbOnlyIds = convertedIds,
            freedBytes = freedBytes,
        )
    }

    /**
     * Deletes an event folder and its local files/rows cleanly.
     * Refuses if the event is locked (`isLocked == true`) or has active uploads.
     * Commits DB transaction FIRST; deletes physical files ONLY after DB commit succeeds.
     * Never deletes remote Google Drive files.
     */
    suspend fun deleteEventFolder(eventId: Long): Result<Int> {
        val event = eventDao.getById(eventId)
            ?: return Result.failure(IllegalArgumentException("Event $eventId not found"))
        if (event.isLocked) {
            return Result.failure(IllegalStateException("Event $eventId is locked and cannot be deleted"))
        }
        val activeUploads = photoDao.countActiveUploadsForEvent(eventId)
        if (activeUploads > 0) {
            return Result.failure(
                IllegalStateException("Event $eventId has $activeUploads active upload(s); deletion refused"),
            )
        }

        val photos = photoDao.getByEventId(eventId)

        runInTransaction {
            photoDao.deleteByEventId(eventId)
            eventDao.deleteById(eventId)
        }

        withContext(ioDispatcher) {
            for (photo in photos) {
                photo.localFullPath?.let { deletePhysicalFile(it) }
                photo.thumbPath?.let { deletePhysicalFile(it) }
            }
        }

        return Result.success(photos.size)
    }

    /**
     * Clears Room tables and executes SQLite `VACUUM`.
     * Refuses if any upload worker is currently active (`activeUploadingCount > 0` or DB reports `UPLOADING > 0`).
     */
    suspend fun resetAndVacuumDb(activeUploadingCount: Int): Result<Unit> {
        if (activeUploadingCount > 0) {
            return Result.failure(
                IllegalStateException(
                    "Refused DB reset/VACUUM while $activeUploadingCount upload worker(s) are active",
                ),
            )
        }
        val dbUploadingCount = photoDao.countByUploadStatus(UploadStatus.UPLOADING)
        if (dbUploadingCount > 0) {
            return Result.failure(
                IllegalStateException(
                    "Refused DB reset/VACUUM while $dbUploadingCount photo(s) are UPLOADING in DB",
                ),
            )
        }
        runClearAndVacuum()
        return Result.success(Unit)
    }

    private suspend fun purgeTrashItems(items: List<PhotoItemEntity>): PurgeResult {
        if (items.isEmpty()) return PurgeResult(emptyList(), emptyList(), 0L)

        val convertedIds = mutableListOf<Long>()
        val deletedIds = mutableListOf<Long>()
        var freedBytes = 0L

        for (photo in items) {
            if (deleteFileOnIo(photo.localFullPath)) {
                freedBytes += photo.fullFileSizeBytes
            }

            if (photo.uploadStatus == UploadStatus.UPLOADED) {
                // Keep thumbPath & driveFileUrl intact for Gallery & QR scanning
                photoDao.convertToThumbOnly(photo.id)
                convertedIds += photo.id
            } else {
                if (deleteFileOnIo(photo.thumbPath)) {
                    freedBytes += photo.thumbFileSizeBytes
                }
                photoDao.deleteById(photo.id)
                deletedIds += photo.id
            }
        }

        return PurgeResult(
            convertedToThumbOnlyIds = convertedIds,
            deletedRecordIds = deletedIds,
            freedBytes = freedBytes,
        )
    }

    private suspend fun fetchPhotosByIdsChunked(photoIds: List<Long>): List<PhotoItemEntity> {
        val distinct = photoIds.distinct()
        if (distinct.isEmpty()) return emptyList()
        if (distinct.size <= SQLITE_BIND_CHUNK_SIZE) {
            return photoDao.getByIds(distinct)
        }
        val result = ArrayList<PhotoItemEntity>(distinct.size)
        for (chunk in distinct.chunked(SQLITE_BIND_CHUNK_SIZE)) {
            result.addAll(photoDao.getByIds(chunk))
        }
        return result
    }

    private suspend fun deleteFileOnIo(path: String?): Boolean {
        if (path == null) return false
        return withContext(ioDispatcher) { deletePhysicalFile(path) }
    }

    companion object {
        const val TRASH_RETENTION_MILLIS: Long = 24L * 60L * 60L * 1000L
        const val DEFAULT_KEEP_LAST_N: Int = 50
        const val SQLITE_BIND_CHUNK_SIZE: Int = 500

        val ACTIVE_UPLOAD_STATUSES: Set<UploadStatus> = setOf(
            UploadStatus.PENDING,
            UploadStatus.UPLOADING,
            UploadStatus.FAILED,
        )

        fun fromDatabase(
            database: CamFlowDatabase,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): EventStorageManager =
            EventStorageManager(
                photoDao = database.photoDao(),
                eventDao = database.eventDao(),
                ioDispatcher = ioDispatcher,
                runInTransaction = { block -> database.withTransaction { block() } },
                runClearAndVacuum = { database.clearAndVacuum() },
            )
    }
}
