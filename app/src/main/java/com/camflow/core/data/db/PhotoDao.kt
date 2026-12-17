package com.camflow.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface PhotoDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(photo: PhotoItemEntity): Long

    @Update
    suspend fun update(photo: PhotoItemEntity)

    @Query("SELECT * FROM photos WHERE id = :photoId LIMIT 1")
    suspend fun getById(photoId: Long): PhotoItemEntity?

    @Query("SELECT * FROM photos WHERE id IN (:photoIds)")
    suspend fun getByIds(photoIds: List<Long>): List<PhotoItemEntity>

    @Query("SELECT * FROM photos WHERE eventId = :eventId ORDER BY createdAtMillis DESC")
    suspend fun getByEventId(eventId: Long): List<PhotoItemEntity>

    @Query(
        """
        SELECT * FROM photos
        WHERE uploadStatus = 'PENDING'
          AND localState NOT IN ('LOCAL_TRASH', 'THUMB_ONLY')
        ORDER BY createdAtMillis ASC
        LIMIT 1
        """,
    )
    suspend fun getNextPendingFifo(): PhotoItemEntity?

    @Query(
        """
        SELECT * FROM photos
        WHERE uploadStatus = 'PENDING'
          AND localState NOT IN ('LOCAL_TRASH', 'THUMB_ONLY')
        ORDER BY createdAtMillis ASC
        LIMIT :limit
        """,
    )
    suspend fun getPendingFifoBatch(limit: Int): List<PhotoItemEntity>

    @Query(
        """
        SELECT * FROM photos
        WHERE eventId = :eventId AND captureDateKey = :dateKey
        ORDER BY createdAtMillis DESC
        """,
    )
    suspend fun getByCaptureDateKey(eventId: Long, dateKey: String): List<PhotoItemEntity>

    @Query(
        """
        SELECT DISTINCT captureDateKey FROM photos
        WHERE eventId = :eventId AND localState != 'LOCAL_TRASH'
        ORDER BY captureDateKey DESC
        """,
    )
    suspend fun getDistinctCaptureDates(eventId: Long): List<String>

    @Query(
        """
        SELECT
            COALESCE(SUM(CASE WHEN localState = 'LOCAL_FULL' AND uploadStatus = 'UPLOADED' THEN fullFileSizeBytes ELSE 0 END), 0) AS uploadedBytes,
            COALESCE(SUM(CASE WHEN localState = 'KEPT_PINNED' THEN fullFileSizeBytes ELSE 0 END), 0) AS keptBytes,
            COALESCE(SUM(CASE WHEN localState = 'LOCAL_FULL' AND uploadStatus != 'UPLOADED' THEN fullFileSizeBytes ELSE 0 END), 0) AS pendingBytes,
            COALESCE(SUM(CASE WHEN localState = 'LOCAL_TRASH' THEN fullFileSizeBytes ELSE 0 END), 0) AS trashBytes,
            COALESCE(SUM(fullFileSizeBytes + thumbFileSizeBytes), 0) AS totalBytes
        FROM photos
        WHERE (:eventId IS NULL OR eventId = :eventId)
        """,
    )
    suspend fun getStorageBreakdown(eventId: Long? = null): StorageBreakdown

    @Query(
        """
        SELECT
            COALESCE(SUM(CASE WHEN localState = 'LOCAL_FULL' AND uploadStatus = 'UPLOADED' THEN fullFileSizeBytes ELSE 0 END), 0) AS uploadedBytes,
            COALESCE(SUM(CASE WHEN localState = 'KEPT_PINNED' THEN fullFileSizeBytes ELSE 0 END), 0) AS keptBytes,
            COALESCE(SUM(CASE WHEN localState = 'LOCAL_FULL' AND uploadStatus != 'UPLOADED' THEN fullFileSizeBytes ELSE 0 END), 0) AS pendingBytes,
            COALESCE(SUM(CASE WHEN localState = 'LOCAL_TRASH' THEN fullFileSizeBytes ELSE 0 END), 0) AS trashBytes,
            COALESCE(SUM(fullFileSizeBytes + thumbFileSizeBytes), 0) AS totalBytes
        FROM photos
        WHERE (:eventId IS NULL OR eventId = :eventId)
        """,
    )
    fun observeStorageBreakdown(eventId: Long? = null): Flow<StorageBreakdown>

    @Query("SELECT * FROM photos WHERE localState = 'LOCAL_TRASH' ORDER BY trashedAtMillis DESC")
    suspend fun getTrashItems(): List<PhotoItemEntity>

    @Query("SELECT * FROM photos WHERE localState = 'LOCAL_TRASH' ORDER BY trashedAtMillis DESC")
    fun observeTrashItems(): Flow<List<PhotoItemEntity>>

    @Query(
        """
        SELECT * FROM photos
        WHERE localState = 'LOCAL_TRASH'
          AND trashedAtMillis IS NOT NULL
          AND trashedAtMillis <= :cutoffMillis
        """,
    )
    suspend fun getExpiredTrash(cutoffMillis: Long): List<PhotoItemEntity>

    @Query(
        """
        SELECT * FROM photos
        WHERE uploadStatus = 'UPLOADED' AND localState = 'LOCAL_FULL'
        ORDER BY createdAtMillis DESC
        """,
    )
    suspend fun getUploadedLocalFullNewestFirst(): List<PhotoItemEntity>

    @Query(
        """
        UPDATE photos
        SET localState = :localState, trashedAtMillis = :trashedAtMillis
        WHERE id = :photoId
        """,
    )
    suspend fun updateLocalState(
        photoId: Long,
        localState: LocalStorageState,
        trashedAtMillis: Long? = null,
    ): Int

    @Query(
        """
        UPDATE photos
        SET localState = 'LOCAL_TRASH', trashedAtMillis = :trashedAtMillis
        WHERE id IN (:photoIds)
        """,
    )
    suspend fun moveToTrash(photoIds: List<Long>, trashedAtMillis: Long): Int

    @Query(
        """
        UPDATE photos
        SET localState = 'LOCAL_FULL', trashedAtMillis = NULL
        WHERE id IN (:photoIds) AND localState = 'LOCAL_TRASH'
        """,
    )
    suspend fun restoreFromTrash(photoIds: List<Long>): Int

    @Query(
        """
        UPDATE photos
        SET localFullPath = NULL,
            fullFileSizeBytes = 0,
            localState = 'THUMB_ONLY',
            trashedAtMillis = NULL
        WHERE id = :photoId
        """,
    )
    suspend fun convertToThumbOnly(photoId: Long): Int

    @Query(
        """
        SELECT COUNT(*) FROM photos
        WHERE eventId = :eventId
          AND uploadStatus IN ('PENDING', 'UPLOADING', 'FAILED')
        """,
    )
    suspend fun countActiveUploadsForEvent(eventId: Long): Int

    @Query("SELECT COUNT(*) FROM photos WHERE uploadStatus = :status")
    suspend fun countByUploadStatus(status: UploadStatus): Int

    @Query(
        """
        SELECT * FROM photos
        WHERE uploadStatus IN ('UPLOADING', 'PENDING', 'FAILED')
          AND localState NOT IN ('LOCAL_TRASH', 'THUMB_ONLY')
        ORDER BY
          CASE uploadStatus
            WHEN 'UPLOADING' THEN 0
            WHEN 'PENDING' THEN 1
            ELSE 2
          END,
          createdAtMillis ASC
        """,
    )
    fun observeQueuePhotos(): Flow<List<PhotoItemEntity>>

    @Query(
        """
        SELECT COUNT(*) FROM photos
        WHERE uploadStatus IN ('PENDING', 'UPLOADING')
          AND localState NOT IN ('LOCAL_TRASH', 'THUMB_ONLY')
        """,
    )
    fun observeActiveQueueCount(): Flow<Int>

    @Query(
        """
        SELECT COUNT(*) FROM photos
        WHERE uploadStatus IN ('PENDING', 'UPLOADING')
          AND localState NOT IN ('LOCAL_TRASH', 'THUMB_ONLY')
        """,
    )
    suspend fun countActiveQueuePhotos(): Int

    // Targeted atomic upload-status mutations (never overwrite localState, isStarred, or trashedAtMillis)
    @Query(
        """
        UPDATE photos
        SET uploadStatus = 'UPLOADING',
            lastError = NULL
        WHERE id = :photoId
          AND uploadStatus = 'PENDING'
          AND localState NOT IN ('LOCAL_TRASH', 'THUMB_ONLY')
        """,
    )
    suspend fun markUploading(photoId: Long): Int

    @Query(
        """
        UPDATE photos
        SET uploadSessionUri = :uploadSessionUri,
            uploadedBytes = :uploadedBytes
        WHERE id = :photoId
        """,
    )
    suspend fun updateUploadProgress(
        photoId: Long,
        uploadSessionUri: String?,
        uploadedBytes: Long,
    ): Int

    @Query(
        """
        UPDATE photos
        SET uploadStatus = 'UPLOADED',
            driveFileId = :driveFileId,
            driveFileUrl = :driveFileUrl,
            uploadedBytes = :uploadedBytes,
            uploadSessionUri = NULL,
            lastError = NULL
        WHERE id = :photoId
        """,
    )
    suspend fun markUploaded(
        photoId: Long,
        driveFileId: String,
        driveFileUrl: String,
        uploadedBytes: Long,
    ): Int

    @Query(
        """
        UPDATE photos
        SET uploadStatus = 'FAILED',
            uploadSessionUri = :uploadSessionUri,
            uploadedBytes = :uploadedBytes,
            retryCount = :retryCount,
            lastError = :lastError
        WHERE id = :photoId
        """,
    )
    suspend fun markFailed(
        photoId: Long,
        uploadSessionUri: String?,
        uploadedBytes: Long,
        retryCount: Int,
        lastError: String,
    ): Int

    @Query(
        """
        UPDATE photos
        SET uploadStatus = 'PENDING'
        WHERE id = :photoId
          AND uploadStatus = 'FAILED'
          AND localState NOT IN ('LOCAL_TRASH', 'THUMB_ONLY')
        """,
    )
    suspend fun requeueFailedToPending(photoId: Long): Int

    @Query(
        """
        UPDATE photos
        SET uploadStatus = 'PENDING'
        WHERE uploadStatus = 'FAILED'
          AND localState NOT IN ('LOCAL_TRASH', 'THUMB_ONLY')
        """,
    )
    suspend fun requeueAllFailedToPending(): Int

    @Query(
        """
        UPDATE photos
        SET uploadStatus = 'PENDING'
        WHERE uploadStatus = 'UPLOADING'
        """,
    )
    suspend fun recoverStuckUploadingToPending(): Int

    // Targeted atomic Quick Edit mutations (never overwrite localState, uploadStatus, isStarred, or trashedAtMillis)
    @Query("UPDATE photos SET editRecipeJson = :editRecipeJson WHERE id = :photoId")
    suspend fun updateEditRecipe(photoId: Long, editRecipeJson: String?): Int

    @Query("UPDATE photos SET editRecipeJson = :editRecipeJson WHERE id IN (:photoIds)")
    suspend fun updateEditRecipeBatch(photoIds: List<Long>, editRecipeJson: String?): Int

    // Targeted atomic Live Preview & Gallery mutations
    @Query("UPDATE photos SET isStarred = :isStarred WHERE id = :photoId")
    suspend fun updateStarred(photoId: Long, isStarred: Boolean): Int

    @Query(
        """
        UPDATE photos
        SET uploadStatus = 'PENDING', lastError = NULL
        WHERE id = :photoId
          AND uploadStatus IN ('UNREVIEWED', 'FAILED', 'REJECTED')
          AND localState NOT IN ('LOCAL_TRASH', 'THUMB_ONLY')
        """,
    )
    suspend fun enqueueForUpload(photoId: Long): Int

    @Query(
        """
        UPDATE photos
        SET uploadStatus = 'PENDING', lastError = NULL
        WHERE id IN (:photoIds)
          AND uploadStatus IN ('UNREVIEWED', 'FAILED', 'REJECTED')
          AND localState NOT IN ('LOCAL_TRASH', 'THUMB_ONLY')
        """,
    )
    suspend fun enqueueBatchForUpload(photoIds: List<Long>): Int

    @Query(
        """
        UPDATE photos
        SET uploadStatus = CASE WHEN uploadStatus = 'UPLOADED' THEN 'UPLOADED' ELSE 'REJECTED' END,
            localState = 'LOCAL_TRASH',
            trashedAtMillis = :trashedAtMillis
        WHERE id = :photoId
          AND uploadStatus != 'UPLOADING'
          AND localState = 'LOCAL_FULL'
        """,
    )
    suspend fun rejectAndMoveToTrash(photoId: Long, trashedAtMillis: Long): Int

    @Query(
        """
        UPDATE photos
        SET localState = :localState, trashedAtMillis = NULL
        WHERE id IN (:photoIds)
          AND localState IN ('LOCAL_FULL', 'KEPT_PINNED')
        """,
    )
    suspend fun updatePinnedStateBatch(photoIds: List<Long>, localState: LocalStorageState): Int

    @Query(
        """
        SELECT * FROM photos
        WHERE uploadStatus = 'FAILED'
        ORDER BY createdAtMillis ASC
        """,
    )
    suspend fun getFailedPhotos(): List<PhotoItemEntity>

    @Query("DELETE FROM photos WHERE id = :photoId")
    suspend fun deleteById(photoId: Long): Int

    @Query("DELETE FROM photos WHERE eventId = :eventId")
    suspend fun deleteByEventId(eventId: Long): Int

    // Gallery sorting queries (excluding LOCAL_TRASH)
    @Query(
        """
        SELECT * FROM photos
        WHERE eventId = :eventId AND localState != 'LOCAL_TRASH'
        ORDER BY createdAtMillis DESC
        """,
    )
    fun observeByEventNewestFirst(eventId: Long): Flow<List<PhotoItemEntity>>

    @Query(
        """
        SELECT * FROM photos
        WHERE eventId = :eventId AND localState != 'LOCAL_TRASH'
        ORDER BY createdAtMillis ASC
        """,
    )
    fun observeByEventOldestFirst(eventId: Long): Flow<List<PhotoItemEntity>>

    @Query(
        """
        SELECT * FROM photos
        WHERE eventId = :eventId AND localState != 'LOCAL_TRASH'
        ORDER BY fullFileSizeBytes DESC, createdAtMillis DESC
        """,
    )
    fun observeByEventLargestFirst(eventId: Long): Flow<List<PhotoItemEntity>>

    @Query(
        """
        SELECT * FROM photos
        WHERE eventId = :eventId AND localState != 'LOCAL_TRASH'
        ORDER BY isStarred DESC, createdAtMillis DESC
        """,
    )
    fun observeByEventStarredFirst(eventId: Long): Flow<List<PhotoItemEntity>>
}
