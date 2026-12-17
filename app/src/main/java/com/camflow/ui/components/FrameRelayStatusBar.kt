package com.camflow.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.BatteryStd
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.camflow.core.hardware.CameraConnectionState
import com.camflow.core.hardware.DeviceTelemetry
import com.camflow.core.theme.CamFlowMonoStyles
import com.camflow.core.theme.CamFlowThemeTokens
import com.camflow.core.theme.CamFlowTypography
import com.camflow.core.upload.DriveAuthState
import java.util.Locale

@Composable
fun FrameRelayStatusBar(
    cameraState: CameraConnectionState,
    authState: DriveAuthState,
    telemetry: DeviceTelemetry,
    modifier: Modifier = Modifier,
) {
    val colors = CamFlowThemeTokens.colors
    val usbLabelAndVariant = when (cameraState) {
        is CameraConnectionState.Connected -> "USB OK" to BadgeVariant.USB_OK
        is CameraConnectionState.WrongUsbMode -> "USB MSC" to BadgeVariant.USB_ERROR
        is CameraConnectionState.PermissionRequired -> "USB PERM" to BadgeVariant.PENDING
        CameraConnectionState.Disconnected -> "NO USB" to BadgeVariant.OFFLINE
    }
    val authLabelAndVariant = when (authState) {
        is DriveAuthState.SignedIn -> "DRIVE" to BadgeVariant.UPLOADED
        DriveAuthState.OfflineMode -> "OFFLINE" to BadgeVariant.OFFLINE
        DriveAuthState.SignedOut -> "NO AUTH" to BadgeVariant.PENDING
    }

    val batteryColor = when {
        telemetry.batteryPercent <= 15 -> colors.statusError
        telemetry.batteryPercent <= 25 -> colors.statusWarning
        else -> colors.textPrimary
    }
    val tempColor = when {
        telemetry.temperatureCelsius >= 45f -> colors.statusError
        telemetry.temperatureCelsius >= 42f -> colors.statusWarning
        else -> colors.textSecondary
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.bgSurface),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f, fill = false),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "FRAMERELAY",
                    style = CamFlowTypography.labelLarge,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                StatusBadge(
                    label = usbLabelAndVariant.first,
                    variant = usbLabelAndVariant.second,
                )
                StatusBadge(
                    label = authLabelAndVariant.first,
                    variant = authLabelAndVariant.second,
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (telemetry.isCharging) {
                            Icons.Outlined.BatteryChargingFull
                        } else {
                            Icons.Outlined.BatteryStd
                        },
                        contentDescription = "Baterai",
                        tint = batteryColor,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    Text(
                        text = "${telemetry.batteryPercent}%",
                        style = CamFlowMonoStyles.ExifReadout,
                        color = batteryColor,
                        maxLines = 1,
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Outlined.Thermostat,
                        contentDescription = "Suhu perangkat",
                        tint = tempColor,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = String.format(Locale.US, "%.1f°C", telemetry.temperatureCelsius),
                        style = CamFlowMonoStyles.ExifReadout,
                        color = tempColor,
                        maxLines = 1,
                    )
                }
            }
        }
        HorizontalDivider(thickness = 1.dp, color = colors.borderDefault)
    }
}
