package com.camflow.feature.login

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.UsbOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.camflow.core.hardware.CameraConnectionState
import com.camflow.core.hardware.CameraVendorProfile
import com.camflow.core.theme.AppThemeMode
import com.camflow.core.theme.CamFlowMonoStyles
import com.camflow.core.theme.CamFlowTheme
import com.camflow.core.theme.CamFlowThemeTokens
import com.camflow.core.theme.CamFlowTypography
import com.camflow.core.upload.DriveAuthState
import com.camflow.ui.components.BadgeVariant
import com.camflow.ui.components.RecoveryBanner
import com.camflow.ui.components.RecoveryBannerModel
import com.camflow.ui.components.RecoveryBannerType
import com.camflow.ui.components.StatusBadge

@Composable
fun LoginScreen(
    viewModel: LoginViewModel,
    serverClientId: String,
    onNavigateToDashboard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LoginScreenContent(
        uiState = uiState,
        onSignInClick = {
            viewModel.signInWithGoogle(
                uiContext = context,
                serverClientId = serverClientId,
                onSignedIn = onNavigateToDashboard,
            )
        },
        onOfflineTetherClick = {
            viewModel.startOfflineTetherMode(onEntered = onNavigateToDashboard)
        },
        onContinueSignedIn = onNavigateToDashboard,
        onRescanUsb = viewModel::rescanUsb,
        onRequestUsbPermission = viewModel::requestUsbPermission,
        onDismissError = viewModel::clearError,
        modifier = modifier,
    )
}

@Composable
fun LoginScreenContent(
    uiState: LoginUiState,
    onSignInClick: () -> Unit,
    onOfflineTetherClick: () -> Unit,
    onContinueSignedIn: () -> Unit,
    onRescanUsb: () -> Unit,
    onRequestUsbPermission: () -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CamFlowThemeTokens.colors

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bgCanvas)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Brand & Field Mode Header
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "FRAMERELAY",
                    style = CamFlowTypography.headlineSmall,
                    color = colors.textPrimary,
                )
                StatusBadge(
                    label = "PTP JPG-ONLY",
                    variant = BadgeVariant.USB_OK,
                )
            }
            Text(
                text = "USB-C Tether to Drive & Live Display",
                style = CamFlowTypography.bodyMedium,
                color = colors.textSecondary,
            )
            Text(
                text = "Scope minimal drive.file · 3-Slot FIFO · External Display :8080",
                style = CamFlowMonoStyles.ExifReadout,
                color = colors.textSecondary,
            )
        }

        HorizontalDivider(thickness = 1.dp, color = colors.borderDefault)

        // Error Banner (if any)
        if (!uiState.errorMessage.isNullOrBlank()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(4.dp),
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.statusError),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WarningAmber,
                        contentDescription = "Kesalahan login",
                        tint = colors.statusError,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = uiState.errorMessage,
                        style = CamFlowTypography.bodySmall,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = onDismissError,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Tutup pesan kesalahan",
                            tint = colors.textSecondary,
                        )
                    }
                }
            }
        }

        // Auth Action Panel
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(6.dp),
            color = colors.bgSurface,
            border = BorderStroke(1.dp, colors.borderDefault),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Akses Sesi & Sinkronisasi Cloud",
                    style = CamFlowTypography.titleSmall,
                    color = colors.textPrimary,
                )

                val signedIn = uiState.authState as? DriveAuthState.SignedIn
                if (signedIn != null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(4.dp),
                        color = colors.bgSurfaceSubtle,
                        border = BorderStroke(1.dp, colors.statusSuccess.copy(alpha = 0.6f)),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CheckCircle,
                                contentDescription = "Akun Google aktif",
                                tint = colors.statusSuccess,
                                modifier = Modifier.size(18.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = signedIn.profile.displayName ?: "Akun Google Aktif",
                                    style = CamFlowTypography.titleSmall,
                                    color = colors.textPrimary,
                                )
                                Text(
                                    text = signedIn.profile.email,
                                    style = CamFlowMonoStyles.ExifReadout,
                                    color = colors.textSecondary,
                                )
                            }
                        }
                    }

                    Button(
                        onClick = onContinueSignedIn,
                        shape = RoundedCornerShape(4.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentPrimary,
                            contentColor = Color(0xFFFFFFFF),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp),
                    ) {
                        Text(
                            text = "Masuk ke Dashboard",
                            style = CamFlowTypography.labelLarge,
                        )
                    }
                } else {
                    Button(
                        onClick = onSignInClick,
                        enabled = !uiState.isSigningIn,
                        shape = RoundedCornerShape(4.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentPrimary,
                            contentColor = Color(0xFFFFFFFF),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp),
                    ) {
                        if (uiState.isSigningIn) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = Color(0xFFFFFFFF),
                                strokeWidth = 2.dp,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Menghubungkan Google Drive...",
                                style = CamFlowTypography.labelLarge,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.CloudUpload,
                                contentDescription = "Google Drive",
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Masuk dengan Google Account",
                                style = CamFlowTypography.labelLarge,
                            )
                        }
                    }
                }

                // Mandatory Non-Blocking Offline Tether Entry
                OutlinedButton(
                    onClick = onOfflineTetherClick,
                    shape = RoundedCornerShape(4.dp),
                    border = BorderStroke(1.dp, colors.borderDefault),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp),
                ) {
                    Text(
                        text = "Start Offline Tether Mode (Local Only)",
                        style = CamFlowTypography.labelLarge,
                        color = colors.textPrimary,
                    )
                }

                Text(
                    text = "Offline Tether Mode mengaktifkan USB capture, Live Preview HP, dan Local WebSocket Display tanpa login atau internet.",
                    style = CamFlowTypography.bodySmall,
                    color = colors.textSecondary,
                )
            }
        }

        // Hardware Preflight Checklist Card
        HardwarePreflightCard(
            cameraState = uiState.cameraState,
            onRescanUsb = onRescanUsb,
            onRequestUsbPermission = onRequestUsbPermission,
        )
    }
}

