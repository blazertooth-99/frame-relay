package com.camflow.core.hardware

import java.util.Locale

/**
 * Strict JPG/JPEG-only gate evaluated BEFORE PTP GetObject runs.
 * Rejects all RAW/video/HEIF files regardless of camera-reported PTP format code.
 */
object PtpFormatFilter {
    private val REJECTED_EXTENSIONS: Set<String> = setOf(
        "arw",
        "cr2",
        "cr3",
        "nef",
        "nrw",
        "raf",
        "dng",
        "orf",
        "rw2",
        "srw",
        "pef",
        "mp4",
        "mov",
        "avi",
        "hif",
        "heif",
    )

    private val ACCEPTED_EXTENSIONS: Set<String> = setOf("jpg", "jpeg")

    fun isSupportedJpg(fileName: String, objectFormatCode: Int): Boolean {
        val trimmed = fileName.trim()
        val dotIndex = trimmed.lastIndexOf('.')
        val ext = if (dotIndex >= 0 && dotIndex < trimmed.lastIndex) {
            trimmed.substring(dotIndex + 1).lowercase(Locale.ROOT)
        } else {
            ""
        }

        if (ext in REJECTED_EXTENSIONS) return false
        if (ext in ACCEPTED_EXTENSIONS) return true
        if (ext.isEmpty()) {
            return objectFormatCode == PtpConstants.FORMAT_EXIF_JPEG ||
                objectFormatCode == PtpConstants.FORMAT_JFIF
        }
        return false
    }
}
