package com.camflow.core.imaging

import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

data class QrMatrix(
    val size: Int,
    val modules: BooleanArray,
) {
    fun get(x: Int, y: Int): Boolean {
        require(x in 0 until size && y in 0 until size) {
            "Coordinates ($x, $y) out of bounds for matrix size $size"
        }
        return modules[y * size + x]
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is QrMatrix) return false
        return size == other.size && modules.contentEquals(other.modules)
    }

    override fun hashCode(): Int = 31 * size + modules.contentHashCode()
}

/**
 * Offline ZXing QR generator enforcing SKILL.md Section 4 invariant:
 * pure white (#FFFFFF) quiet-zone background and dark ink (#09090B) foreground across all themes.
 */
object QrGenerator {
    const val QR_BACKGROUND_ARGB: Int = 0xFFFFFFFF.toInt()
    const val QR_FOREGROUND_ARGB: Int = 0xFF09090B.toInt()

    fun encodeMatrix(
        content: String,
        sizePx: Int = 512,
        quietZoneModules: Int = 2,
    ): QrMatrix {
        require(content.isNotBlank()) { "QR content must not be blank" }
        require(sizePx > 0) { "QR sizePx must be positive: $sizePx" }
        require(quietZoneModules >= 0) { "quietZoneModules must be non-negative: $quietZoneModules" }

        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to quietZoneModules,
            EncodeHintType.CHARACTER_SET to "UTF-8",
        )
        val bitMatrix = QRCodeWriter().encode(
            content,
            BarcodeFormat.QR_CODE,
            sizePx,
            sizePx,
            hints,
        )
        val side = bitMatrix.width
        val modules = BooleanArray(side * side)
        for (y in 0 until side) {
            val rowOffset = y * side
            for (x in 0 until side) {
                modules[rowOffset + x] = bitMatrix.get(x, y)
            }
        }
        return QrMatrix(size = side, modules = modules)
    }

    fun generateBitmap(
        content: String,
        sizePx: Int = 512,
    ): Bitmap {
        val matrix = encodeMatrix(content = content, sizePx = sizePx)
        val pixels = IntArray(matrix.modules.size) { idx ->
            if (matrix.modules[idx]) QR_FOREGROUND_ARGB else QR_BACKGROUND_ARGB
        }
        return Bitmap.createBitmap(matrix.size, matrix.size, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, matrix.size, 0, 0, matrix.size, matrix.size)
        }
    }
}
