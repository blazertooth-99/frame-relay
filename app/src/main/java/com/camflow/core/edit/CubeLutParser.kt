package com.camflow.core.edit

import java.io.BufferedReader
import java.io.File
import java.io.StringReader
import kotlin.math.pow
import kotlin.math.roundToInt

class CubeLutParseException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Parsed Adobe `.cube` 3D LUT in standard R-fastest memory layout:
 * `tableIndex(r, g, b) = ((b * size + g) * size + r) * 3`.
 */
data class CubeLut3D(
    val title: String,
    val size: Int,
    val domainMin: FloatArray = floatArrayOf(0f, 0f, 0f),
    val domainMax: FloatArray = floatArrayOf(1f, 1f, 1f),
    val table: FloatArray,
) {
    init {
        require(size in SUPPORTED_SIZES) {
            "Unsupported 3D LUT size: $size (supported: $SUPPORTED_SIZES)"
        }
        require(domainMin.size == 3 && domainMax.size == 3) {
            "DOMAIN_MIN and DOMAIN_MAX must each have 3 components"
        }
        for (i in 0..2) {
            require(domainMin[i].isFinite() && domainMax[i].isFinite()) {
                "Domain bounds must be finite"
            }
            require(domainMax[i] > domainMin[i]) {
                "DOMAIN_MAX[$i] (${domainMax[i]}) must be greater than DOMAIN_MIN[$i] (${domainMin[i]})"
            }
        }
        val expectedLength = size * size * size * 3
        require(table.size == expectedLength) {
            "LUT table length ${table.size} does not match expected $expectedLength for size $size"
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CubeLut3D) return false
        return title == other.title &&
            size == other.size &&
            domainMin.contentEquals(other.domainMin) &&
            domainMax.contentEquals(other.domainMax) &&
            table.contentEquals(other.table)
    }

    override fun hashCode(): Int {
        var result = title.hashCode()
        result = 31 * result + size
        result = 31 * result + domainMin.contentHashCode()
        result = 31 * result + domainMax.contentHashCode()
        result = 31 * result + table.contentHashCode()
        return result
    }

    companion object {
        val SUPPORTED_SIZES: Set<Int> = setOf(17, 33, 65)
    }
}

/**
 * Streaming pure-JVM Adobe `.cube` 3D LUT parser supporting 17³, 33³, and 65³ tables
 * without doubling peak RAM allocation.
 */
object CubeLutParser {

    fun parse(content: String): Result<CubeLut3D> =
        BufferedReader(StringReader(content)).use { reader ->
            parseReader(reader)
        }

    fun parseFile(file: File): Result<CubeLut3D> {
        if (!file.exists() || !file.isFile) {
            return Result.failure(CubeLutParseException("LUT file does not exist: ${file.absolutePath}"))
        }
        return try {
            file.bufferedReader(Charsets.UTF_8).use { reader ->
                parseReader(reader)
            }
        } catch (t: Throwable) {
            Result.failure(CubeLutParseException("Failed to read LUT file: ${file.name}", t))
        }
    }

