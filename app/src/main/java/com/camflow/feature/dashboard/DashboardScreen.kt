package com.camflow.feature.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cast
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.UsbOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.camflow.core.data.db.EventFolderEntity
import com.camflow.core.data.db.StorageBreakdown
import com.camflow.core.data.db.UploadStatus
import com.camflow.core.display.DisplayServerState
import com.camflow.core.hardware.CameraConnectionState
import com.camflow.core.hardware.CameraVendorProfile
import com.camflow.core.hardware.DeviceTelemetry
import com.camflow.core.theme.AppThemeMode
import com.camflow.core.theme.CamFlowMonoStyles
import com.camflow.core.theme.CamFlowTheme
import com.camflow.core.theme.CamFlowThemeTokens
import com.camflow.core.theme.CamFlowTypography
import com.camflow.core.upload.DriveAuthState
import com.camflow.core.upload.GoogleAccountProfile
import com.camflow.core.upload.MAX_CONCURRENT_UPLOADS
import com.camflow.ui.components.BadgeVariant
import com.camflow.ui.components.FrameRelayStatusBar
import com.camflow.ui.components.QrCodeSurface
import com.camflow.ui.components.QueueItemUi
import com.camflow.ui.components.QueueRow
import com.camflow.ui.components.RecoveryBanner
import com.camflow.ui.components.RecoveryBannerType
import com.camflow.ui.components.StatusBadge
import com.camflow.ui.components.StorageBreakdownBar

@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel,
    onNavigateToGallery: () -> Unit,
    onNavigateToLogin: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    DashboardScreenContent(
        uiState = uiState,
        onRecoveryAction = { bannerType ->
            when (bannerType) {
                RecoveryBannerType.OFFLINE_SIGNAL -> viewModel.retryFailedUploads()
                RecoveryBannerType.USB_WRONG_MODE -> viewModel.rescanUsb()
                RecoveryBannerType.USB_DISCONNECTED -> viewModel.requestUsbPermission()
                RecoveryBannerType.AUTH_EXPIRED -> onNavigateToLogin()
                RecoveryBannerType.DRIVE_QUOTA_FULL -> viewModel.resumeUploads()
            }
        },
        onRescanUsb = viewModel::rescanUsb,
        onRequestUsbPermission = viewModel::requestUsbPermission,
        onOpenFolderModal = viewModel::openFolderModal,
        onDismissFolderModal = viewModel::dismissFolderModal,
        onCreateEventFolder = viewModel::createOrSelectEventFolder,
        onSelectExistingEvent = viewModel::selectExistingEvent,
        onOpenSessionQrModal = viewModel::openSessionQrModal,
        onDismissSessionQrModal = viewModel::dismissSessionQrModal,
        onUploadSwitchModeSelected = viewModel::setUploadSwitchMode,
        onManageCacheClick = onNavigateToGallery,
        onToggleDisplayServer = viewModel::toggleDisplayServer,
        onRetryFailedAll = viewModel::retryFailedUploads,
        onRetrySinglePhoto = viewModel::retrySinglePhoto,
        modifier = modifier,
    )
}

