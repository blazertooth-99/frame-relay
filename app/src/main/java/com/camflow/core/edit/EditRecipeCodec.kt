package com.camflow.core.edit

import java.util.Locale

/**
 * Pure-JVM RFC 8259 JSON encoder and strict parser for [EditRecipe], [XmpToneParams],
 * and `.cube` LUT metadata. Zero `org.json` dependency so JVM unit tests run identically to Android.
 */
object EditRecipeCodec {

    fun encode(recipe: EditRecipe): String {
        val normalized = recipe.normalized()
        return buildString(384) {
            append('{')
            appendNullableLongField("xmpPresetId", normalized.xmpPresetId, first = true)
            append(",\"tone\":")
            appendToneObject(normalized.tone)
            appendNullableLongField("lutPresetId", normalized.lutPresetId)
            appendFloatField("lutIntensity", normalized.lutIntensity)
            appendStringField("cropRatio", normalized.cropRatio.name)
            append(",\"cropRect\":")
            val rect = normalized.cropRect
            if (rect == null) {
                append("null")
            } else {
                append('{')
                appendFloatField("left", rect.left, first = true)
                appendFloatField("top", rect.top)
                appendFloatField("right", rect.right)
                appendFloatField("bottom", rect.bottom)
                append('}')
            }
            append('}')
        }
    }

    fun decode(json: String?): Result<EditRecipe> {
        if (json.isNullOrBlank()) {
            return Result.success(EditRecipe())
        }
        return runCatching {
            val root = StrictJsonParser(json).parseRootObject()
            val xmpPresetId = root.optionalLong("xmpPresetId")
            val toneMap = root.optionalObject("tone")
            val tone = if (toneMap == null) XmpToneParams() else parseToneFromMap(toneMap)
            val lutPresetId = root.optionalLong("lutPresetId")
            val lutIntensity = root.optionalFloat("lutIntensity", defaultValue = 1.0f)
            val cropRatioName = root.optionalString("cropRatio")
            val cropRatio = if (cropRatioName == null) {
                CropAspectRatio.ORIGINAL
            } else {
                runCatching { CropAspectRatio.valueOf(cropRatioName) }
                    .getOrElse { throw IllegalArgumentException("Unsupported cropRatio: $cropRatioName") }
            }
            val cropRectMap = root.optionalObject("cropRect")
            val cropRect = cropRectMap?.let { rectMap ->
                NormalizedCropRect(
                    left = rectMap.requiredFloat("left"),
                    top = rectMap.requiredFloat("top"),
                    right = rectMap.requiredFloat("right"),
                    bottom = rectMap.requiredFloat("bottom"),
                )
            }
            EditRecipe(
                xmpPresetId = xmpPresetId,
                tone = tone,
                lutPresetId = lutPresetId,
                lutIntensity = lutIntensity,
                cropRatio = cropRatio,
                cropRect = cropRect,
            ).normalized()
        }
    }

    fun encodeToneParams(tone: XmpToneParams): String {
        val clamped = tone.clamped()
        return buildString(220) {
            appendToneObject(clamped)
        }
    }

    fun decodeToneParams(json: String?): Result<XmpToneParams> {
        if (json.isNullOrBlank()) {
            return Result.success(XmpToneParams())
        }
        return runCatching {
            val root = StrictJsonParser(json).parseRootObject()
            parseToneFromMap(root).clamped()
        }
    }

    fun encodeCubeLutMetadata(
        title: String,
        size: Int,
        domainMin: FloatArray,
        domainMax: FloatArray,
    ): String = buildString(180) {
        append('{')
        appendStringField("title", title, first = true)
        appendLongField("size", size.toLong())
        append(",\"domainMin\":[")
        append(formatFloat(domainMin[0])).append(',')
        append(formatFloat(domainMin[1])).append(',')
        append(formatFloat(domainMin[2]))
        append("],\"domainMax\":[")
        append(formatFloat(domainMax[0])).append(',')
        append(formatFloat(domainMax[1])).append(',')
        append(formatFloat(domainMax[2]))
        append("]}")
    }

    private fun parseToneFromMap(map: Map<String, Any?>): XmpToneParams = XmpToneParams(
        exposure = map.optionalFloat("exposure", 0f),
        contrast = map.optionalFloat("contrast", 0f),
        highlights = map.optionalFloat("highlights", 0f),
        shadows = map.optionalFloat("shadows", 0f),
        whites = map.optionalFloat("whites", 0f),
        blacks = map.optionalFloat("blacks", 0f),
        temperature = map.optionalFloat("temperature", 0f),
        tint = map.optionalFloat("tint", 0f),
        vibrance = map.optionalFloat("vibrance", 0f),
        saturation = map.optionalFloat("saturation", 0f),
    )

