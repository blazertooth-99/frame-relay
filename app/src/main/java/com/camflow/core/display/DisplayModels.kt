package com.camflow.core.display

import com.camflow.core.data.db.PhotoItemEntity
import com.camflow.core.data.db.UploadStatus
import com.camflow.core.data.prefs.UploadMode

enum class DisplaySyncMode {
    AUTO_ALL,
    STARRED_ONLY,
    MANUAL_ONLY,
}

fun UploadMode.toDisplaySyncMode(): DisplaySyncMode = when (this) {
    UploadMode.AUTO_SOOC,
    UploadMode.AUTO_PRESET,
    -> DisplaySyncMode.AUTO_ALL
    UploadMode.MANUAL_QUICK_EDIT -> DisplaySyncMode.MANUAL_ONLY
}

enum class DisplayQrStatus {
    GENERATING,
    READY,
    HIDDEN_OFFLINE,
    ERROR,
}

data class DisplayedPhoto(
    val photoId: Long,
    val fileName: String,
    val captureDateKey: String,
    val uploadStatus: UploadStatus,
    val isStarred: Boolean,
    val driveFileUrl: String?,
    val exifJson: String?,
    val localFullPath: String?,
    val thumbPath: String?,
)

fun PhotoItemEntity.toDisplayedPhoto(): DisplayedPhoto = DisplayedPhoto(
    photoId = id,
    fileName = fileName,
    captureDateKey = captureDateKey,
    uploadStatus = uploadStatus,
    isStarred = isStarred,
    driveFileUrl = driveFileUrl,
    exifJson = exifJson,
    localFullPath = localFullPath,
    thumbPath = thumbPath,
)

data class DisplayFrameState(
    val photo: DisplayedPhoto? = null,
    val offlineMode: Boolean = false,
    val syncMode: DisplaySyncMode = DisplaySyncMode.AUTO_ALL,
    val showQrPanel: Boolean = true,
    val qrStatus: DisplayQrStatus = DisplayQrStatus.GENERATING,
    val photoVersion: Long = 0L,
    val updatedAtMillis: Long = 0L,
)

data class DisplayServerState(
    val isRunning: Boolean = false,
    val hostAddress: String = "127.0.0.1",
    val port: Int = 8080,
    val url: String? = null,
    val connectedClients: Int = 0,
    val lastError: String? = null,
)

data class HdmiDisplayState(
    val isConnected: Boolean = false,
    val displayId: Int? = null,
    val displayName: String? = null,
    val isShowing: Boolean = false,
    val lastError: String? = null,
)
