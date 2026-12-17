package com.camflow.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.camflow.core.data.db.UploadStatus
import com.camflow.core.hardware.formatBytesCompact
import com.camflow.core.hardware.formatSpeedMbps
import com.camflow.core.theme.CamFlowMonoStyles
import com.camflow.core.theme.CamFlowThemeTokens
import com.camflow.core.theme.CamFlowTypography

@Immutable
data class QueueItemUi(
    val photoId: Long,
    val fileName: String,
    val uploadStatus: UploadStatus,
    val uploadedBytes: Long,
    val totalBytes: Long,
    val bytesPerSec: Long = 0L,
    val retryCount: Int = 0,
    val lastError: String? = null,
) {
    val progressFraction: Float
        get() = if (totalBytes > 0L) {
            (uploadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

    val progressPercent: Int
        get() = (progressFraction * 100f).toInt().coerceIn(0, 100)
}

@Composable
fun QueueRow(
    item: QueueItemUi,
    onRetry: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CamFlowThemeTokens.colors
    val badgeVariant = when (item.uploadStatus) {
        UploadStatus.UPLOADED -> BadgeVariant.UPLOADED
        UploadStatus.UPLOADING -> BadgeVariant.UPLOADING
        UploadStatus.PENDING -> BadgeVariant.PENDING
        UploadStatus.FAILED -> BadgeVariant.FAILED
        UploadStatus.UNREVIEWED -> BadgeVariant.OFFLINE
        UploadStatus.REJECTED -> BadgeVariant.FAILED
    }

    val progressColor = when (item.uploadStatus) {
        UploadStatus.UPLOADING -> colors.accentPrimary
        UploadStatus.FAILED -> colors.statusError
        UploadStatus.UPLOADED -> colors.statusSuccess
        else -> colors.statusWarning
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(4.dp),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.borderDefault),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = item.fileName,
                        style = CamFlowMonoStyles.ExifReadout,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    StatusBadge(
                        label = item.uploadStatus.name,
                        variant = badgeVariant,
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                LinearProgressIndicator(
                    progress = { item.progressFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp),
                    color = progressColor,
                    trackColor = colors.bgSurfaceSubtle,
                )

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val bytesSummary = if (item.totalBytes > 0L) {
                        "${formatBytesCompact(item.uploadedBytes)} / ${formatBytesCompact(item.totalBytes)}"
                    } else {
                        "Menunggu export"
                    }
                    Text(
                        text = bytesSummary,
                        style = CamFlowTypography.labelSmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                    )

                    val rightMetric = when {
                        item.uploadStatus == UploadStatus.UPLOADING && item.bytesPerSec > 0L ->
                            "${item.progressPercent}% · ${formatSpeedMbps(item.bytesPerSec)}"

                        item.uploadStatus == UploadStatus.UPLOADING ->
                            "${item.progressPercent}%"

                        item.uploadStatus == UploadStatus.FAILED && item.retryCount > 0 ->
                            "Retry #${item.retryCount}"

                        else -> "FIFO"
                    }
                    Text(
                        text = rightMetric,
                        style = CamFlowTypography.labelSmall,
                        color = if (item.uploadStatus == UploadStatus.FAILED) {
                            colors.statusError
                        } else {
                            colors.textSecondary
                        },
                        maxLines = 1,
                    )
                }

                if (item.uploadStatus == UploadStatus.FAILED && !item.lastError.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = item.lastError,
                        style = CamFlowTypography.bodySmall,
                        color = colors.statusError,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (item.uploadStatus == UploadStatus.FAILED) {
                IconButton(
                    onClick = { onRetry(item.photoId) },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "Coba ulang upload ${item.fileName}",
                        tint = colors.accentPrimary,
                    )
                }
            }
        }
    }
}