    private fun parseReader(reader: BufferedReader): Result<CubeLut3D> {
        var title = ""
        var size: Int? = null
        var domainMin = floatArrayOf(0f, 0f, 0f)
        var domainMax = floatArrayOf(1f, 1f, 1f)
        var table: FloatArray? = null
        var expectedRows = 0
        var rowCount = 0
        var lineNumber = 0
        val rowScratch = FloatArray(3)

        try {
            while (true) {
                val rawLine = reader.readLine() ?: break
                lineNumber++
                val cleaned = (if (lineNumber == 1) rawLine.removePrefix("\uFEFF") else rawLine).trim()
                if (cleaned.isEmpty() || cleaned.startsWith("#")) continue

                val firstChar = cleaned[0]
                if (firstChar.isLetter()) {
                    when {
                        startsWithKeyword(cleaned, "TITLE") -> {
                            title = extractTitle(cleaned)
                        }
                        startsWithKeyword(cleaned, "LUT_1D_SIZE") -> {
                            throw CubeLutParseException(
                                "1D LUT (LUT_1D_SIZE) is not supported at line $lineNumber",
                            )
                        }
                        startsWithKeyword(cleaned, "LUT_3D_SIZE") -> {
                            if (size != null) {
                                throw CubeLutParseException("Duplicate LUT_3D_SIZE at line $lineNumber")
                            }
                            val arg = cleaned.substring("LUT_3D_SIZE".length).substringBefore('#').trim()
                            val parsedSize = arg.toIntOrNull()
                                ?: throw CubeLutParseException("Invalid LUT_3D_SIZE '$arg' at line $lineNumber")
                            if (parsedSize !in CubeLut3D.SUPPORTED_SIZES) {
                                throw CubeLutParseException(
                                    "Unsupported LUT_3D_SIZE $parsedSize at line $lineNumber (supported: 17, 33, 65)",
                                )
                            }
                            size = parsedSize
                            expectedRows = parsedSize * parsedSize * parsedSize
                            table = FloatArray(expectedRows * 3)
                        }
                        startsWithKeyword(cleaned, "DOMAIN_MIN") -> {
                            val args = cleaned.substring("DOMAIN_MIN".length).trim()
                            parseThreeFiniteFloats(args, lineNumber, rowScratch)
                            domainMin = rowScratch.copyOf()
                        }
                        startsWithKeyword(cleaned, "DOMAIN_MAX") -> {
                            val args = cleaned.substring("DOMAIN_MAX".length).trim()
                            parseThreeFiniteFloats(args, lineNumber, rowScratch)
                            domainMax = rowScratch.copyOf()
                        }
                        else -> {
                            throw CubeLutParseException("Unsupported directive at line $lineNumber: '$cleaned'")
                        }
                    }
                    continue
                }

                val activeTable = table
                    ?: throw CubeLutParseException("RGB data encountered before LUT_3D_SIZE at line $lineNumber")
                if (rowCount >= expectedRows) {
                    throw CubeLutParseException(
                        "Extra LUT data row at line $lineNumber (expected exactly $expectedRows rows)",
                    )
                }

                parseThreeFiniteFloats(cleaned, lineNumber, rowScratch)
                val baseIndex = rowCount * 3
                activeTable[baseIndex] = rowScratch[0]
                activeTable[baseIndex + 1] = rowScratch[1]
                activeTable[baseIndex + 2] = rowScratch[2]
                rowCount++
            }

            val finalSize = size
                ?: throw CubeLutParseException("Missing required LUT_3D_SIZE directive")
            val finalTable = table
                ?: throw CubeLutParseException("Missing LUT table data")

            for (i in 0..2) {
                if (domainMax[i] <= domainMin[i]) {
                    throw CubeLutParseException(
                        "Invalid domain on channel $i: DOMAIN_MIN=${domainMin[i]} >= DOMAIN_MAX=${domainMax[i]}",
                    )
                }
            }
            if (rowCount != expectedRows) {
                throw CubeLutParseException(
                    "Truncated 3D LUT: found $rowCount rows, expected $expectedRows for size $finalSize",
                )
            }

            return Result.success(
                CubeLut3D(
                    title = title,
                    size = finalSize,
                    domainMin = domainMin,
                    domainMax = domainMax,
                    table = finalTable,
                ),
            )
        } catch (e: CubeLutParseException) {
            return Result.failure(e)
        } catch (t: Throwable) {
            return Result.failure(CubeLutParseException("Failed to parse .cube LUT: ${t.message}", t))
        }
    }

    private fun startsWithKeyword(line: String, keyword: String): Boolean {
        if (!line.startsWith(keyword)) return false
        return line.length == keyword.length || line[keyword.length].isWhitespace()
    }

    private fun extractTitle(line: String): String {
        val raw = line.substring("TITLE".length).trim()
        return if (raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            raw.substring(1, raw.length - 1)
        } else {
            raw
        }
    }

    /**
     * Zero-regex whitespace tokenizer for high-throughput parsing of up to 274,625 RGB rows.
     */
    private fun parseThreeFiniteFloats(
        line: String,
        lineNumber: Int,
        out: FloatArray,
    ) {
        val len = line.length
        var idx = 0
        var count = 0

        while (idx < len) {
            while (idx < len && line[idx].isWhitespace()) idx++
            if (idx >= len) break
            if (line[idx] == '#') break

            val start = idx
            while (idx < len && !line[idx].isWhitespace() && line[idx] != '#') idx++
            if (count >= 3) {
                throw CubeLutParseException("Expected 3 RGB values at line $lineNumber, found more")
            }
            val token = line.substring(start, idx)
            val parsed = token.toFloatOrNull()
                ?: throw CubeLutParseException("Non-numeric value '$token' at line $lineNumber")
            if (!parsed.isFinite()) {
                throw CubeLutParseException("Non-finite value '$token' at line $lineNumber")
            }
            out[count++] = parsed
        }

        if (count != 3) {
            throw CubeLutParseException("Expected 3 RGB values at line $lineNumber, found $count")
        }
    }
}

