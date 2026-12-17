package com.camflow.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.camflow.core.imaging.QrGenerator
import com.camflow.core.theme.CamFlowColors
import com.camflow.core.theme.CamFlowMonoStyles
import com.camflow.core.theme.CamFlowTypography
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * High-contrast QR surface locked to pure `#FFFFFF` quiet-zone background and `#09090B` modules
 * across all 3 environmental themes (Indoor, Outdoor, Night OLED).
 */
@Composable
fun QrCodeSurface(
    content: String,
    caption: String,
    modifier: Modifier = Modifier,
    qrDisplaySize: Dp = 220.dp,
    qrPixelSize: Int = 512,
    onUrlCopied: (() -> Unit)? = null,
) {
    val clipboardManager = LocalClipboardManager.current
    var imageBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var generationError by remember { mutableStateOf<String?>(null) }
    var copiedFeedback by remember(content) { mutableStateOf(false) }

    LaunchedEffect(content, qrPixelSize) {
        if (content.isBlank()) {
            imageBitmap = null
            isLoading = false
            generationError = "URL belum tersedia"
            return@LaunchedEffect
        }

        isLoading = true
        generationError = null
        try {
            val generated = withContext(Dispatchers.Default) {
                QrGenerator.generateBitmap(content = content, sizePx = qrPixelSize).asImageBitmap()
            }
            imageBitmap = generated
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            imageBitmap = null
            generationError = err.message ?: "Gagal membuat QR Code"
        } finally {
            isLoading = false
        }
    }

    // Strict #FFFFFF quiet-zone & #09090B ink invariant regardless of active theme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(6.dp),
        color = CamFlowColors.QR_QUIET_ZONE_WHITE,
        border = BorderStroke(1.dp, CamFlowColors.QR_MODULE_BLACK.copy(alpha = 0.25f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(CamFlowColors.QR_QUIET_ZONE_WHITE)
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(qrDisplaySize)
                    .background(CamFlowColors.QR_QUIET_ZONE_WHITE)
                    .padding(8.dp),
                contentAlignment = Alignment.Center,
            ) {
                val activeImage = imageBitmap
                when {
                    isLoading -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(28.dp),
                            color = CamFlowColors.QR_MODULE_BLACK,
                            strokeWidth = 2.dp,
                        )
                    }

                    activeImage != null -> {
                        Image(
                            bitmap = activeImage,
                            contentDescription = "QR Code $caption",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(qrDisplaySize - 16.dp),
                        )
                    }

                    else -> {
                        Text(
                            text = generationError ?: "QR tidak tersedia",
                            style = CamFlowTypography.bodySmall,
                            color = CamFlowColors.QR_MODULE_BLACK,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = caption,
                style = CamFlowTypography.titleSmall,
                color = CamFlowColors.QR_MODULE_BLACK,
                textAlign = TextAlign.Center,
            )

            if (content.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = content,
                    style = CamFlowMonoStyles.ExifReadout,
                    color = CamFlowColors.QR_MODULE_BLACK.copy(alpha = 0.78f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedButton(
                    onClick = {
                        clipboardManager.setText(AnnotatedString(content))
                        copiedFeedback = true
                        onUrlCopied?.invoke()
                    },
                    shape = RoundedCornerShape(4.dp),
                    border = BorderStroke(1.dp, CamFlowColors.QR_MODULE_BLACK),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = "Salin URL",
                            tint = CamFlowColors.QR_MODULE_BLACK,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (copiedFeedback) "URL Tersalin" else "Salin Link",
                            style = CamFlowTypography.labelLarge,
                            color = CamFlowColors.QR_MODULE_BLACK,
                        )
                    }
                }
            }
        }
    }
}
