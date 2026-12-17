package com.camflow.core.edit

import android.graphics.Bitmap
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Concrete pixel-space crop region guaranteed to lie inside source image bounds.
 */
data class PixelCropRect(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
) {
    val right: Int get() = left + width
    val bottom: Int get() = top + height

    fun isFullFrame(srcWidth: Int, srcHeight: Int): Boolean =
        left == 0 && top == 0 && width == srcWidth && height == srcHeight
}

/**
 * Pure-JVM aspect ratio crop geometry, anti-OOM decode target planner, and Android Bitmap cropper.
 */
object CropAndRatioEngine {

    const val DEFAULT_HARD_MAX_EDGE_PX: Int = 4096

    /**
     * Computes a centered normalized `[0f, 1f]` crop rectangle matching [ratio] for a
     * `[srcWidth] x [srcHeight]` image.
     */
    fun computeCenteredCropRect(
        srcWidth: Int,
        srcHeight: Int,
        ratio: CropAspectRatio,
    ): NormalizedCropRect {
        require(srcWidth > 0 && srcHeight > 0) {
            "Source dimensions must be positive: ${srcWidth}x$srcHeight"
        }
        val targetW = ratio.ratioW
        val targetH = ratio.ratioH
        if (ratio == CropAspectRatio.ORIGINAL || targetW == null || targetH == null) {
            return NormalizedCropRect.FULL_FRAME
        }

        val srcAspect = srcWidth.toDouble() / srcHeight.toDouble()
        val targetAspect = targetW.toDouble() / targetH.toDouble()

        return if (srcAspect > targetAspect) {
            val normWidth = (targetAspect / srcAspect).coerceIn(0.0, 1.0)
            val left = ((1.0 - normWidth) * 0.5).toFloat()
            val right = (left + normWidth).toFloat().coerceAtMost(1f)
            NormalizedCropRect(left = left, top = 0f, right = right, bottom = 1f)
        } else {
            val normHeight = (srcAspect / targetAspect).coerceIn(0.0, 1.0)
            val top = ((1.0 - normHeight) * 0.5).toFloat()
            val bottom = (top + normHeight).toFloat().coerceAtMost(1f)
            NormalizedCropRect(left = 0f, top = top, right = 1f, bottom = bottom)
        }
    }

    /**
     * Clamps, orders, and enforces minimum span on an arbitrary user-drawn crop rectangle.
     */
    fun validateAndNormalizeCustomRect(rect: NormalizedCropRect): NormalizedCropRect =
        rect.normalized()

    /**
     * Resolves a pixel-space [PixelCropRect] guaranteed to stay strictly within `0..srcWidth`
     * and `0..srcHeight` with `width >= 1` and `height >= 1`.
     */
    fun resolvePixelCropRect(
        srcWidth: Int,
        srcHeight: Int,
        ratio: CropAspectRatio,
        customRect: NormalizedCropRect? = null,
    ): PixelCropRect {
        require(srcWidth > 0 && srcHeight > 0) {
            "Source dimensions must be positive: ${srcWidth}x$srcHeight"
        }

        val normalized = if (customRect != null) {
            validateAndNormalizeCustomRect(customRect)
        } else {
            computeCenteredCropRect(srcWidth, srcHeight, ratio)
        }

        if (normalized.isFullFrame) {
            return PixelCropRect(left = 0, top = 0, width = srcWidth, height = srcHeight)
        }

        val left = (normalized.left * srcWidth).roundToInt().coerceIn(0, srcWidth - 1)
        val top = (normalized.top * srcHeight).roundToInt().coerceIn(0, srcHeight - 1)
        val right = (normalized.right * srcWidth).roundToInt().coerceIn(left + 1, srcWidth)
        val bottom = (normalized.bottom * srcHeight).roundToInt().coerceIn(top + 1, srcHeight)

        return PixelCropRect(
            left = left,
            top = top,
            width = right - left,
            height = bottom - top,
        )
    }

