package com.camflow.core.imaging

import com.camflow.core.data.prefs.WatermarkPosition
import kotlin.math.roundToInt

data class IntSize(
    val width: Int,
    val height: Int,
)

data class RectFCompat(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

/**
 * Pure JVM geometry helpers for resize dimensions and watermark placement (zero Android imports).
 */
object ImageMath {
    fun computeTargetDimensions(
        srcWidth: Int,
        srcHeight: Int,
        maxEdgePx: Int?,
    ): IntSize {
        require(srcWidth > 0 && srcHeight > 0) {
            "Source dimensions must be positive: ${srcWidth}x$srcHeight"
        }
        if (maxEdgePx == null) {
            return IntSize(srcWidth, srcHeight)
        }
        require(maxEdgePx > 0) {
            "maxEdgePx must be positive: $maxEdgePx"
        }

        val longestEdge = maxOf(srcWidth, srcHeight)
        if (longestEdge <= maxEdgePx) {
            return IntSize(srcWidth, srcHeight)
        }

        val scale = maxEdgePx.toDouble() / longestEdge.toDouble()
        return if (srcWidth >= srcHeight) {
            IntSize(
                width = maxEdgePx,
                height = (srcHeight * scale).roundToInt().coerceAtLeast(1),
            )
        } else {
            IntSize(
                width = (srcWidth * scale).roundToInt().coerceAtLeast(1),
                height = maxEdgePx,
            )
        }
    }

    fun computeWatermarkRect(
        imageW: Int,
        imageH: Int,
        wmW: Int,
        wmH: Int,
        position: WatermarkPosition,
        scaleFraction: Float = 0.18f,
        marginFraction: Float = 0.04f,
    ): RectFCompat {
        require(imageW > 0 && imageH > 0) {
            "Image dimensions must be positive: ${imageW}x$imageH"
        }
        require(wmW > 0 && wmH > 0) {
            "Watermark dimensions must be positive: ${wmW}x$wmH"
        }

        val safeScale = scaleFraction.coerceIn(0.01f, 0.9f)
        val safeMargin = marginFraction.coerceIn(0f, 0.25f)
        val margin = minOf(imageW, imageH) * safeMargin

        val maxBoxW = (imageW - 2f * margin).coerceAtLeast(1f)
        val maxBoxH = (imageH - 2f * margin).coerceAtLeast(1f)

        var targetW = imageW * safeScale
        var targetH = targetW * (wmH.toFloat() / wmW.toFloat())
        val fitScale = minOf(1f, maxBoxW / targetW, maxBoxH / targetH)
        targetW *= fitScale
        targetH *= fitScale

        val (left, top) = when (position) {
            WatermarkPosition.TOP_LEFT -> margin to margin
            WatermarkPosition.TOP_RIGHT -> (imageW - margin - targetW) to margin
            WatermarkPosition.BOTTOM_LEFT -> margin to (imageH - margin - targetH)
            WatermarkPosition.BOTTOM_RIGHT -> (imageW - margin - targetW) to (imageH - margin - targetH)
            WatermarkPosition.BOTTOM_CENTER -> ((imageW - targetW) / 2f) to (imageH - margin - targetH)
        }

        return RectFCompat(
            left = left,
            top = top,
            right = left + targetW,
            bottom = top + targetH,
        )
    }
}
