package com.camflow.core.hardware

import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt

data class ExtractedExif(
    val captureDateKey: String,
    val dateTimeOriginal: String?,
    val shutterSpeed: String?,
    val aperture: String?,
    val iso: String?,
    val focalLength: String?,
    val cameraModel: String?,
    val orientation: Int = 1,
) {
    fun toJson(): String = buildString {
        append('{')
        appendJsonField("captureDateKey", captureDateKey, first = true)
        appendJsonField("dateTimeOriginal", dateTimeOriginal)
        appendJsonField("shutterSpeed", shutterSpeed)
        appendJsonField("aperture", aperture)
        appendJsonField("iso", iso)
        appendJsonField("focalLength", focalLength)
        appendJsonField("cameraModel", cameraModel)
        append(",\"orientation\":")
        append(orientation)
        append('}')
    }

    private fun StringBuilder.appendJsonField(key: String, value: String?, first: Boolean = false) {
        if (!first) append(',')
        append('"')
        append(escapeJson(key))
        append("\":")
        if (value == null) {
            append("null")
        } else {
            append('"')
            append(escapeJson(value))
            append('"')
        }
    }

    private fun escapeJson(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) {
                    append(String.format(Locale.ROOT, "\\u%04x", ch.code))
                } else {
                    append(ch)
                }
            }
        }
    }
}

object ExifDateExtractor {
    private val EXIF_DATE_REGEX = Regex("""^\s*(\d{4})[:\-](\d{2})[:\-](\d{2})(?:[\sT].*)?$""")

    fun parseExifDateToKey(
        rawDateTimeOriginal: String?,
        fallbackEpochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        val trimmed = rawDateTimeOriginal?.trim()
        if (!trimmed.isNullOrEmpty()) {
            val match = EXIF_DATE_REGEX.matchEntire(trimmed)
            if (match != null) {
                val year = match.groupValues[1].toIntOrNull()
                val month = match.groupValues[2].toIntOrNull()
                val day = match.groupValues[3].toIntOrNull()
                if (year != null && month != null && day != null && year in 1970..2999) {
                    val parsed = runCatching { LocalDate.of(year, month, day) }.getOrNull()
                    if (parsed != null) {
                        return parsed.toString()
                    }
                }
            }
        }
        return Instant.ofEpochMilli(fallbackEpochMillis)
            .atZone(zoneId)
            .toLocalDate()
            .toString()
    }

    fun extractFromFile(
        file: File,
        fallbackEpochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): ExtractedExif {
        val exif = runCatching { ExifInterface(file.absolutePath) }.getOrNull()
        val rawDate = exif?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val captureDateKey = parseExifDateToKey(rawDate, fallbackEpochMillis, zoneId)
        val shutterSpeed = formatExposureTime(exif?.getAttribute(ExifInterface.TAG_EXPOSURE_TIME))
        val aperture = formatAperture(exif?.getAttribute(ExifInterface.TAG_F_NUMBER))
        val iso = exif?.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val focalLength = formatFocalLength(exif?.getAttribute(ExifInterface.TAG_FOCAL_LENGTH))
        val cameraModel = exif?.getAttribute(ExifInterface.TAG_MODEL)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val orientation = exif?.getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL,
        ) ?: ExifInterface.ORIENTATION_NORMAL

        return ExtractedExif(
            captureDateKey = captureDateKey,
            dateTimeOriginal = rawDate,
            shutterSpeed = shutterSpeed,
            aperture = aperture,
            iso = iso,
            focalLength = focalLength,
            cameraModel = cameraModel,
            orientation = orientation,
        )
    }

    private fun formatExposureTime(raw: String?): String? {
        val value = raw?.trim()?.toDoubleOrNull() ?: return raw?.trim()?.takeIf { it.isNotEmpty() }
        if (value <= 0.0) return null
        return if (value < 1.0) {
            val denom = (1.0 / value).roundToInt().coerceAtLeast(1)
            "1/${denom}s"
        } else {
            val rounded = (value * 10.0).roundToInt() / 10.0
            if (rounded % 1.0 == 0.0) "${rounded.toInt()}s" else "${rounded}s"
        }
    }

    private fun formatAperture(raw: String?): String? {
        val cleaned = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val numeric = cleaned.toDoubleOrNull() ?: return cleaned
        if (numeric <= 0.0) return null
        val formatted = if (numeric % 1.0 == 0.0) {
            numeric.toInt().toString()
        } else {
            String.format(Locale.ROOT, "%.1f", numeric)
        }
        return "f/$formatted"
    }

    private fun formatFocalLength(raw: String?): String? {
        val cleaned = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val numeric = if ('/' in cleaned) {
            val parts = cleaned.split('/')
            val num = parts.getOrNull(0)?.toDoubleOrNull()
            val den = parts.getOrNull(1)?.toDoubleOrNull()
            if (num != null && den != null && den > 0.0) num / den else null
        } else {
            cleaned.toDoubleOrNull()
        } ?: return cleaned
        if (numeric <= 0.0) return null
        return "${numeric.roundToInt()}mm"
    }
}
