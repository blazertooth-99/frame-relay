package com.camflow.core.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.camflow.core.data.prefs.WatermarkPosition
import kotlin.math.roundToInt

data class WatermarkConfig(
    val enabled: Boolean = false,
    val logoPath: String? = null,
    val position: WatermarkPosition = WatermarkPosition.BOTTOM_RIGHT,
    val opacity: Float = 0.75f,
    val scaleFraction: Float = 0.18f,
    val marginFraction: Float = 0.04f,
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
        val output = source.copy(Bitmap.Config.ARGB_8888, true)
            ?: Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888).also {
                Canvas(it).drawBitmap(source, 0f, 0f, null)
            }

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
}