    private fun StringBuilder.appendToneObject(tone: XmpToneParams) {
        append('{')
        appendFloatField("exposure", tone.exposure, first = true)
        appendFloatField("contrast", tone.contrast)
        appendFloatField("highlights", tone.highlights)
        appendFloatField("shadows", tone.shadows)
        appendFloatField("whites", tone.whites)
        appendFloatField("blacks", tone.blacks)
        appendFloatField("temperature", tone.temperature)
        appendFloatField("tint", tone.tint)
        appendFloatField("vibrance", tone.vibrance)
        appendFloatField("saturation", tone.saturation)
        append('}')
    }

    private fun StringBuilder.appendKey(key: String, first: Boolean) {
        if (!first) append(',')
        append('"').append(escapeJson(key)).append("\":")
    }

    private fun StringBuilder.appendStringField(key: String, value: String, first: Boolean = false) {
        appendKey(key, first)
        append('"').append(escapeJson(value)).append('"')
    }

    private fun StringBuilder.appendLongField(key: String, value: Long, first: Boolean = false) {
        appendKey(key, first)
        append(value)
    }

    private fun StringBuilder.appendNullableLongField(key: String, value: Long?, first: Boolean = false) {
        appendKey(key, first)
        if (value == null) append("null") else append(value)
    }

    private fun StringBuilder.appendFloatField(key: String, value: Float, first: Boolean = false) {
        appendKey(key, first)
        append(formatFloat(value))
    }

    private fun formatFloat(value: Float): String {
        val safe = if (value.isFinite()) value else 0f
        if (safe == 0f || safe == -0f) return "0"
        val formatted = String.format(Locale.ROOT, "%.6f", safe)
            .trimEnd('0')
            .trimEnd('.')
        return if (formatted == "-0" || formatted.isEmpty()) "0" else formatted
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

    private fun Map<String, Any?>.optionalLong(key: String): Long? {
        val value = this[key] ?: return null
        return when (value) {
            is Long -> value
            is Double -> {
                val asLong = value.toLong()
                if (value.isFinite() && asLong.toDouble() == value) {
                    asLong
                } else {
                    throw IllegalArgumentException("Expected integer for '$key', got $value")
                }
            }
            else -> throw IllegalArgumentException("Expected number or null for '$key'")
        }
    }

    private fun Map<String, Any?>.optionalFloat(key: String, defaultValue: Float): Float {
        val value = this[key] ?: return defaultValue
        return when (value) {
            is Long -> value.toFloat()
            is Double -> {
                val asFloat = value.toFloat()
                if (!asFloat.isFinite()) {
                    throw IllegalArgumentException("Non-finite float for '$key'")
                }
                asFloat
            }
            else -> throw IllegalArgumentException("Expected number or null for '$key'")
        }
    }

    private fun Map<String, Any?>.requiredFloat(key: String): Float {
        if (!containsKey(key) || this[key] == null) {
            throw IllegalArgumentException("Missing required numeric field '$key'")
        }
        return optionalFloat(key, 0f)
    }

    private fun Map<String, Any?>.optionalString(key: String): String? {
        val value = this[key] ?: return null
        return value as? String ?: throw IllegalArgumentException("Expected string or null for '$key'")
    }

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any?>.optionalObject(key: String): Map<String, Any?>? {
        val value = this[key] ?: return null
        return value as? Map<String, Any?>
            ?: throw IllegalArgumentException("Expected JSON object or null for '$key'")
    }
}

/**
 * Minimal strict RFC 8259 recursive-descent JSON parser.
 */
private class StrictJsonParser(private val input: String) {
    private var pos: Int = 0

    fun parseRootObject(): Map<String, Any?> {
        skipWhitespace()
        val obj = parseObject(depth = 0)
        skipWhitespace()
        if (pos != input.length) {
            throw IllegalArgumentException("Unexpected trailing character at index $pos")
        }
        return obj
    }

    private fun parseValue(depth: Int): Any? {
        if (depth > MAX_NESTING_DEPTH) {
            throw IllegalArgumentException("JSON nesting depth exceeds $MAX_NESTING_DEPTH")
        }
        skipWhitespace()
        if (pos >= input.length) {
            throw IllegalArgumentException("Unexpected end of JSON input")
        }
        return when (input[pos]) {
            '{' -> parseObject(depth + 1)
            '[' -> parseArray(depth + 1)
            '"' -> parseString()
            't' -> {
                consumeLiteral("true")
                true
            }
            'f' -> {
                consumeLiteral("false")
                false
            }
            'n' -> {
                consumeLiteral("null")
                null
            }
            '-', in '0'..'9' -> parseNumber()
            else -> throw IllegalArgumentException("Unexpected token '${input[pos]}' at index $pos")
        }
    }