@Composable
fun DashboardScreenContent(
    uiState: DashboardUiState,
    onRecoveryAction: (RecoveryBannerType) -> Unit,
    onRescanUsb: () -> Unit,
    onRequestUsbPermission: () -> Unit,
    onOpenFolderModal: () -> Unit,
    onDismissFolderModal: () -> Unit,
    onCreateEventFolder: (name: String, driveUrlOrId: String?, publicAccess: Boolean) -> Unit,
    onSelectExistingEvent: (Long) -> Unit,
    onOpenSessionQrModal: () -> Unit,
    onDismissSessionQrModal: () -> Unit,
    onUploadSwitchModeSelected: (DashboardUploadMode) -> Unit,
    onManageCacheClick: () -> Unit,
    onToggleDisplayServer: () -> Unit,
    onRetryFailedAll: () -> Unit,
    onRetrySinglePhoto: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CamFlowThemeTokens.colors
    val hasFailedInQueue = uiState.pendingQueue.any { it.uploadStatus == UploadStatus.FAILED }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bgCanvas),
    ) {
        FrameRelayStatusBar(
            cameraState = uiState.cameraState,
            authState = uiState.authState,
            telemetry = uiState.telemetry,
        )

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. Failure & Recovery Banners
            items(
                items = uiState.recoveryBanners,
                key = { banner -> "banner_${banner.type.name}" },
            ) { banner ->
                RecoveryBanner(
                    banner = banner,
                    onAction = onRecoveryAction,
                )
            }

            // 2. Camera USB Status Card + JPG-Only indicator
            item(key = "camera_status") {
                CameraUsbStatusCard(
                    cameraState = uiState.cameraState,
                    onRescanUsb = onRescanUsb,
                    onRequestUsbPermission = onRequestUsbPermission,
                )
            }

            // 3. Active Event Session Card (Drive Folder & Session QR)
            item(key = "active_event") {
                ActiveEventSessionCard(
                    activeEvent = uiState.activeEvent,
                    isOfflineMode = uiState.authState is DriveAuthState.OfflineMode ||
                        uiState.settings.offlineTetherMode,
                    onOpenFolderModal = onOpenFolderModal,
                    onOpenSessionQrModal = onOpenSessionQrModal,
                )
            }

            // 4. 3-Way Upload Mode Switch
            item(key = "upload_mode_switch") {
                UploadModeSwitchCard(
                    activeMode = uiState.uploadSwitchMode,
                    onModeSelected = onUploadSwitchModeSelected,
                )
            }

            // 5. Internal Storage Summary Widget
            item(key = "storage_summary") {
                StorageBreakdownBar(
                    breakdown = uiState.storageBreakdown,
                    deviceUsedBytes = uiState.telemetry.storageUsedBytes,
                    deviceTotalBytes = uiState.telemetry.storageTotalBytes,
                    onManageCacheClick = onManageCacheClick,
                )
            }

            // 6. External Display Control Card
            item(key = "external_display") {
                ExternalDisplayControlCard(
                    serverState = uiState.displayServerState,
                    hdmiState = uiState.hdmiState,
                    configuredPort = uiState.settings.displayPort,
                    onToggleServer = onToggleDisplayServer,
                )
            }

            // 7. FIFO Upload Queue Header + 3 Active Slots
            item(key = "queue_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = "Antrean Upload FIFO",
                            style = CamFlowTypography.titleSmall,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = "${uiState.activeSlots.size}/$MAX_CONCURRENT_UPLOADS slot aktif · ${uiState.pendingQueue.size} menunggu",
                            style = CamFlowMonoStyles.ExifReadout,
                            color = colors.textSecondary,
                        )
                    }

                    if (hasFailedInQueue) {
                        OutlinedButton(
                            onClick = onRetryFailedAll,
                            shape = RoundedCornerShape(4.dp),
                            border = BorderStroke(1.dp, colors.accentPrimary),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = "Coba ulang semua upload gagal",
                                tint = colors.accentPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Retry Gagal",
                                style = CamFlowTypography.labelLarge,
                                color = colors.accentPrimary,
                            )
                        }
                    }
                }
            }

            if (uiState.activeSlots.isEmpty() && uiState.pendingQueue.isEmpty()) {
                item(key = "queue_empty") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(6.dp),
                        color = colors.bgSurface,
                        border = BorderStroke(1.dp, colors.borderDefault),
                    ) {
                        Text(
                            text = "Antrean kosong. Ambil foto dari kamera USB-C untuk memulai transfer FIFO 3-slot.",
                            style = CamFlowTypography.bodySmall,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
            } else {
                items(
                    items = uiState.activeSlots,
                    key = { item -> "slot_${item.photoId}" },
                ) { slotItem ->
                    QueueRow(
                        item = slotItem,
                        onRetry = onRetrySinglePhoto,
                    )
                }

                items(
                    items = uiState.pendingQueue,
                    key = { item -> "pending_${item.photoId}" },
                ) { queuedItem ->
                    QueueRow(
                        item = queuedItem,
                        onRetry = onRetrySinglePhoto,
                    )
                }
            }
        }
    }

    if (uiState.showFolderModal) {
        EventFolderModal(
            events = uiState.events,
            activeEventId = uiState.activeEvent?.id,
            isOfflineMode = uiState.authState is DriveAuthState.OfflineMode ||
                uiState.settings.offlineTetherMode,
            isCreating = uiState.isCreatingEvent,
            errorMessage = uiState.eventError,
            onDismiss = onDismissFolderModal,
            onSelectExisting = onSelectExistingEvent,
            onCreateFolder = onCreateEventFolder,
        )
    }

    if (uiState.showSessionQrModal) {
        val activeEvent = uiState.activeEvent
        AlertDialog(
            onDismissRequest = onDismissSessionQrModal,
            containerColor = colors.bgSurface,
            shape = RoundedCornerShape(6.dp),
            title = {
                Text(
                    text = "QR Folder Sesi",
                    style = CamFlowTypography.titleMedium,
                    color = colors.textPrimary,
                )
            },
            text = {
                val folderUrl = activeEvent?.driveFolderUrl.orEmpty()
                if (folderUrl.isNotBlank()) {
                    QrCodeSurface(
                        content = folderUrl,
                        caption = activeEvent?.name ?: "Folder Event",
                    )
                } else {
                    Text(
                        text = "Event aktif belum memiliki link folder Google Drive publik. Buat atau tautkan folder Drive terlebih dahulu.",
                        style = CamFlowTypography.bodySmall,
                        color = colors.textSecondary,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onDismissSessionQrModal,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Tutup",
                        style = CamFlowTypography.labelLarge,
                        color = colors.accentPrimary,
                    )
                }
            },
        )
    }
}

