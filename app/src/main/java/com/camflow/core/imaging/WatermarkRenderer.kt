package com.camflow.core.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import com.camflow.core.data.prefs.WatermarkPosition
import kotlin.math.ceil
import kotlin.math.roundToInt

data class WatermarkConfig(
    val enabled: Boolean = false,
    val logoPath: String? = null,
    val position: WatermarkPosition = WatermarkPosition.BOTTOM_RIGHT,
    val opacity: Float = 0.75f,
    val scaleFraction: Float = 0.18f,
    val marginFraction: Float = 0.04f,
    val text: String = "",
)

/**
 * Non-destructive watermark renderer: always copies source into a fresh ARGB_8888 mutable Bitmap.
 */
object WatermarkRenderer {
    fun applyWatermark(
        source: Bitmap,
        watermark: Bitmap,
        config: WatermarkConfig,
    ): Bitmap {
        val output = copyMutableArgb(source)

        if (!config.enabled || watermark.width <= 0 || watermark.height <= 0) {
            return output
        }

        val rect = ImageMath.computeWatermarkRect(
            imageW = output.width,
            imageH = output.height,
            wmW = watermark.width,
            wmH = watermark.height,
            position = config.position,
            scaleFraction = config.scaleFraction,
            marginFraction = config.marginFraction,
        )

        val destRect = RectF(rect.left, rect.top, rect.right, rect.bottom)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            alpha = (config.opacity.coerceIn(0f, 1f) * 255f).roundToInt()
        }

        Canvas(output).drawBitmap(watermark, null, destRect, paint)
        return output
    }

    fun applyTextWatermark(
        source: Bitmap,
        text: String,
        config: WatermarkConfig,
    ): Bitmap {
        val output = copyMutableArgb(source)
        val label = text.trim()
        if (!config.enabled || label.isEmpty() || output.width <= 0 || output.height <= 0) {
            return output
        }

        val clampedOpacity = config.opacity.coerceIn(0f, 1f)
        val minSide = minOf(output.width, output.height).toFloat()
        val textSizePx = (minSide * 0.036f).coerceIn(18f, 96f)
        val padH = textSizePx * 0.45f
        val padV = textSizePx * 0.28f

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            alpha = (clampedOpacity * 255f).roundToInt()
            textSize = textSizePx
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }

        val textBounds = Rect()
        textPaint.getTextBounds(label, 0, label.length, textBounds)
        val measuredW = maxOf(textPaint.measureText(label), textBounds.width().toFloat())
        val boxW = ceil(measuredW + padH * 2f).toInt().coerceAtLeast(1)
        val boxH = ceil(textBounds.height() + padV * 2f).toInt().coerceAtLeast(1)

        val targetScale = (boxW.toFloat() / output.width.toFloat()).coerceIn(0.05f, 0.85f)
        val rect = ImageMath.computeWatermarkRect(
            imageW = output.width,
            imageH = output.height,
            wmW = boxW,
            wmH = boxH,
            position = config.position,
            scaleFraction = targetScale,
            marginFraction = config.marginFraction,
        )

        val bgRect = RectF(rect.left, rect.top, rect.right, rect.bottom)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(9, 9, 11)
            alpha = (clampedOpacity * 140f).roundToInt()
        }

        val scale = (bgRect.width() / boxW.toFloat()).coerceAtMost(bgRect.height() / boxH.toFloat())
        textPaint.textSize = textSizePx * scale
        textPaint.getTextBounds(label, 0, label.length, textBounds)

        val canvas = Canvas(output)
        val cornerRadius = 4f * scale
        canvas.drawRoundRect(bgRect, cornerRadius, cornerRadius, bgPaint)

        val textX = bgRect.centerX() - textBounds.exactCenterX()
        val textY = bgRect.centerY() - textBounds.exactCenterY()
        canvas.drawText(label, textX, textY, textPaint)
        return output
    }

    private fun copyMutableArgb(source: Bitmap): Bitmap =
        source.copy(Bitmap.Config.ARGB_8888, true)
            ?: Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888).also {
                Canvas(it).drawBitmap(source, 0f, 0f, null)
            }
}
