package com.camflow.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.UsbOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.camflow.core.theme.CamFlowThemeTokens
import com.camflow.core.theme.CamFlowTypography

enum class RecoveryBannerType {
    OFFLINE_SIGNAL,
    USB_WRONG_MODE,
    USB_DISCONNECTED,
    AUTH_EXPIRED,
    DRIVE_QUOTA_FULL,
}

@Immutable
data class RecoveryBannerModel(
    val type: RecoveryBannerType,
    val title: String,
    val detail: String,
    val actionLabel: String,
)

@Composable
fun RecoveryBanner(
    banner: RecoveryBannerModel,
    onAction: (RecoveryBannerType) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CamFlowThemeTokens.colors
    val severityColor: Color = when (banner.type) {
        RecoveryBannerType.USB_WRONG_MODE,
        RecoveryBannerType.AUTH_EXPIRED,
        RecoveryBannerType.DRIVE_QUOTA_FULL,
        -> colors.statusError

        RecoveryBannerType.OFFLINE_SIGNAL,
        RecoveryBannerType.USB_DISCONNECTED,
        -> colors.statusWarning
    }

    val icon = when (banner.type) {
        RecoveryBannerType.OFFLINE_SIGNAL -> Icons.Outlined.CloudOff
        RecoveryBannerType.USB_WRONG_MODE,
        RecoveryBannerType.USB_DISCONNECTED,
        -> Icons.Outlined.UsbOff

        RecoveryBannerType.AUTH_EXPIRED -> Icons.Outlined.WarningAmber
        RecoveryBannerType.DRIVE_QUOTA_FULL -> Icons.Outlined.ErrorOutline
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(4.dp),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, severityColor.copy(alpha = 0.7f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
        ) {
            // Left severity stripe differentiates critical halt vs recoverable warning in outdoor glare
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(severityColor),
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = banner.title,
                        tint = severityColor,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = banner.title,
                        style = CamFlowTypography.titleSmall,
                        color = colors.textPrimary,
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = banner.detail,
                    style = CamFlowTypography.bodySmall,
                    color = colors.textSecondary,
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedButton(
                    onClick = { onAction(banner.type) },
                    shape = RoundedCornerShape(4.dp),
                    border = BorderStroke(1.dp, severityColor),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = banner.actionLabel,
                        style = CamFlowTypography.labelLarge,
                        color = severityColor,
                    )
                }
            }
        }
    }
}