@Composable
private fun CameraUsbStatusCard(
    cameraState: CameraConnectionState,
    onRescanUsb: () -> Unit,
    onRequestUsbPermission: () -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    val (title, detail, badge) = when (cameraState) {
        is CameraConnectionState.Connected -> Triple(
            "${cameraState.vendor.name} · ${cameraState.deviceName}",
            "PTP/MTP tethering siap menerima shutter kamera.",
            "CONNECTED" to BadgeVariant.USB_OK,
        )

        is CameraConnectionState.PermissionRequired -> Triple(
            "${cameraState.vendor.name} · ${cameraState.deviceName}",
            "Perlu izin akses USB OTG dari Android.",
            "PERM NEEDED" to BadgeVariant.PENDING,
        )

        is CameraConnectionState.WrongUsbMode -> Triple(
            "${cameraState.vendor.name} (Mass Storage)",
            cameraState.hint,
            "MSC MODE" to BadgeVariant.USB_ERROR,
        )

        CameraConnectionState.Disconnected -> Triple(
            "Kamera USB-C Tidak Terhubung",
            "Colok kabel USB-C OTG ke kamera dalam mode MTP/PC Remote.",
            "DISCONNECTED" to BadgeVariant.OFFLINE,
        )
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(6.dp),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.borderDefault),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = if (cameraState is CameraConnectionState.Connected) {
                            Icons.Outlined.Usb
                        } else {
                            Icons.Outlined.UsbOff
                        },
                        contentDescription = "Status USB kamera",
                        tint = when (cameraState) {
                            is CameraConnectionState.Connected -> colors.statusSuccess
                            is CameraConnectionState.WrongUsbMode -> colors.statusError
                            is CameraConnectionState.PermissionRequired -> colors.statusWarning
                            CameraConnectionState.Disconnected -> colors.textSecondary
                        },
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = title,
                        style = CamFlowTypography.titleSmall,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                StatusBadge(label = badge.first, variant = badge.second)
            }

            Text(
                text = detail,
                style = CamFlowTypography.bodySmall,
                color = colors.textSecondary,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusBadge(
                    label = "JPG-ONLY (RAW SKIPPED)",
                    variant = BadgeVariant.UPLOADING,
                )

                val actionText = if (cameraState is CameraConnectionState.PermissionRequired) {
                    "Izin USB"
                } else {
                    "Pindai USB"
                }
                OutlinedButton(
                    onClick = if (cameraState is CameraConnectionState.PermissionRequired) {
                        onRequestUsbPermission
                    } else {
                        onRescanUsb
                    },
                    shape = RoundedCornerShape(4.dp),
                    border = BorderStroke(1.dp, colors.borderDefault),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = actionText,
                        style = CamFlowTypography.labelLarge,
                        color = colors.textPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveEventSessionCard(
    activeEvent: EventFolderEntity?,
    isOfflineMode: Boolean,
    onOpenFolderModal: () -> Unit,
    onOpenSessionQrModal: () -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    val hasDriveLink = !activeEvent?.driveFolderUrl.isNullOrBlank()

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(6.dp),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.borderDefault),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FolderOpen,
                        contentDescription = "Folder event aktif",
                        tint = colors.accentPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = activeEvent?.name ?: "Belum Ada Sesi Event",
                        style = CamFlowTypography.titleSmall,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (activeEvent?.isLocked == true) {
                    StatusBadge(label = "LOCKED", variant = BadgeVariant.PENDING)
                } else if (isOfflineMode) {
                    StatusBadge(label = "LOCAL", variant = BadgeVariant.OFFLINE)
                } else if (hasDriveLink) {
                    StatusBadge(label = "PUBLIC 1X", variant = BadgeVariant.UPLOADED)
                }
            }

            Text(
                text = when {
                    hasDriveLink -> activeEvent?.driveFolderUrl.orEmpty()
                    activeEvent != null && isOfflineMode -> "Sesi lokal aktif (Offline Tether Mode, tanpa folder Drive)."
                    activeEvent != null -> "Folder lokal dibuat. Tautkan Google Drive untuk QR publik."
                    else -> "Buat folder sesi baru agar foto terorganisasi per event."
                },
                style = if (hasDriveLink) CamFlowMonoStyles.ExifReadout else CamFlowTypography.bodySmall,
                color = colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onOpenFolderModal,
                    shape = RoundedCornerShape(4.dp),
                    border = BorderStroke(1.dp, colors.borderDefault),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CreateNewFolder,
                        contentDescription = "Ganti atau tambah folder Drive",
                        tint = colors.textPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Ganti / Tambah Folder",
                        style = CamFlowTypography.labelLarge,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Button(
                    onClick = onOpenSessionQrModal,
                    enabled = hasDriveLink,
                    shape = RoundedCornerShape(4.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accentPrimary,
                        contentColor = Color(0xFFFFFFFF),
                    ),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.QrCode2,
                        contentDescription = "Tampilkan QR folder sesi",
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Session QR",
                        style = CamFlowTypography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun UploadModeSwitchCard(
    activeMode: DashboardUploadMode,
    onModeSelected: (DashboardUploadMode) -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(6.dp),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.borderDefault),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Mode Upload & External Display",
                style = CamFlowTypography.titleSmall,
                color = colors.textPrimary,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                UploadModeSegmentButton(
                    label = "Auto All",
                    icon = Icons.Outlined.Sync,
                    selected = activeMode == DashboardUploadMode.AUTO_ALL,
                    onClick = { onModeSelected(DashboardUploadMode.AUTO_ALL) },
                    modifier = Modifier.weight(1f),
                )
                UploadModeSegmentButton(
                    label = "Starred",
                    icon = Icons.Outlined.Star,
                    selected = activeMode == DashboardUploadMode.STARRED_ONLY,
                    onClick = { onModeSelected(DashboardUploadMode.STARRED_ONLY) },
                    modifier = Modifier.weight(1f),
                )
                UploadModeSegmentButton(
                    label = "Paused",
                    icon = Icons.Outlined.Pause,
                    selected = activeMode == DashboardUploadMode.PAUSED_MANUAL,
                    onClick = { onModeSelected(DashboardUploadMode.PAUSED_MANUAL) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun UploadModeSegmentButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CamFlowThemeTokens.colors
    Surface(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(4.dp),
        color = if (selected) colors.accentPrimary else colors.bgSurfaceSubtle,
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) colors.accentPrimary else colors.borderDefault,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (selected) Color(0xFFFFFFFF) else colors.textSecondary,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = label,
                style = CamFlowTypography.labelLarge,
                color = if (selected) Color(0xFFFFFFFF) else colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ExternalDisplayControlCard(
    serverState: DisplayServerState,
    hdmiState: com.camflow.core.display.HdmiDisplayState,
    configuredPort: Int,
    onToggleServer: () -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    val clipboardManager = LocalClipboardManager.current
    val displayUrl = serverState.url ?: "http://${serverState.hostAddress}:$configuredPort"
    var copied by remember(displayUrl) { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(6.dp),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.borderDefault),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Cast,
                        contentDescription = "External Display Server",
                        tint = if (serverState.isRunning) colors.statusSuccess else colors.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Column {
                        Text(
                            text = "External Display (WebSocket)",
                            style = CamFlowTypography.titleSmall,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = if (serverState.isRunning) {
                                "Aktif · ${serverState.connectedClients} klien terhubung"
                            } else {
                                "Nonaktif · Port :$configuredPort"
                            },
                            style = CamFlowMonoStyles.ExifReadout,
                            color = colors.textSecondary,
                        )
                    }
                }

                Switch(
                    checked = serverState.isRunning,
                    onCheckedChange = { onToggleServer() },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color(0xFFFFFFFF),
                        checkedTrackColor = colors.accentPrimary,
                    ),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.bgSurfaceSubtle, RoundedCornerShape(4.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = displayUrl,
                    style = CamFlowMonoStyles.ExifReadout,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        clipboardManager.setText(AnnotatedString(displayUrl))
                        copied = true
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = "Salin URL Display",
                        tint = colors.accentPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (copied) "Tersalin" else "Salin URL",
                        style = CamFlowTypography.labelLarge,
                        color = colors.accentPrimary,
                    )
                }
            }

            if (!serverState.lastError.isNullOrBlank()) {
                Text(
                    text = serverState.lastError,
                    style = CamFlowTypography.bodySmall,
                    color = colors.statusError,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Tv,
                    contentDescription = "HDMI Backup",
                    tint = if (hdmiState.isShowing) colors.statusSuccess else colors.textSecondary,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = when {
                        hdmiState.isShowing -> "HDMI Backup Aktif: ${hdmiState.displayName ?: "External Display"}"
                        hdmiState.isConnected -> "HDMI Terdeteksi (Siap Presentasi)"
                        else -> "HDMI Backup Standby (Gunakan WebSocket agar port USB-C bebas)"
                    },
                    style = CamFlowTypography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun EventFolderModal(
    events: List<EventFolderEntity>,
    activeEventId: Long?,
    isOfflineMode: Boolean,
    isCreating: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onSelectExisting: (Long) -> Unit,
    onCreateFolder: (name: String, driveUrlOrId: String?, publicAccess: Boolean) -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    var folderName by remember { mutableStateOf("") }
    var driveInput by remember { mutableStateOf("") }
    var publicAccess by remember { mutableStateOf(!isOfflineMode) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        shape = RoundedCornerShape(6.dp),
        title = {
            Text(
                text = "Ganti / Tambah Folder Event",
                style = CamFlowTypography.titleMedium,
                color = colors.textPrimary,
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = folderName,
                    onValueChange = { folderName = it },
                    label = { Text("Nama Event Baru") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = driveInput,
                    onValueChange = { driveInput = it },
                    label = { Text("Link / ID Folder Drive (Opsional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Izin Publik Folder 1x (anyone:reader)",
                        style = CamFlowTypography.bodySmall,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = publicAccess,
                        onCheckedChange = { publicAccess = it },
                        enabled = !isOfflineMode,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color(0xFFFFFFFF),
                            checkedTrackColor = colors.accentPrimary,
                        ),
                    )
                }

                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage,
                        style = CamFlowTypography.bodySmall,
                        color = colors.statusError,
                    )
                }

                if (events.isNotEmpty()) {
                    HorizontalDivider(thickness = 1.dp, color = colors.borderDefault)
                    Text(
                        text = "Pilih Sesi Tersimpan",
                        style = CamFlowTypography.labelLarge,
                        color = colors.textSecondary,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        events.forEach { event ->
                            val isSelected = event.id == activeEventId
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable { onSelectExisting(event.id) },
                                shape = RoundedCornerShape(4.dp),
                                color = if (isSelected) colors.bgSurfaceSubtle else colors.bgCanvas,
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = if (isSelected) colors.accentPrimary else colors.borderDefault,
                                ),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = event.name,
                                        style = CamFlowTypography.bodyMedium,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (event.isLocked) {
                                        Icon(
                                            imageVector = Icons.Outlined.Lock,
                                            contentDescription = "Event terkunci",
                                            tint = colors.statusWarning,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onCreateFolder(
                        folderName,
                        driveInput.takeIf { it.isNotBlank() },
                        publicAccess,
                    )
                },
                enabled = !isCreating,
                shape = RoundedCornerShape(4.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accentPrimary,
                    contentColor = Color(0xFFFFFFFF),
                ),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                if (isCreating) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = Color(0xFFFFFFFF),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Text(
                        text = "Buat Folder",
                        style = CamFlowTypography.labelLarge,
                    )
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = "Batal",
                    style = CamFlowTypography.labelLarge,
                    color = colors.textSecondary,
                )
            }
        },
    )
}

private fun sampleDashboardState(): DashboardUiState = DashboardUiState(
    telemetry = DeviceTelemetry(
        batteryPercent = 82,
        temperatureCelsius = 36.4f,
        isCharging = true,
        storageTotalBytes = 128_000_000_000L,
        storageUsedBytes = 48_500_000_000L,
    ),
    cameraState = CameraConnectionState.Connected(
        deviceName = "ILCE-7M4",
        vendor = CameraVendorProfile.SONY,
    ),
    authState = DriveAuthState.SignedIn(
        GoogleAccountProfile(email = "studio@framerelay.app", displayName = "Studio"),
    ),
    activeEvent = EventFolderEntity(
        id = 1L,
        name = "Wedding_Rina_2026",
        driveFolderId = "drv_folder_1",
        driveFolderUrl = "https://drive.google.com/drive/folders/drv_folder_1",
    ),
    uploadSwitchMode = DashboardUploadMode.AUTO_ALL,
    storageBreakdown = StorageBreakdown(
        uploadedBytes = 420_000_000L,
        keptBytes = 180_000_000L,
        pendingBytes = 95_000_000L,
        trashBytes = 45_000_000L,
        totalBytes = 740_000_000L,
    ),
    displayServerState = DisplayServerState(
        isRunning = true,
        hostAddress = "192.168.43.1",
        port = 8080,
        url = "http://192.168.43.1:8080",
        connectedClients = 2,
    ),
    activeSlots = listOf(
        QueueItemUi(
            photoId = 101L,
            fileName = "DSC00421.JPG",
            uploadStatus = UploadStatus.UPLOADING,
            uploadedBytes = 1_100_000L,
            totalBytes = 1_650_000L,
            bytesPerSec = 1_450_000L,
        ),
    ),
    pendingQueue = listOf(
        QueueItemUi(
            photoId = 102L,
            fileName = "DSC00422.JPG",
            uploadStatus = UploadStatus.PENDING,
            uploadedBytes = 0L,
            totalBytes = 1_520_000L,
        ),
    ),
)

@Preview(name = "Dashboard - Indoor Studio", showBackground = true)
@Composable
private fun DashboardPreviewIndoor() {
    CamFlowTheme(themeMode = AppThemeMode.INDOOR_STUDIO) {
        DashboardScreenContent(
            uiState = sampleDashboardState(),
            onRecoveryAction = {},
            onRescanUsb = {},
            onRequestUsbPermission = {},
            onOpenFolderModal = {},
            onDismissFolderModal = {},
            onCreateEventFolder = { _, _, _ -> },
            onSelectExistingEvent = {},
            onOpenSessionQrModal = {},
            onDismissSessionQrModal = {},
            onUploadSwitchModeSelected = {},
            onManageCacheClick = {},
            onToggleDisplayServer = {},
            onRetryFailedAll = {},
            onRetrySinglePhoto = {},
        )
    }
}

@Preview(name = "Dashboard - Outdoor Daylight", showBackground = true)
@Composable
private fun DashboardPreviewOutdoor() {
    CamFlowTheme(themeMode = AppThemeMode.OUTDOOR_DAYLIGHT) {
        DashboardScreenContent(
            uiState = sampleDashboardState(),
            onRecoveryAction = {},
            onRescanUsb = {},
            onRequestUsbPermission = {},
            onOpenFolderModal = {},
            onDismissFolderModal = {},
            onCreateEventFolder = { _, _, _ -> },
            onSelectExistingEvent = {},
            onOpenSessionQrModal = {},
            onDismissSessionQrModal = {},
            onUploadSwitchModeSelected = {},
            onManageCacheClick = {},
            onToggleDisplayServer = {},
            onRetryFailedAll = {},
            onRetrySinglePhoto = {},
        )
    }
}

@Preview(name = "Dashboard - Night OLED", showBackground = true)
@Composable
private fun DashboardPreviewNight() {
    CamFlowTheme(themeMode = AppThemeMode.NIGHT_DARKROOM) {
        DashboardScreenContent(
            uiState = sampleDashboardState(),
            onRecoveryAction = {},
            onRescanUsb = {},
            onRequestUsbPermission = {},
            onOpenFolderModal = {},
            onDismissFolderModal = {},
            onCreateEventFolder = { _, _, _ -> },
            onSelectExistingEvent = {},
            onOpenSessionQrModal = {},
            onDismissSessionQrModal = {},
            onUploadSwitchModeSelected = {},
            onManageCacheClick = {},
            onToggleDisplayServer = {},
            onRetryFailedAll = {},
            onRetrySinglePhoto = {},
        )
    }
}
