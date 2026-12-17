package com.camflow.core.display

import com.camflow.core.data.db.LocalStorageState
import com.camflow.core.data.db.PhotoItemEntity
import com.camflow.core.data.db.UploadStatus
import com.camflow.core.data.prefs.AppSettings
import com.camflow.core.data.prefs.UploadMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Single reactive source of truth for both the Ktor Embedded WebSocket display
 * and the Android HDMI [android.app.Presentation] backup display.
 */
class DisplayStateBroadcaster(
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {
    private val _state = MutableStateFlow(DisplayFrameState())
    val state: StateFlow<DisplayFrameState> = _state.asStateFlow()

    fun setOfflineMode(enabled: Boolean) {
        _state.update { current ->
            val showQr = !enabled
            val qrStatus = computeQrStatus(photo = current.photo, offlineMode = enabled)
            if (
                current.offlineMode == enabled &&
                current.showQrPanel == showQr &&
                current.qrStatus == qrStatus
            ) {
                current
            } else {
                current.copy(
                    offlineMode = enabled,
                    showQrPanel = showQr,
                    qrStatus = qrStatus,
                    updatedAtMillis = nowMillis(),
                )
            }
        }
    }

    fun setSyncMode(mode: DisplaySyncMode) {
        _state.update { current ->
            if (current.syncMode == mode) {
                current
            } else {
                current.copy(
                    syncMode = mode,
                    updatedAtMillis = nowMillis(),
                )
            }
        }
    }

    fun applySettings(settings: AppSettings) {
        val targetOffline = settings.offlineTetherMode
        val targetSyncMode = when {
            settings.uploadMode == UploadMode.MANUAL_QUICK_EDIT -> DisplaySyncMode.MANUAL_ONLY
            settings.displaySyncMode == DisplaySyncMode.STARRED_ONLY -> DisplaySyncMode.STARRED_ONLY
            else -> settings.uploadMode.toDisplaySyncMode()
        }
        _state.update { current ->
            val showQr = !targetOffline
            val qrStatus = computeQrStatus(photo = current.photo, offlineMode = targetOffline)
            if (
                current.offlineMode == targetOffline &&
                current.syncMode == targetSyncMode &&
                current.showQrPanel == showQr &&
                current.qrStatus == qrStatus
            ) {
                current
            } else {
                current.copy(
                    offlineMode = targetOffline,
                    syncMode = targetSyncMode,
                    showQrPanel = showQr,
                    qrStatus = qrStatus,
                    updatedAtMillis = nowMillis(),
                )
            }
        }
    }

    fun onPhotoCaptured(photo: PhotoItemEntity) {
        if (!photo.isDisplayable()) return
        _state.update { current ->
            val shouldPush = when (current.syncMode) {
                DisplaySyncMode.AUTO_ALL -> true
                DisplaySyncMode.STARRED_ONLY -> photo.isStarred
                DisplaySyncMode.MANUAL_ONLY -> false
            }
            if (!shouldPush) {
                current
            } else {
                buildFrameState(current = current, photo = photo.toDisplayedPhoto())
            }
        }
    }

    fun onPhotoStarred(photo: PhotoItemEntity) {
        if (!photo.isDisplayable()) return
        _state.update { current ->
            when {
                current.syncMode == DisplaySyncMode.STARRED_ONLY && photo.isStarred -> {
                    buildFrameState(current = current, photo = photo.toDisplayedPhoto())
                }
                current.photo?.photoId == photo.id -> {
                    buildFrameState(current = current, photo = photo.toDisplayedPhoto())
                }
                else -> current
            }
        }
    }

    fun onPhotoApprovedForUpload(photo: PhotoItemEntity) {
        if (!photo.isDisplayable()) return
        _state.update { current ->
            buildFrameState(current = current, photo = photo.toDisplayedPhoto())
        }
    }

    /**
     * Explicit "Push TV" action: pushes any non-trashed, non-rejected photo
     * regardless of the active [DisplaySyncMode].
     */
    fun pushPhotoToDisplay(photo: PhotoItemEntity) {
        if (!photo.isDisplayable()) return
        _state.update { current ->
            buildFrameState(current = current, photo = photo.toDisplayedPhoto())
        }
    }

    fun onPhotoUpdated(photo: PhotoItemEntity) {
        _state.update { current ->
            val isCurrent = current.photo?.photoId == photo.id
            if (!photo.isDisplayable()) {
                if (isCurrent) {
                    buildFrameState(current = current, photo = null)
                } else {
                    current
                }
            } else if (isCurrent) {
                buildFrameState(current = current, photo = photo.toDisplayedPhoto())
            } else if (current.photo == null && current.syncMode == DisplaySyncMode.AUTO_ALL) {
                buildFrameState(current = current, photo = photo.toDisplayedPhoto())
            } else {
                current
            }
        }
    }

    fun onPhotoUploaded(photo: PhotoItemEntity) {
        onPhotoUpdated(photo)
    }

    fun clearDisplay() {
        _state.update { current ->
            buildFrameState(current = current, photo = null)
        }
    }

    private fun buildFrameState(
        current: DisplayFrameState,
        photo: DisplayedPhoto?,
    ): DisplayFrameState {
        val showQr = !current.offlineMode
        val qrStatus = computeQrStatus(photo = photo, offlineMode = current.offlineMode)
        val imageAssetChanged = photo?.photoId != current.photo?.photoId ||
            photo?.localFullPath != current.photo?.localFullPath ||
            photo?.thumbPath != current.photo?.thumbPath
        val nextPhotoVersion = if (imageAssetChanged) {
            current.photoVersion + 1L
        } else {
            current.photoVersion
        }
        return current.copy(
            photo = photo,
            showQrPanel = showQr,
            qrStatus = qrStatus,
            photoVersion = nextPhotoVersion,
            updatedAtMillis = nowMillis(),
        )
    }

    private fun computeQrStatus(
        photo: DisplayedPhoto?,
        offlineMode: Boolean,
    ): DisplayQrStatus {
        if (offlineMode) return DisplayQrStatus.HIDDEN_OFFLINE
        if (photo == null) return DisplayQrStatus.GENERATING
        return when {
            photo.uploadStatus == UploadStatus.UPLOADED && !photo.driveFileUrl.isNullOrBlank() -> {
                DisplayQrStatus.READY
            }
            photo.uploadStatus == UploadStatus.FAILED -> {
                DisplayQrStatus.ERROR
            }
            else -> DisplayQrStatus.GENERATING
        }
    }

    private fun PhotoItemEntity.isDisplayable(): Boolean =
        localState != LocalStorageState.LOCAL_TRASH && uploadStatus != UploadStatus.REJECTED
}