    private fun parseObject(depth: Int): Map<String, Any?> {
        if (depth > MAX_NESTING_DEPTH) {
            throw IllegalArgumentException("JSON nesting depth exceeds $MAX_NESTING_DEPTH")
        }
        if (pos >= input.length || input[pos] != '{') {
            throw IllegalArgumentException("Expected '{' at index $pos")
        }
        pos++
        skipWhitespace()
        val result = LinkedHashMap<String, Any?>()
        if (pos < input.length && input[pos] == '}') {
            pos++
            return result
        }
        while (true) {
            skipWhitespace()
            val key = parseString()
            skipWhitespace()
            if (pos >= input.length || input[pos] != ':') {
                throw IllegalArgumentException("Expected ':' after key '$key' at index $pos")
            }
            pos++
            result[key] = parseValue(depth)
            skipWhitespace()
            if (pos >= input.length) {
                throw IllegalArgumentException("Unterminated JSON object")
            }
            when (input[pos]) {
                ',' -> pos++
                '}' -> {
                    pos++
                    return result
                }
                else -> throw IllegalArgumentException("Expected ',' or '}' at index $pos")
            }
        }
    }

    private fun parseArray(depth: Int): List<Any?> {
        if (depth > MAX_NESTING_DEPTH) {
            throw IllegalArgumentException("JSON nesting depth exceeds $MAX_NESTING_DEPTH")
        }
        if (pos >= input.length || input[pos] != '[') {
            throw IllegalArgumentException("Expected '[' at index $pos")
        }
        pos++
        skipWhitespace()
        val items = ArrayList<Any?>()
        if (pos < input.length && input[pos] == ']') {
            pos++
            return items
        }
        while (true) {
            items.add(parseValue(depth))
            skipWhitespace()
            if (pos >= input.length) {
                throw IllegalArgumentException("Unterminated JSON array")
            }
            when (input[pos]) {
                ',' -> pos++
                ']' -> {
                    pos++
                    return items
                }
                else -> throw IllegalArgumentException("Expected ',' or ']' at index $pos")
            }
        }
    }

    private fun parseString(): String {
        if (pos >= input.length || input[pos] != '"') {
            throw IllegalArgumentException("Expected '\"' at index $pos")
        }
        pos++
        val sb = StringBuilder()
        while (pos < input.length) {
            val ch = input[pos++]
            when {
                ch == '"' -> return sb.toString()
                ch == '\\' -> {
                    if (pos >= input.length) {
                        throw IllegalArgumentException("Unterminated escape sequence")
                    }
                    when (val esc = input[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > input.length) {
                                throw IllegalArgumentException("Incomplete unicode escape at index $pos")
                            }
                            val hex = input.substring(pos, pos + 4)
                            if (!hex.all { isHexDigit(it) }) {
                                throw IllegalArgumentException("Invalid unicode escape '\\u$hex'")
                            }
                            sb.append(hex.toInt(16).toChar())
                            pos += 4
                        }
                        else -> throw IllegalArgumentException("Invalid escape '\\$esc' at index $pos")
                    }
                }
                ch.code < 0x20 -> throw IllegalArgumentException("Unescaped control character at index ${pos - 1}")
                else -> sb.append(ch)
            }
        }
        throw IllegalArgumentException("Unterminated JSON string")
    }

    private fun parseNumber(): Number {
        val start = pos
        if (pos < input.length && input[pos] == '-') pos++
        if (pos >= input.length) {
            throw IllegalArgumentException("Invalid JSON number at index $start")
        }
        if (input[pos] == '0') {
            pos++
        } else if (input[pos] in '1'..'9') {
            pos++
            while (pos < input.length && input[pos] in '0'..'9') pos++
        } else {
            throw IllegalArgumentException("Invalid JSON number at index $start")
        }

        var isFloat = false
        if (pos < input.length && input[pos] == '.') {
            isFloat = true
            pos++
            if (pos >= input.length || input[pos] !in '0'..'9') {
                throw IllegalArgumentException("Invalid fractional number at index $start")
            }
            while (pos < input.length && input[pos] in '0'..'9') pos++
        }
        if (pos < input.length && (input[pos] == 'e' || input[pos] == 'E')) {
            isFloat = true
            pos++
            if (pos < input.length && (input[pos] == '+' || input[pos] == '-')) pos++
            if (pos >= input.length || input[pos] !in '0'..'9') {
                throw IllegalArgumentException("Invalid exponent in number at index $start")
            }
            while (pos < input.length && input[pos] in '0'..'9') pos++
        }

        val token = input.substring(start, pos)
        if (!isFloat) {
            token.toLongOrNull()?.let { return it }
        }
        val parsed = token.toDoubleOrNull()
            ?: throw IllegalArgumentException("Malformed number '$token'")
        if (!parsed.isFinite()) {
            throw IllegalArgumentException("Non-finite number '$token'")
        }
        return parsed
    }

    private fun consumeLiteral(literal: String) {
        if (!input.startsWith(literal, startIndex = pos)) {
            throw IllegalArgumentException("Expected '$literal' at index $pos")
        }
        pos += literal.length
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
        private const val MAX_NESTING_DEPTH: Int = 32
    }
}
