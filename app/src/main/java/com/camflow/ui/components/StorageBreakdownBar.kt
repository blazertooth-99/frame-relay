package com.camflow.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.camflow.core.data.db.StorageBreakdown
import com.camflow.core.hardware.formatBytesCompact
import com.camflow.core.theme.CamFlowMonoStyles
import com.camflow.core.theme.CamFlowThemeTokens
import com.camflow.core.theme.CamFlowTypography

@Composable
fun StorageBreakdownBar(
    breakdown: StorageBreakdown,
    deviceUsedBytes: Long,
    deviceTotalBytes: Long,
    modifier: Modifier = Modifier,
    onManageCacheClick: (() -> Unit)? = null,
) {
    val colors = CamFlowThemeTokens.colors
    val segmentTotal = (
        breakdown.uploadedBytes.coerceAtLeast(0L) +
            breakdown.keptBytes.coerceAtLeast(0L) +
            breakdown.pendingBytes.coerceAtLeast(0L) +
            breakdown.trashBytes.coerceAtLeast(0L)
        )

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(6.dp),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.borderDefault),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Penyimpanan Lokal",
                    style = CamFlowTypography.titleSmall,
                    color = colors.textPrimary,
                )
                val capacityText = if (deviceTotalBytes > 0L) {
                    "${formatBytesCompact(deviceUsedBytes)} / ${formatBytesCompact(deviceTotalBytes)}"
                } else {
                    "App ${formatBytesCompact(breakdown.totalBytes)}"
                }
                Text(
                    text = capacityText,
                    style = CamFlowMonoStyles.StorageMetric,
                    color = colors.textSecondary,
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // 4-segment proportional storage bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(colors.bgSurfaceSubtle),
            ) {
                if (segmentTotal > 0L) {
                    if (breakdown.uploadedBytes > 0L) {
                        Box(
                            modifier = Modifier
                                .weight(breakdown.uploadedBytes.toFloat())
                                .fillMaxHeight()
                                .background(colors.storageUploaded),
                        )
                    }
                    if (breakdown.keptBytes > 0L) {
                        Box(
                            modifier = Modifier
                                .weight(breakdown.keptBytes.toFloat())
                                .fillMaxHeight()
                                .background(colors.storageKept),
                        )
                    }
                    if (breakdown.pendingBytes > 0L) {
                        Box(
                            modifier = Modifier
                                .weight(breakdown.pendingBytes.toFloat())
                                .fillMaxHeight()
                                .background(colors.storagePending),
                        )
                    }
                    if (breakdown.trashBytes > 0L) {
                        Box(
                            modifier = Modifier
                                .weight(breakdown.trashBytes.toFloat())
                                .fillMaxHeight()
                                .background(colors.storageTrash),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StorageLegendItem(
                    label = "Uploaded",
                    bytes = breakdown.uploadedBytes,
                    color = colors.storageUploaded,
                    modifier = Modifier.weight(1f),
                )
                StorageLegendItem(
                    label = "Kept Pin",
                    bytes = breakdown.keptBytes,
                    color = colors.storageKept,
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StorageLegendItem(
                    label = "Pending",
                    bytes = breakdown.pendingBytes,
                    color = colors.storagePending,
                    modifier = Modifier.weight(1f),
                )
                StorageLegendItem(
                    label = "Trash",
                    bytes = breakdown.trashBytes,
                    color = colors.storageTrash,
                    modifier = Modifier.weight(1f),
                )
            }

            if (onManageCacheClick != null) {
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onManageCacheClick,
                    shape = RoundedCornerShape(4.dp),
                    border = BorderStroke(1.dp, colors.borderDefault),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Kelola Cache & Sampah (${formatBytesCompact(breakdown.totalBytes)})",
                        style = CamFlowTypography.labelLarge,
                        color = colors.textPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun StorageLegendItem(
    label: String,
    bytes: Long,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val colors = CamFlowThemeTokens.colors
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(color, RoundedCornerShape(2.dp)),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = CamFlowTypography.bodySmall,
                color = colors.textSecondary,
                maxLines = 1,
            )
        }
        Text(
            text = formatBytesCompact(bytes),
            style = CamFlowTypography.labelSmall,
            color = colors.textPrimary,
            maxLines = 1,
        )
    }
}