@Composable
private fun HardwarePreflightCard(
    cameraState: CameraConnectionState,
    onRescanUsb: () -> Unit,
    onRequestUsbPermission: () -> Unit,
) {
    val colors = CamFlowThemeTokens.colors
    val headerBadge = when (cameraState) {
        is CameraConnectionState.Connected -> "READY" to BadgeVariant.USB_OK
        is CameraConnectionState.WrongUsbMode -> "WRONG MODE" to BadgeVariant.USB_ERROR
        is CameraConnectionState.PermissionRequired -> "PERM NEEDED" to BadgeVariant.PENDING
        CameraConnectionState.Disconnected -> "STANDBY" to BadgeVariant.OFFLINE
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
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Hardware Preflight Checklist",
                    style = CamFlowTypography.titleSmall,
                    color = colors.textPrimary,
                )
                StatusBadge(label = headerBadge.first, variant = headerBadge.second)
            }

            HorizontalDivider(thickness = 1.dp, color = colors.borderDefault)

            when (cameraState) {
                is CameraConnectionState.Connected -> {
                    PreflightRow(
                        icon = Icons.Outlined.Usb,
                        iconTint = colors.statusSuccess,
                        title = "Kamera Terdeteksi (PTP/MTP)",
                        detail = "${cameraState.vendor.name} · ${cameraState.deviceName}",
                    )
                    PreflightRow(
                        icon = Icons.Outlined.CheckCircle,
                        iconTint = colors.statusSuccess,
                        title = "Filter Transfer Aktif",
                        detail = "JPG-Only (RAW .ARW/.CR3/.NEF/.RAF/.DNG dilewati otomatis)",
                    )
                }

                is CameraConnectionState.PermissionRequired -> {
                    PreflightRow(
                        icon = Icons.Outlined.Usb,
                        iconTint = colors.statusWarning,
                        title = "Izin USB OTG Diperlukan",
                        detail = "${cameraState.vendor.name} · ${cameraState.deviceName}",
                    )
                    Button(
                        onClick = onRequestUsbPermission,
                        shape = RoundedCornerShape(4.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentPrimary,
                            contentColor = Color(0xFFFFFFFF),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = "Berikan Izin USB OTG",
                            style = CamFlowTypography.labelLarge,
                        )
                    }
                }

                is CameraConnectionState.WrongUsbMode -> {
                    RecoveryBanner(
                        banner = RecoveryBannerModel(
                            type = RecoveryBannerType.USB_WRONG_MODE,
                            title = "Kamera dalam Mode Mass Storage (MSC)",
                            detail = "${cameraState.vendor.name}: ${cameraState.hint}",
                            actionLabel = "Pindai Ulang USB",
                        ),
                        onAction = { onRescanUsb() },
                    )
                }

                CameraConnectionState.Disconnected -> {
                    PreflightRow(
                        icon = Icons.Outlined.UsbOff,
                        iconTint = colors.textSecondary,
                        title = "Belum Ada Kamera USB-C OTG",
                        detail = "Sambungkan kabel USB-C data dan atur kamera ke mode MTP / PTP / PC Remote.",
                    )
                }
            }

            if (cameraState !is CameraConnectionState.WrongUsbMode) {
                OutlinedButton(
                    onClick = onRescanUsb,
                    shape = RoundedCornerShape(4.dp),
                    border = BorderStroke(1.dp, colors.borderDefault),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "Pindai ulang USB",
                        tint = colors.textPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Pindai Ulang Perangkat USB",
                        style = CamFlowTypography.labelLarge,
                        color = colors.textPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun PreflightRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconTint: Color,
    title: String,
    detail: String,
) {
    val colors = CamFlowThemeTokens.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = title,
            tint = iconTint,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(18.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = CamFlowTypography.titleSmall,
                color = colors.textPrimary,
            )
            Text(
                text = detail,
                style = CamFlowTypography.bodySmall,
                color = colors.textSecondary,
            )
        }
    }
}

