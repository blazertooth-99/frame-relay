package com.camflow.core.edit

import kotlin.math.abs

/**
 * Supported non-destructive Quick Edit crop aspect ratios.
 */
enum class CropAspectRatio(
    val ratioW: Int?,
    val ratioH: Int?,
) {
    ORIGINAL(null, null),
    RATIO_4_5(4, 5),
    RATIO_9_16(9, 16),
    RATIO_1_1(1, 1),
    RATIO_16_9(16, 9),
}

/**
 * Resolution-independent crop rectangle in normalized [0f, 1f] image coordinates.
 */
data class NormalizedCropRect(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
) {
    val width: Float
        get() = (right - left).coerceAtLeast(0f)

    val height: Float
        get() = (bottom - top).coerceAtLeast(0f)

    val isFullFrame: Boolean
        get() = abs(left) <= EPSILON &&
            abs(top) <= EPSILON &&
            abs(right - 1f) <= EPSILON &&
            abs(bottom - 1f) <= EPSILON

    fun normalized(): NormalizedCropRect {
        val rawLeft = if (left.isFinite()) left.coerceIn(0f, 1f) else 0f
        val rawTop = if (top.isFinite()) top.coerceIn(0f, 1f) else 0f
        val rawRight = if (right.isFinite()) right.coerceIn(0f, 1f) else 1f
        val rawBottom = if (bottom.isFinite()) bottom.coerceIn(0f, 1f) else 1f

        var l = minOf(rawLeft, rawRight)
        var r = maxOf(rawLeft, rawRight)
        var t = minOf(rawTop, rawBottom)
        var b = maxOf(rawTop, rawBottom)

        if (r - l < MIN_SPAN) {
            val centerX = (l + r) * 0.5f
            l = (centerX - MIN_SPAN * 0.5f).coerceIn(0f, 1f - MIN_SPAN)
            r = (l + MIN_SPAN).coerceAtMost(1f)
        }
        if (b - t < MIN_SPAN) {
            val centerY = (t + b) * 0.5f
            t = (centerY - MIN_SPAN * 0.5f).coerceIn(0f, 1f - MIN_SPAN)
            b = (t + MIN_SPAN).coerceAtMost(1f)
        }

        return NormalizedCropRect(left = l, top = t, right = r, bottom = b)
    }

    companion object {
        const val EPSILON: Float = 1e-4f
        const val MIN_SPAN: Float = 0.01f
        val FULL_FRAME: NormalizedCropRect = NormalizedCropRect(0f, 0f, 1f, 1f)
    }
}

/**
 * Lightroom / Camera Raw Basic Panel tone parameters parsed from `.xmp` presets
 * or adjusted manually in Quick Edit.
 *
 * Value ranges:
 * - [exposure]: `-5.0f..+5.0f` EV stops
 * - all other tone/color sliders: `-100f..+100f`
 */
data class XmpToneParams(
    val exposure: Float = 0f,
    val contrast: Float = 0f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val whites: Float = 0f,
    val blacks: Float = 0f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val vibrance: Float = 0f,
    val saturation: Float = 0f,
) {
    val isIdentity: Boolean
        get() = abs(exposure) <= EPSILON &&
            abs(contrast) <= EPSILON &&
            abs(highlights) <= EPSILON &&
            abs(shadows) <= EPSILON &&
            abs(whites) <= EPSILON &&
            abs(blacks) <= EPSILON &&
            abs(temperature) <= EPSILON &&
            abs(tint) <= EPSILON &&
            abs(vibrance) <= EPSILON &&
            abs(saturation) <= EPSILON

    fun clamped(): XmpToneParams = XmpToneParams(
        exposure = sanitize(exposure).coerceIn(MIN_EXPOSURE, MAX_EXPOSURE),
        contrast = sanitize(contrast).coerceIn(MIN_SLIDER, MAX_SLIDER),
        highlights = sanitize(highlights).coerceIn(MIN_SLIDER, MAX_SLIDER),
        shadows = sanitize(shadows).coerceIn(MIN_SLIDER, MAX_SLIDER),
        whites = sanitize(whites).coerceIn(MIN_SLIDER, MAX_SLIDER),
        blacks = sanitize(blacks).coerceIn(MIN_SLIDER, MAX_SLIDER),
        temperature = sanitize(temperature).coerceIn(MIN_SLIDER, MAX_SLIDER),
        tint = sanitize(tint).coerceIn(MIN_SLIDER, MAX_SLIDER),
        vibrance = sanitize(vibrance).coerceIn(MIN_SLIDER, MAX_SLIDER),
        saturation = sanitize(saturation).coerceIn(MIN_SLIDER, MAX_SLIDER),
    )

    companion object {
        const val EPSILON: Float = 1e-4f
        const val MIN_EXPOSURE: Float = -5.0f
        const val MAX_EXPOSURE: Float = 5.0f
        const val MIN_SLIDER: Float = -100.0f
        const val MAX_SLIDER: Float = 100.0f

        private fun sanitize(value: Float): Float = if (value.isFinite()) value else 0f
    }
}

/**
 * Complete non-destructive edit recipe persisted as JSON in `PhotoItemEntity.editRecipeJson`.
 */
data class EditRecipe(
    val xmpPresetId: Long? = null,
    val tone: XmpToneParams = XmpToneParams(),
    val lutPresetId: Long? = null,
    val lutIntensity: Float = 1.0f,
    val cropRatio: CropAspectRatio = CropAspectRatio.ORIGINAL,
    val cropRect: NormalizedCropRect? = null,
) {
    val hasActiveLut: Boolean
        get() = lutPresetId != null && lutIntensity.isFinite() && lutIntensity > EPSILON

    val hasCrop: Boolean
        get() = cropRatio != CropAspectRatio.ORIGINAL || (cropRect != null && !cropRect.isFullFrame)

    val isIdentity: Boolean
        get() = tone.isIdentity && !hasActiveLut && !hasCrop

    fun normalized(): EditRecipe {
        val safeTone = tone.clamped()
        val safeIntensity = if (lutIntensity.isFinite()) lutIntensity.coerceIn(0f, 1f) else 1.0f
        val safeRect = cropRect?.normalized()?.let { rect ->
            if (cropRatio == CropAspectRatio.ORIGINAL && rect.isFullFrame) null else rect
        }
        return copy(
            tone = safeTone,
            lutIntensity = safeIntensity,
            cropRect = safeRect,
        )
    }

    companion object {
        const val EPSILON: Float = 1e-4f
    }
}