    /**
     * Computes a safe decode longest-edge target for `BitmapFactory.Options.inSampleSize` so
     * 33–45MP full-frame camera JPGs avoid OOM while retaining full detail inside the cropped area.
     */
    fun computeSafeDecodeTargetEdge(
        srcWidth: Int,
        srcHeight: Int,
        resizeMaxEdgePx: Int?,
        ratio: CropAspectRatio,
        customRect: NormalizedCropRect? = null,
        hardMaxEdgePx: Int = DEFAULT_HARD_MAX_EDGE_PX,
    ): Int? {
        require(srcWidth > 0 && srcHeight > 0) {
            "Source dimensions must be positive: ${srcWidth}x$srcHeight"
        }
        require(hardMaxEdgePx > 0) {
            "hardMaxEdgePx must be positive: $hardMaxEdgePx"
        }

        val srcLongest = maxOf(srcWidth, srcHeight)
        if (resizeMaxEdgePx == null) {
            return if (srcLongest > hardMaxEdgePx) hardMaxEdgePx else null
        }
        require(resizeMaxEdgePx > 0) {
            "resizeMaxEdgePx must be positive: $resizeMaxEdgePx"
        }

        val cropRect = resolvePixelCropRect(srcWidth, srcHeight, ratio, customRect)
        val cropLongest = maxOf(cropRect.width, cropRect.height)
        val cropFraction = cropLongest.toDouble() / srcLongest.toDouble()
        val neededSrcEdge = ceil(resizeMaxEdgePx.toDouble() / cropFraction).toInt()

        return neededSrcEdge
            .coerceAtMost(hardMaxEdgePx)
            .coerceAtMost(srcLongest)
            .coerceAtLeast(1)
    }

    /**
     * Pure-JVM ARGB pixel buffer cropper (never mutates [pixels]).
     */
    fun cropArgbPixels(
        pixels: IntArray,
        srcWidth: Int,
        srcHeight: Int,
        cropRect: PixelCropRect,
    ): IntArray {
        require(srcWidth > 0 && srcHeight > 0) {
            "Source dimensions must be positive: ${srcWidth}x$srcHeight"
        }
        require(pixels.size == srcWidth * srcHeight) {
            "Pixel buffer length ${pixels.size} does not match ${srcWidth}x$srcHeight"
        }
        require(
            cropRect.left >= 0 &&
                cropRect.top >= 0 &&
                cropRect.width > 0 &&
                cropRect.height > 0 &&
                cropRect.right <= srcWidth &&
                cropRect.bottom <= srcHeight,
        ) {
            "Crop rect $cropRect is out of bounds for ${srcWidth}x$srcHeight"
        }

        if (cropRect.isFullFrame(srcWidth, srcHeight)) {
            return pixels.copyOf()
        }

        val output = IntArray(cropRect.width * cropRect.height)
        for (row in 0 until cropRect.height) {
            val srcOffset = (cropRect.top + row) * srcWidth + cropRect.left
            val dstOffset = row * cropRect.width
            System.arraycopy(pixels, srcOffset, output, dstOffset, cropRect.width)
        }
        return output
    }

    /**
     * Android Bitmap crop helper: zero-copy when full frame, safe bounds-checked crop otherwise.
     */
    fun cropBitmap(
        source: Bitmap,
        cropRect: PixelCropRect,
    ): Bitmap {
        require(
            cropRect.left >= 0 &&
                cropRect.top >= 0 &&
                cropRect.width > 0 &&
                cropRect.height > 0 &&
                cropRect.right <= source.width &&
                cropRect.bottom <= source.height,
        ) {
            "Crop rect $cropRect is out of bounds for ${source.width}x${source.height}"
        }
        if (cropRect.isFullFrame(source.width, source.height)) {
            return source
        }
        return Bitmap.createBitmap(
            source,
            cropRect.left,
            cropRect.top,
            cropRect.width,
            cropRect.height,
        )
    }
}