/**
 * Pure-JVM deterministic trilinear 3D LUT sampler and pro-camera XMP Basic Panel tone evaluator.
 * Math matches the GLSL `#version 300 es` fragment shader in [GpuLutRenderer].
 */
object CubeLutEvaluator {

    fun sampleTrilinear(
        lut: CubeLut3D,
        r: Float,
        g: Float,
        b: Float,
        outRgb: FloatArray,
    ) {
        val size = lut.size
        val maxIdx = size - 1
        val dMin = lut.domainMin
        val dMax = lut.domainMax
        val table = lut.table

        val nr = ((r - dMin[0]) / (dMax[0] - dMin[0])).coerceIn(0f, 1f)
        val ng = ((g - dMin[1]) / (dMax[1] - dMin[1])).coerceIn(0f, 1f)
        val nb = ((b - dMin[2]) / (dMax[2] - dMin[2])).coerceIn(0f, 1f)

        val fx = nr * maxIdx
        val fy = ng * maxIdx
        val fz = nb * maxIdx

        val x0 = fx.toInt().coerceIn(0, maxIdx)
        val y0 = fy.toInt().coerceIn(0, maxIdx)
        val z0 = fz.toInt().coerceIn(0, maxIdx)
        val x1 = (x0 + 1).coerceAtMost(maxIdx)
        val y1 = (y0 + 1).coerceAtMost(maxIdx)
        val z1 = (z0 + 1).coerceAtMost(maxIdx)

        val dx = fx - x0
        val dy = fy - y0
        val dz = fz - z0
        val invDx = 1f - dx
        val invDy = 1f - dy
        val invDz = 1f - dz

        // Adobe .cube R-fastest order: ((b * size + g) * size + r) * 3
        val i000 = ((z0 * size + y0) * size + x0) * 3
        val i100 = ((z0 * size + y0) * size + x1) * 3
        val i010 = ((z0 * size + y1) * size + x0) * 3
        val i110 = ((z0 * size + y1) * size + x1) * 3
        val i001 = ((z1 * size + y0) * size + x0) * 3
        val i101 = ((z1 * size + y0) * size + x1) * 3
        val i011 = ((z1 * size + y1) * size + x0) * 3
        val i111 = ((z1 * size + y1) * size + x1) * 3

        for (c in 0..2) {
            val c00 = table[i000 + c] * invDx + table[i100 + c] * dx
            val c10 = table[i010 + c] * invDx + table[i110 + c] * dx
            val c01 = table[i001 + c] * invDx + table[i101 + c] * dx
            val c11 = table[i011 + c] * invDx + table[i111 + c] * dx

            val c0 = c00 * invDy + c10 * dy
            val c1 = c01 * invDy + c11 * dy

            outRgb[c] = (c0 * invDz + c1 * dz).coerceIn(0f, 1f)
        }
    }