@Preview(name = "Login - Indoor Studio", showBackground = true)
@Composable
private fun LoginPreviewIndoor() {
    CamFlowTheme(themeMode = AppThemeMode.INDOOR_STUDIO) {
        LoginScreenContent(
            uiState = LoginUiState(
                cameraState = CameraConnectionState.Connected(
                    deviceName = "ILCE-7M4",
                    vendor = CameraVendorProfile.SONY,
                ),
            ),
            onSignInClick = {},
            onOfflineTetherClick = {},
            onContinueSignedIn = {},
            onRescanUsb = {},
            onRequestUsbPermission = {},
            onDismissError = {},
        )
    }
}

@Preview(name = "Login - Outdoor Daylight", showBackground = true)
@Composable
private fun LoginPreviewOutdoor() {
    CamFlowTheme(themeMode = AppThemeMode.OUTDOOR_DAYLIGHT) {
        LoginScreenContent(
            uiState = LoginUiState(
                cameraState = CameraConnectionState.WrongUsbMode(
                    vendor = CameraVendorProfile.SONY,
                    hint = CameraVendorProfile.SONY.pcRemoteHint,
                ),
            ),
            onSignInClick = {},
            onOfflineTetherClick = {},
            onContinueSignedIn = {},
            onRescanUsb = {},
            onRequestUsbPermission = {},
            onDismissError = {},
        )
    }
}

@Preview(name = "Login - Night OLED", showBackground = true)
@Composable
private fun LoginPreviewNight() {
    CamFlowTheme(themeMode = AppThemeMode.NIGHT_DARKROOM) {
        LoginScreenContent(
            uiState = LoginUiState(
                cameraState = CameraConnectionState.Disconnected,
            ),
            onSignInClick = {},
            onOfflineTetherClick = {},
            onContinueSignedIn = {},
            onRescanUsb = {},
            onRequestUsbPermission = {},
            onDismissError = {},
        )
    }
}
