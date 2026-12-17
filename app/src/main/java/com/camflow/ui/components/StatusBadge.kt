package com.camflow.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.camflow.core.theme.CamFlowThemeTokens
import com.camflow.core.theme.CamFlowTypography

enum class BadgeVariant {
    UPLOADED,
    UPLOADING,
    PENDING,
    FAILED,
    OFFLINE,
    USB_OK,
    USB_ERROR,
}

@Composable
fun StatusBadge(
    label: String,
    variant: BadgeVariant,
    modifier: Modifier = Modifier,
) {
    val colors = CamFlowThemeTokens.colors
    val accent: Color = when (variant) {
        BadgeVariant.UPLOADED,
        BadgeVariant.USB_OK,
        -> colors.statusSuccess

        BadgeVariant.UPLOADING -> colors.statusInfo

        BadgeVariant.PENDING -> colors.statusWarning

        BadgeVariant.FAILED,
        BadgeVariant.USB_ERROR,
        -> colors.statusError

        BadgeVariant.OFFLINE -> colors.textSecondary
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(4.dp),
        color = accent.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
    ) {
        Text(
            text = label.uppercase(),
            style = CamFlowTypography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = accent,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
        )
    }
}
