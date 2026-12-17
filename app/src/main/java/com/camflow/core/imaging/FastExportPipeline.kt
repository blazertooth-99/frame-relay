package com.camflow.core.imaging

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import com.camflow.core.data.prefs.ResizeProfile
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ExportResult(
    val exportFile: File,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
    val md5Hex: String,
)

/**
 * Non-destructive export & thumbnail generator running off the Main Thread.
 * Never mutates [originalFile]; writes outputs atomically via *.tmp -> rename.
 * Provides [optionalTransform] hook for Task 5 Quick Edit (.xmp / .cube LUT / Crop).
 */
class FastExportPipeline(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun exportForUpload(
        originalFile: File,
        exportDir: File,
        resizeProfile: ResizeProfile,
        watermarkConfig: WatermarkConfig = WatermarkConfig(),
        optionalTransform: ((Bitmap) -> Bitmap)? = null,
        decodeMaxEdgePx: Int? = null,
        suspendTransform: (suspend (Bitmap) -> Bitmap)? = null,
    ): ExportResult = withContext(ioDispatcher) {
        require(originalFile.exists() && originalFile.isFile) {
            "Original file does not exist: ${originalFile.absolutePath}"
        }
        if (!exportDir.exists()) exportDir.mkdirs()

        // When no transform is attached, downsample during decode; callers with transforms
        // may also supply decodeMaxEdgePx to avoid 33-45MP OOM while preserving crop sharpness.
        val hasTransform = optionalTransform != null || suspendTransform != null
        val decodeTargetEdge = decodeMaxEdgePx ?: if (!hasTransform) resizeProfile.maxEdgePx else null
        var current = decodeOrientedBitmap(originalFile, targetMaxEdgePx = decodeTargetEdge)
            ?: throw IllegalStateException("Failed to decode image: ${originalFile.absolutePath}")

        val targetFile = File(
            exportDir,
            "${originalFile.nameWithoutExtension}_${resizeProfile.name.lowercase(Locale.ROOT)}.jpg",
        )

        var finalWidth: Int
        var finalHeight: Int
        try {
            if (optionalTransform != null) {
                val transformed = optionalTransform(current)
                if (transformed !== current) {
                    if (!current.isRecycled) {
                        current.recycle()
                    }
                    current = transformed
                }
            }

            if (suspendTransform != null) {
                val transformed = suspendTransform(current)
                if (transformed !== current) {
                    if (!current.isRecycled) {
                        current.recycle()
                    }
                    current = transformed
                }
            }

            val targetSize = ImageMath.computeTargetDimensions(
                srcWidth = current.width,
                srcHeight = current.height,
                maxEdgePx = resizeProfile.maxEdgePx,
            )
            if (targetSize.width != current.width || targetSize.height != current.height) {
                val scaled = Bitmap.createScaledBitmap(
                    current,
                    targetSize.width,
                    targetSize.height,
                    true,
                )
                if (scaled !== current) {
                    current.recycle()
                    current = scaled
                }
            }

            if (watermarkConfig.enabled) {
                var logoApplied = false
                if (!watermarkConfig.logoPath.isNullOrBlank()) {
                    val logoFile = File(watermarkConfig.logoPath)
                    if (logoFile.exists() && logoFile.isFile) {
                        val logoBitmap = BitmapFactory.decodeFile(logoFile.absolutePath)
                        if (logoBitmap != null) {
                            try {
                                val watermarked = WatermarkRenderer.applyWatermark(
                                    source = current,
                                    watermark = logoBitmap,
                                    config = watermarkConfig,
                                )
                                if (watermarked !== current) {
                                    current.recycle()
                                    current = watermarked
                                }
                                logoApplied = true
                            } finally {
                                logoBitmap.recycle()
                            }
                        }
                    }
                }
                if (!logoApplied && watermarkConfig.text.isNotBlank()) {
                    val watermarked = WatermarkRenderer.applyTextWatermark(
                        source = current,
                        text = watermarkConfig.text,
                        config = watermarkConfig,
                    )
                    if (watermarked !== current) {
                        current.recycle()
                        current = watermarked
                    }
                }
            }

            finalWidth = current.width
            finalHeight = current.height
            compressAtomically(current, targetFile, resizeProfile.jpegQuality)
        } finally {
            if (!current.isRecycled) {
                current.recycle()
            }
        }

        val md5Hex = computeMd5Hex(targetFile)
        ExportResult(
            exportFile = targetFile,
            width = finalWidth,
            height = finalHeight,
            sizeBytes = targetFile.length(),
            md5Hex = md5Hex,
        )
    }

    suspend fun generateThumbnail(
        originalFile: File,
        thumbsDir: File,
        maxEdgePx: Int = 360,
        quality: Int = 75,
    ): File = withContext(ioDispatcher) {
        require(originalFile.exists() && originalFile.isFile) {
            "Original file does not exist: ${originalFile.absolutePath}"
        }
        require(maxEdgePx > 0) { "maxEdgePx must be positive: $maxEdgePx" }
        if (!thumbsDir.exists()) thumbsDir.mkdirs()

        var current = decodeOrientedBitmap(originalFile, targetMaxEdgePx = maxEdgePx)
            ?: throw IllegalStateException("Failed to decode image for thumbnail: ${originalFile.absolutePath}")

        val thumbFile = File(thumbsDir, "${originalFile.nameWithoutExtension}_thumb.jpg")
        try {
            val targetSize = ImageMath.computeTargetDimensions(
                srcWidth = current.width,
                srcHeight = current.height,
                maxEdgePx = maxEdgePx,
            )
            if (targetSize.width != current.width || targetSize.height != current.height) {
                val scaled = Bitmap.createScaledBitmap(
                    current,
                    targetSize.width,
                    targetSize.height,
                    true,
                )
                if (scaled !== current) {
                    current.recycle()
                    current = scaled
                }
            }
            compressAtomically(current, thumbFile, quality.coerceIn(1, 100))
        } finally {
            if (!current.isRecycled) {
                current.recycle()
            }
        }
        thumbFile
    }

    suspend fun readOrientedDimensions(file: File): IntSize? = withContext(ioDispatcher) {
        if (!file.exists() || !file.isFile) return@withContext null
        val boundsOptions = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(file.absolutePath, boundsOptions)
        val rawW = boundsOptions.outWidth
        val rawH = boundsOptions.outHeight
        if (rawW <= 0 || rawH <= 0) return@withContext null

        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_ROTATE_270,
            ExifInterface.ORIENTATION_TRANSPOSE,
            ExifInterface.ORIENTATION_TRANSVERSE,
            -> IntSize(width = rawH, height = rawW)
            else -> IntSize(width = rawW, height = rawH)
        }
    }

    private fun decodeOrientedBitmap(file: File, targetMaxEdgePx: Int?): Bitmap? {
        val boundsOptions = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(file.absolutePath, boundsOptions)
        val rawW = boundsOptions.outWidth
        val rawH = boundsOptions.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        val sampleSize = computeInSampleSize(rawW, rawH, targetMaxEdgePx)
        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOptions) ?: return null

        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val matrix = orientationMatrix(orientation) ?: return decoded
        return try {
            val oriented = Bitmap.createBitmap(
                decoded,
                0,
                0,
                decoded.width,
                decoded.height,
                matrix,
                true,
            )
            if (oriented !== decoded) {
                decoded.recycle()
            }
            oriented
        } catch (t: Throwable) {
            decoded.recycle()
            throw t
        }
    }

    private fun computeInSampleSize(rawW: Int, rawH: Int, targetMaxEdgePx: Int?): Int {
        if (targetMaxEdgePx == null || targetMaxEdgePx <= 0) return 1
        val longest = maxOf(rawW, rawH)
        var sample = 1
        while (longest / (sample * 2) >= targetMaxEdgePx) {
            sample *= 2
        }
        return sample
    }

    private fun orientationMatrix(orientation: Int): Matrix? {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return null
        }
        return matrix
    }

    private fun compressAtomically(bitmap: Bitmap, targetFile: File, quality: Int) {
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        try {
            FileOutputStream(tempFile).use { fos ->
                val ok = bitmap.compress(Bitmap.CompressFormat.JPEG, quality, fos)
                if (!ok) {
                    throw IllegalStateException("JPEG compression failed for ${targetFile.name}")
                }
                fos.fd.sync()
            }
            if (!tempFile.renameTo(targetFile)) {
                if (targetFile.exists() && targetFile.delete() && tempFile.renameTo(targetFile)) {
                    return
                }
                throw IllegalStateException("Atomic rename failed for ${targetFile.absolutePath}")
            }
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        }
    }

    companion object {
        fun computeMd5Hex(file: File): String {
            val digest = MessageDigest.getInstance("MD5")
            val buffer = ByteArray(8_192)
            FileInputStream(file).use { fis ->
                while (true) {
                    val read = fis.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString(separator = "") { byte ->
                String.format(Locale.ROOT, "%02x", byte.toInt() and 0xFF)
            }
        }
    }
}
