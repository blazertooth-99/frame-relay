package com.camflow.core.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

enum class UploadStatus {
    UNREVIEWED,
    PENDING,
    UPLOADING,
    UPLOADED,
    FAILED,
    REJECTED,
}

enum class LocalStorageState {
    LOCAL_FULL,
    KEPT_PINNED,
    THUMB_ONLY,
    LOCAL_TRASH,
}

enum class PresetType {
    XMP_BASIC,
    CUBE_LUT,
}

@Entity(tableName = "event_folders")
data class EventFolderEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val name: String,
    val driveFolderId: String? = null,
    val driveFolderUrl: String? = null,
    val isLocked: Boolean = false,
    val createdAtMillis: Long = System.currentTimeMillis(),
)

/**
 * Metadata-only photo row (ZERO BLOB columns).
 * Physical JPGs live in internal filesDir; lightweight thumbnails (~40 KB) live in cacheDir.
 */
@Entity(
    tableName = "photos",
    foreignKeys = [
        ForeignKey(
            entity = EventFolderEntity::class,
            parentColumns = ["id"],
            childColumns = ["eventId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["captureDateKey"]),
        Index(value = ["eventId"]),
        Index(value = ["uploadStatus", "localState"]),
    ],
)
data class PhotoItemEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val eventId: Long,
    val fileName: String,
    val captureDateKey: String,
    val localFullPath: String? = null,
    val thumbPath: String? = null,
    val fullFileSizeBytes: Long = 0L,
    val thumbFileSizeBytes: Long = 0L,
    val exifJson: String? = null,
    val uploadStatus: UploadStatus = UploadStatus.UNREVIEWED,
    val localState: LocalStorageState = LocalStorageState.LOCAL_FULL,
    val isStarred: Boolean = false,
    val editRecipeJson: String? = null,
    val uploadSessionUri: String? = null,
    val uploadedBytes: Long = 0L,
    val driveFileId: String? = null,
    val driveFileUrl: String? = null,
    val retryCount: Int = 0,
    val lastError: String? = null,
    val trashedAtMillis: Long? = null,
    val createdAtMillis: Long = System.currentTimeMillis(),
)

@Entity(tableName = "presets")
data class PresetEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val name: String,
    val type: PresetType,
    val filePath: String,
    val parsedParamsJson: String? = null,
    val createdAtMillis: Long = System.currentTimeMillis(),
)

data class StorageBreakdown(
    val uploadedBytes: Long = 0L,
    val keptBytes: Long = 0L,
    val pendingBytes: Long = 0L,
    val trashBytes: Long = 0L,
    val totalBytes: Long = 0L,
)
