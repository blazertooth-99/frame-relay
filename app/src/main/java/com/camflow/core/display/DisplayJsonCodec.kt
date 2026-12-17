package com.camflow.core.display

import com.camflow.core.imaging.QrGenerator
import java.util.Locale

/**
 * Pure-JVM JSON and SVG encoder for the External Display Engine.
 * Zero dependency on `org.json` so unit tests run identically on pure JVM and Android.
 */
object DisplayJsonCodec {

    fun encodeState(state: DisplayFrameState): String = buildString(512) {
        append('{')
        appendStringField("type", "display_state", first = true)
        appendStringField("state", if (state.photo != null) "PHOTO" else "IDLE")
        appendBooleanField("offlineMode", state.offlineMode)
        appendStringField("syncMode", state.syncMode.name)
        appendBooleanField("showQrPanel", state.showQrPanel)
        appendStringField("qrStatus", state.qrStatus.name)
        appendLongField("updatedAtMillis", state.updatedAtMillis)
        append(",\"photo\":")
        val photo = state.photo
        if (photo == null) {
            append("null")
        } else {
            val onlineDriveUrl = if (!state.offlineMode) {
                photo.driveFileUrl?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
            val qrSvgUrl = if (
                state.showQrPanel &&
                state.qrStatus == DisplayQrStatus.READY &&
                onlineDriveUrl != null
            ) {
                "/api/qr/${photo.photoId}?v=${state.updatedAtMillis}"
            } else {
                null
            }
            append('{')
            appendLongField("id", photo.photoId, first = true)
            appendStringField("fileName", photo.fileName)
            appendStringField("captureDateKey", photo.captureDateKey)
            appendStringField("imageUrl", "/api/photo/${photo.photoId}?v=${state.photoVersion}")
            appendNullableStringField("qrSvgUrl", qrSvgUrl)
            appendNullableStringField("driveFileUrl", onlineDriveUrl)
            appendStringField("uploadStatus", photo.uploadStatus.name)
            appendBooleanField("isStarred", photo.isStarred)
            append(",\"exif\":")
            val trimmedExif = photo.exifJson?.trim()
            if (isValidJsonObject(trimmedExif)) {
                append(trimmedExif)
            } else {
                append("null")
            }
            append('}')
        }
        append('}')
    }

    /**
     * Generates a compact, crisp SVG QR code with locked `#FFFFFF` quiet-zone background
     * and `#09090B` foreground modules.
     */
    fun encodeQrSvg(
        content: String,
        quietZoneModules: Int = 2,
    ): String {
        val matrix = QrGenerator.encodeMatrix(
            content = content,
            sizePx = 1,
            quietZoneModules = quietZoneModules,
        )
        val size = matrix.size
        val pathData = buildString(size * size * 2) {
            for (y in 0 until size) {
                var x = 0
                while (x < size) {
                    if (!matrix.get(x, y)) {
                        x++
                        continue
                    }
                    val startX = x
                    while (x < size && matrix.get(x, y)) {
                        x++
                    }
                    val runLen = x - startX
                    append('M').append(startX).append(' ').append(y)
                    append('h').append(runLen).append("v1h-").append(runLen).append('z')
                }
            }
        }
        return buildString(pathData.length + 220) {
            append("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 """)
            append(size).append(' ').append(size)
            append("""" width="100%" height="100%" shape-rendering="crispEdges" role="img" aria-label="Download photo QR code">""")
            append("""<rect width="""").append(size).append("""" height="""").append(size).append("""" fill="#FFFFFF"/>""")
            append("""<path d="""").append(pathData).append("""" fill="#09090B"/>""")
            append("</svg>")
        }
    }

    fun escapeJson(raw: String): String = buildString(raw.length) {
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

    internal fun isValidJsonObject(raw: String?): Boolean {
        if (raw.isNullOrEmpty()) return false
        return StrictJsonObjectValidator(raw).validateRootObject()
    }

    private fun StringBuilder.appendKey(key: String, first: Boolean) {
        if (!first) append(',')
        append('"').append(escapeJson(key)).append("\":")
    }

    private fun StringBuilder.appendStringField(key: String, value: String, first: Boolean = false) {
        appendKey(key, first)
        append('"').append(escapeJson(value)).append('"')
    }

    private fun StringBuilder.appendNullableStringField(key: String, value: String?, first: Boolean = false) {
        appendKey(key, first)
        if (value == null) {
            append("null")
        } else {
            append('"').append(escapeJson(value)).append('"')
        }
    }

    private fun StringBuilder.appendBooleanField(key: String, value: Boolean, first: Boolean = false) {
        appendKey(key, first)
        append(value)
    }

    private fun StringBuilder.appendLongField(key: String, value: Long, first: Boolean = false) {
        appendKey(key, first)
        append(value)
    }
}

/**
 * Strict RFC 8259 recursive-descent JSON object validator so malformed EXIF payloads
 * never corrupt outgoing WebSocket frames.
 */
private class StrictJsonObjectValidator(private val input: String) {
    private var pos: Int = 0

    fun validateRootObject(): Boolean {
        skipWhitespace()
        if (!parseObject(depth = 0)) return false
        skipWhitespace()
        return pos == input.length
    }

    private fun parseValue(depth: Int): Boolean {
        if (depth > MAX_NESTING_DEPTH) return false
        skipWhitespace()
        if (pos >= input.length) return false
        return when (input[pos]) {
            '{' -> parseObject(depth + 1)
            '[' -> parseArray(depth + 1)
            '"' -> parseString()
            't' -> consumeLiteral("true")
            'f' -> consumeLiteral("false")
            'n' -> consumeLiteral("null")
            '-', in '0'..'9' -> parseNumber()
            else -> false
        }
    }

    private fun parseObject(depth: Int): Boolean {
        if (depth > MAX_NESTING_DEPTH || pos >= input.length || input[pos] != '{') return false
        pos++
        skipWhitespace()
        if (pos < input.length && input[pos] == '}') {
            pos++
            return true
        }
        while (true) {
            skipWhitespace()
            if (!parseString()) return false
            skipWhitespace()
            if (pos >= input.length || input[pos] != ':') return false
            pos++
            if (!parseValue(depth)) return false
            skipWhitespace()
            if (pos >= input.length) return false
            when (input[pos]) {
                ',' -> pos++
                '}' -> {
                    pos++
                    return true
                }
                else -> return false
            }
        }
    }

    private fun parseArray(depth: Int): Boolean {
        if (depth > MAX_NESTING_DEPTH || pos >= input.length || input[pos] != '[') return false
        pos++
        skipWhitespace()
        if (pos < input.length && input[pos] == ']') {
            pos++
            return true
        }
        while (true) {
            if (!parseValue(depth)) return false
            skipWhitespace()
            if (pos >= input.length) return false
            when (input[pos]) {
                ',' -> pos++
                ']' -> {
                    pos++
                    return true
                }
                else -> return false
            }
        }
    }

    private fun parseString(): Boolean {
        if (pos >= input.length || input[pos] != '"') return false
        pos++
        while (pos < input.length) {
            val ch = input[pos++]
            when {
                ch == '"' -> return true
                ch == '\\' -> {
                    if (pos >= input.length) return false
                    when (input[pos++]) {
                        '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> Unit
                        'u' -> {
                            if (pos + 4 > input.length) return false
                            for (i in 0 until 4) {
                                if (!isHexDigit(input[pos + i])) return false
                            }
                            pos += 4
                        }
                        else -> return false
                    }
                }
                ch.code < 0x20 -> return false
            }
        }
        return false
    }

    private fun parseNumber(): Boolean {
        if (pos < input.length && input[pos] == '-') pos++
        if (pos >= input.length) return false
        if (input[pos] == '0') {
            pos++
        } else if (input[pos] in '1'..'9') {
            pos++
            while (pos < input.length && input[pos] in '0'..'9') pos++
        } else {
            return false
        }
        if (pos < input.length && input[pos] == '.') {
            pos++
            if (pos >= input.length || input[pos] !in '0'..'9') return false
            while (pos < input.length && input[pos] in '0'..'9') pos++
        }
        if (pos < input.length && (input[pos] == 'e' || input[pos] == 'E')) {
            pos++
            if (pos < input.length && (input[pos] == '+' || input[pos] == '-')) pos++
            if (pos >= input.length || input[pos] !in '0'..'9') return false
            while (pos < input.length && input[pos] in '0'..'9') pos++
        }
        return true
    }

    private fun consumeLiteral(literal: String): Boolean {
        if (!input.startsWith(literal, startIndex = pos)) return false
        pos += literal.length
        return true
    }

    private fun skipWhitespace() {
        while (pos < input.length) {
            when (input[pos]) {
                ' ', '\t', '\n', '\r' -> pos++
                else -> return
            }
        }
    }

    private fun isHexDigit(ch: Char): Boolean =
        ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'

    companion object {
        private const val MAX_NESTING_DEPTH: Int = 64
    }
}