    fun applyTone(
        r: Float,
        g: Float,
        b: Float,
        tone: XmpToneParams,
        outRgb: FloatArray,
    ) {
        if (tone.isIdentity) {
            outRgb[0] = r.coerceIn(0f, 1f)
            outRgb[1] = g.coerceIn(0f, 1f)
            outRgb[2] = b.coerceIn(0f, 1f)
            return
        }

        var cr = r.coerceIn(0f, 1f)
        var cg = g.coerceIn(0f, 1f)
        var cb = b.coerceIn(0f, 1f)

        // 1. Exposure (EV stops: 2^ev)
        if (tone.exposure != 0f) {
            val expMul = 2.0f.pow(tone.exposure)
            cr *= expMul
            cg *= expMul
            cb *= expMul
        }

        // 2. White Balance (Temperature & Tint)
        if (tone.temperature != 0f || tone.tint != 0f) {
            val temp = tone.temperature / 100f
            val tint = tone.tint / 100f
            cr *= (1f + temp * 0.25f + tint * 0.08f).coerceAtLeast(0.1f)
            cg *= (1f - tint * 0.20f).coerceAtLeast(0.1f)
            cb *= (1f - temp * 0.25f + tint * 0.08f).coerceAtLeast(0.1f)
        }

        cr = cr.coerceIn(0f, 1f)
        cg = cg.coerceIn(0f, 1f)
        cb = cb.coerceIn(0f, 1f)

        // 3. Contrast pivot around mid-grey 0.5
        if (tone.contrast != 0f) {
            val cFactor = 1f + (tone.contrast / 100f) * 0.65f
            cr = ((cr - 0.5f) * cFactor + 0.5f).coerceIn(0f, 1f)
            cg = ((cg - 0.5f) * cFactor + 0.5f).coerceIn(0f, 1f)
            cb = ((cb - 0.5f) * cFactor + 0.5f).coerceIn(0f, 1f)
        }

        // 4. Luminance-masked Highlights / Shadows / Whites / Blacks
        if (tone.highlights != 0f || tone.shadows != 0f || tone.whites != 0f || tone.blacks != 0f) {
            val luma = 0.2126f * cr + 0.7152f * cg + 0.0722f * cb
            val hlMask = smoothstep(0.45f, 0.95f, luma)
            val shMask = 1f - smoothstep(0.05f, 0.55f, luma)
            val whMask = smoothstep(0.75f, 1.0f, luma)
            val blMask = 1f - smoothstep(0.0f, 0.25f, luma)

            val toneDelta = (tone.highlights / 100f) * 0.28f * hlMask +
                (tone.shadows / 100f) * 0.28f * shMask +
                (tone.whites / 100f) * 0.22f * whMask +
                (tone.blacks / 100f) * 0.22f * blMask

            cr = (cr + toneDelta).coerceIn(0f, 1f)
            cg = (cg + toneDelta).coerceIn(0f, 1f)
            cb = (cb + toneDelta).coerceIn(0f, 1f)
        }

        // 5. Vibrance (boosts less-saturated colors while protecting saturated skin/accents)
        if (tone.vibrance != 0f) {
            val maxC = maxOf(cr, maxOf(cg, cb))
            val minC = minOf(cr, minOf(cg, cb))
            val sat = maxC - minC
            val avg = (cr + cg + cb) / 3f
            val vibAmount = (tone.vibrance / 100f) * (1f - sat) * 0.85f
            cr = (cr + (cr - avg) * vibAmount).coerceIn(0f, 1f)
            cg = (cg + (cg - avg) * vibAmount).coerceIn(0f, 1f)
            cb = (cb + (cb - avg) * vibAmount).coerceIn(0f, 1f)
        }

        // 6. Global Saturation
        if (tone.saturation != 0f) {
            val satLuma = 0.2126f * cr + 0.7152f * cg + 0.0722f * cb
            val satFactor = (1f + tone.saturation / 100f).coerceAtLeast(0f)
            cr = (satLuma + (cr - satLuma) * satFactor).coerceIn(0f, 1f)
            cg = (satLuma + (cg - satLuma) * satFactor).coerceIn(0f, 1f)
            cb = (satLuma + (cb - satLuma) * satFactor).coerceIn(0f, 1f)
        }

        outRgb[0] = cr.coerceIn(0f, 1f)
        outRgb[1] = cg.coerceIn(0f, 1f)
        outRgb[2] = cb.coerceIn(0f, 1f)
    }

    /**
     * Mutates [pixels] (packed Android `ARGB_8888` integers) in-place, preserving alpha.
     */
    fun applyToneAndLutToArgbPixels(
        pixels: IntArray,
        tone: XmpToneParams,
        lut: CubeLut3D?,
        lutIntensity: Float,
        pixelCount: Int = pixels.size,
    ) {
        val count = pixelCount.coerceIn(0, pixels.size)
        val clampedTone = tone.clamped()
        val intensity = if (lutIntensity.isFinite()) lutIntensity.coerceIn(0f, 1f) else 0f
        val applyToneFlag = !clampedTone.isIdentity
        val applyLutFlag = lut != null && intensity > EditRecipe.EPSILON
        if (!applyToneFlag && !applyLutFlag) return

        val invIntensity = 1f - intensity
        val toneBuf = FloatArray(3)
        val lutBuf = FloatArray(3)

        for (i in 0 until count) {
            val px = pixels[i]
            val a = px and (0xFF shl 24)
            var r = ((px ushr 16) and 0xFF) / 255f
            var g = ((px ushr 8) and 0xFF) / 255f
            var b = (px and 0xFF) / 255f

            if (applyToneFlag) {
                applyTone(r, g, b, clampedTone, toneBuf)
                r = toneBuf[0]
                g = toneBuf[1]
                b = toneBuf[2]
            }

            if (applyLutFlag && lut != null) {
                sampleTrilinear(lut, r, g, b, lutBuf)
                r = r * invIntensity + lutBuf[0] * intensity
                g = g * invIntensity + lutBuf[1] * intensity
                b = b * invIntensity + lutBuf[2] * intensity
            }

            val ir = (r * 255f).roundToInt().coerceIn(0, 255)
            val ig = (g * 255f).roundToInt().coerceIn(0, 255)
            val ib = (b * 255f).roundToInt().coerceIn(0, 255)
            pixels[i] = a or (ir shl 16) or (ig shl 8) or ib
        }
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
