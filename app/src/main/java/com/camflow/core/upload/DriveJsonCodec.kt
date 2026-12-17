package com.camflow.core.upload

import java.util.Locale

/**
 * Pure-JVM JSON encoder/extractor for Google Drive v3 payloads.
 * Zero dependency on Android's `org.json` stub so JVM JUnit 5 tests run without Robolectric.
 */
object DriveJsonCodec {

    private const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
    private const val PUBLIC_READER_PERMISSION_JSON = """{"role":"reader","type":"anyone"}"""

    fun encodeFolderMetadata(folderName: String): String =
        """{"name":"${escapeJson(folderName)}","mimeType":"$FOLDER_MIME_TYPE"}"""

    fun encodeUploadMetadata(fileName: String, parentFolderId: String): String =
        """{"name":"${escapeJson(fileName)}","parents":["${escapeJson(parentFolderId)}"]}"""

    fun encodePublicReaderPermission(): String = PUBLIC_READER_PERMISSION_JSON

    /**
     * Extracts the first string value associated with [fieldName] anywhere in [json]
     * (top-level or nested object), ignoring occurrences inside string literals.
     */
    fun extractStringField(json: String, fieldName: String): String? =
        extractAllStringFields(json, fieldName).firstOrNull()

    /**
     * Extracts all string values associated with [fieldName] in [json] (e.g. multiple `reason` entries).
     */
    fun extractAllStringFields(json: String, fieldName: String): List<String> {
        val matches = mutableListOf<String>()
        val len = json.length
        var i = 0

        while (i < len) {
            if (json[i] != '"') {
                i++
                continue
            }

            val parsedKey = readJsonString(json, i) ?: break
            val token = parsedKey.first
            var next = skipWhitespace(json, parsedKey.second)

            if (next < len && json[next] == ':') {
                next = skipWhitespace(json, next + 1)
                if (next < len && json[next] == '"') {
                    val parsedValue = readJsonString(json, next) ?: break
                    if (token == fieldName) {
                        matches.add(parsedValue.first)
                    }
                    i = parsedValue.second
                } else {
                    // Value is a nested object, array, number, boolean, or null — continue scanning from it.
                    i = next
                }
            } else {
                // Standalone string inside an array — advance past it.
                i = next
            }
        }
        return matches
    }

    fun escapeJson(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        return sb.toString()
    }

    private fun skipWhitespace(json: String, startIndex: Int): Int {
        var i = startIndex
        while (i < json.length && json[i].isWhitespace()) {
            i++
        }
        return i
    }

    /**
     * Parses a JSON string literal beginning at [quoteIndex] (pointing at opening `"`).
     * Returns `Pair(decodedString, nextIndexAfterClosingQuote)` or `null` on malformed input.
     */
    private fun readJsonString(json: String, quoteIndex: Int): Pair<String, Int>? {
        if (quoteIndex >= json.length || json[quoteIndex] != '"') return null
        val sb = StringBuilder()
        var i = quoteIndex + 1
        val len = json.length
        while (i < len) {
            val ch = json[i]
            when (ch) {
                '"' -> return sb.toString() to (i + 1)
                '\\' -> {
                    i++
                    if (i >= len) return null
                    when (val esc = json[i]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (i + 4 >= len) return null
                            val hex = json.substring(i + 1, i + 5)
                            val codePoint = hex.toIntOrNull(16) ?: return null
                            sb.append(codePoint.toChar())
                            i += 4
                        }
                        else -> sb.append(esc)
                    }
                    i++
                }
                else -> {
                    sb.append(ch)
                    i++
                }
            }
        }
        return null
    }
}
