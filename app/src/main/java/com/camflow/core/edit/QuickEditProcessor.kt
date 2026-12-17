package com.camflow.core.edit

import android.graphics.Bitmap
import com.camflow.core.data.prefs.ResizeProfile
import com.camflow.core.imaging.ExportResult
import com.camflow.core.imaging.FastExportPipeline
import com.camflow.core.imaging.WatermarkConfig
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Pure-JVM output buffer produced by [QuickEditProcessor.processPixelBuffer].
 */
data class EditedPixelBuffer(
    val width: Int,
    val height: Int,
    val pixels: IntArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EditedPixelBuffer) return false
        return width == other.width && height == other.height && pixels.contentEquals(other.pixels)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + pixels.contentHashCode()
        return result
    }
}

/**
 * Isolated non-destructive Quick Edit processor executing strictly on a bounded background
 * compute dispatcher (`Dispatchers.Default.limitedParallelism(2)`) so heavy LUT/tone math
 * never blocks USB-C PTP capture (`Dispatchers.IO`) or Compose UI (`Dispatchers.Main`).
 */
class QuickEditProcessor(
    private val lutLoader: suspend (Long) -> CubeLut3D? = { null },
    private val editDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(2),
    private val renderer: BitmapEditRenderer = GpuLutRenderer(),
) {

    /**
     * Pure-JVM end-to-end Quick Edit pipeline (`Crop -> XMP Tone + 3D LUT`).
     * Never mutates the caller's [pixels] array.
     */
    suspend fun processPixelBuffer(
        pixels: IntArray,
        width: Int,
        height: Int,
        recipe: EditRecipe?,
    ): EditedPixelBuffer {
        require(width > 0 && height > 0) {
            "Image dimensions must be positive: ${width}x$height"
        }
        require(pixels.size == width * height) {
            "Pixel buffer size ${pixels.size} does not match ${width}x$height"
        }

        val normalized = recipe?.normalized()
        if (normalized == null || normalized.isIdentity) {
            return EditedPixelBuffer(width = width, height = height, pixels = pixels)
        }

        val lut = if (normalized.hasActiveLut) {
            normalized.lutPresetId?.let { lutLoader(it) }
        } else {
            null
        }
        if (lut == null && normalized.tone.isIdentity && !normalized.hasCrop) {
            return EditedPixelBuffer(width = width, height = height, pixels = pixels)
        }

        return withContext(editDispatcher) {
            val cropRect = CropAndRatioEngine.resolvePixelCropRect(
                srcWidth = width,
                srcHeight = height,
                ratio = normalized.cropRatio,
                customRect = normalized.cropRect,
            )
            val working = CropAndRatioEngine.cropArgbPixels(
                pixels = pixels,
                srcWidth = width,
                srcHeight = height,
                cropRect = cropRect,
            )
            CubeLutEvaluator.applyToneAndLutToArgbPixels(
                pixels = working,
                tone = normalized.tone,
                lut = lut,
                lutIntensity = normalized.lutIntensity,
            )
            EditedPixelBuffer(
                width = cropRect.width,
                height = cropRect.height,
                pixels = working,
            )
        }
    }

    /**
     * Applies [recipe] (`Crop -> XMP Tone + 3D LUT`) to [source] on [editDispatcher].
     *
     * Ownership contract (matching [FastExportPipeline]):
     * - Returns [source] unchanged on identity recipes (zero-overhead passthrough).
     * - Never mutates or recycles [source]; any intermediate cropped bitmap is recycled before returning.
     */
    suspend fun applyEditToBitmap(
        source: Bitmap,
        recipe: EditRecipe?,
    ): Bitmap {
        val normalized = recipe?.normalized()
        if (normalized == null || normalized.isIdentity) {
            return source
        }
        val lut = if (normalized.hasActiveLut) {
            normalized.lutPresetId?.let { lutLoader(it) }
        } else {
            null
        }
        if (lut == null && normalized.tone.isIdentity && !normalized.hasCrop) {
            return source
        }
        return applyEditToBitmapWithResolvedLut(source = source, recipe = normalized, lut = lut)
    }

    /**
     * Connects Quick Edit recipes into [FastExportPipeline] while keeping [originalFile] strictly
     * read-only:
     * - Identity / null / blank recipe -> true zero-overhead passthrough (`optionalTransform = null`).
     * - Active recipe -> anti-OOM decode target -> `Crop -> XMP Tone + 3D LUT -> Resize -> Watermark -> Atomic Output`.
     */
    suspend fun exportWithRecipe(
        pipeline: FastExportPipeline,
        originalFile: File,
        exportDir: File,
        resizeProfile: ResizeProfile,
        watermarkConfig: WatermarkConfig = WatermarkConfig(),
        recipeJson: String? = null,
    ): ExportResult {
        val recipe = EditRecipeCodec.decode(recipeJson).getOrThrow()
        if (recipe.isIdentity) {
            return pipeline.exportForUpload(
                originalFile = originalFile,
                exportDir = exportDir,
                resizeProfile = resizeProfile,
                watermarkConfig = watermarkConfig,
                optionalTransform = null,
            )
        }

        val lut = if (recipe.hasActiveLut) {
            recipe.lutPresetId?.let { lutLoader(it) }
        } else {
            null
        }
        if (lut == null && recipe.tone.isIdentity && !recipe.hasCrop) {
            return pipeline.exportForUpload(
                originalFile = originalFile,
                exportDir = exportDir,
                resizeProfile = resizeProfile,
                watermarkConfig = watermarkConfig,
                optionalTransform = null,
            )
        }

        val orientedBounds = pipeline.readOrientedDimensions(originalFile)
        val decodeMaxEdgePx = orientedBounds?.let { size ->
            CropAndRatioEngine.computeSafeDecodeTargetEdge(
                srcWidth = size.width,
                srcHeight = size.height,
                resizeMaxEdgePx = resizeProfile.maxEdgePx,
                ratio = recipe.cropRatio,
                customRect = recipe.cropRect,
            )
        }

        return pipeline.exportForUpload(
            originalFile = originalFile,
            exportDir = exportDir,
            resizeProfile = resizeProfile,
            watermarkConfig = watermarkConfig,
            decodeMaxEdgePx = decodeMaxEdgePx,
            suspendTransform = { bitmap ->
                applyEditToBitmapWithResolvedLut(
                    source = bitmap,
                    recipe = recipe,
                    lut = lut,
                )
            },
        )
    }

    private suspend fun applyEditToBitmapWithResolvedLut(
        source: Bitmap,
        recipe: EditRecipe,
        lut: CubeLut3D?,
    ): Bitmap = withContext(editDispatcher) {
        val cropRect = CropAndRatioEngine.resolvePixelCropRect(
            srcWidth = source.width,
            srcHeight = source.height,
            ratio = recipe.cropRatio,
            customRect = recipe.cropRect,
        )
        val cropped = CropAndRatioEngine.cropBitmap(source, cropRect)

        val needsColorPass = !recipe.tone.isIdentity || (lut != null && recipe.hasActiveLut)
        if (!needsColorPass) {
            return@withContext cropped
        }

        try {
            val rendered = renderer.render(
                source = cropped,
                tone = recipe.tone,
                lut = lut,
                lutIntensity = recipe.lutIntensity,
            )
            if (cropped !== source && rendered !== cropped && !cropped.isRecycled) {
                cropped.recycle()
            }
            rendered
        } catch (t: Throwable) {
            if (cropped !== source && !cropped.isRecycled) {
                cropped.recycle()
            }
            throw t
        }
    }
}
