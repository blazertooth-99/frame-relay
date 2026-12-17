package com.camflow.core.edit

import java.io.File
import java.util.Locale
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class CubeLutParserTest {

    @TempDir
    lateinit var tempDir: File

    @Test
    fun `parses valid 17x17x17 identity and color-shifting cube LUT`() {
        val identityText = buildCubeText(
            title = "FrameRelay Identity 17",
            size = 17,
            transform = { r, g, b -> Triple(r, g, b) },
        )
        val parsedIdentity = CubeLutParser.parse(identityText).getOrThrow()
        assertEquals("FrameRelay Identity 17", parsedIdentity.title)
        assertEquals(17, parsedIdentity.size)
        assertEquals(17 * 17 * 17 * 3, parsedIdentity.table.size)

        val out = FloatArray(3)
        CubeLutEvaluator.sampleTrilinear(parsedIdentity, 0.25f, 0.50f, 0.75f, out)
        assertEquals(0.25f, out[0], 1e-4f)
        assertEquals(0.50f, out[1], 1e-4f)
        assertEquals(0.75f, out[2], 1e-4f)

        val warmShiftText = buildCubeText(
            title = "Warm Film 17",
            size = 17,
            transform = { r, g, b ->
                Triple((r * 1.15f).coerceAtMost(1f), g, (b * 0.80f).coerceAtLeast(0f))
            },
        )
        val warmLut = CubeLutParser.parse(warmShiftText).getOrThrow()
        CubeLutEvaluator.sampleTrilinear(warmLut, 0.5f, 0.5f, 0.5f, out)
        assertTrue(out[0] > 0.55f)
        assertEquals(0.5f, out[1], 1e-3f)
        assertTrue(out[2] < 0.42f)
    }

    @Test
    fun `parses valid 33x33x33 cube LUT from file with custom domain and comments`() {
        val text = buildCubeText(
            title = "Cinema 33 Custom Domain",
            size = 33,
            domainMin = floatArrayOf(0.1f, 0.1f, 0.1f),
            domainMax = floatArrayOf(0.9f, 0.9f, 0.9f),
            includeComments = true,
            transform = { r, g, b -> Triple(b, g, r) }, // swap R and B
        )
        val file = File(tempDir, "cinema33.cube").apply { writeText(text, Charsets.UTF_8) }

        val lut = CubeLutParser.parseFile(file).getOrThrow()
        assertEquals("Cinema 33 Custom Domain", lut.title)
        assertEquals(33, lut.size)
        assertArrayEquals(floatArrayOf(0.1f, 0.1f, 0.1f), lut.domainMin, 1e-6f)
        assertArrayEquals(floatArrayOf(0.9f, 0.9f, 0.9f), lut.domainMax, 1e-6f)

        // With domain [0.1, 0.9], input (0.1, 0.5, 0.9) normalizes to (0.0, 0.5, 1.0)
        // Since LUT swaps R and B, output must be (1.0, 0.5, 0.0).
        val out = FloatArray(3)
        CubeLutEvaluator.sampleTrilinear(lut, 0.1f, 0.5f, 0.9f, out)
        assertEquals(1.0f, out[0], 1e-4f)
        assertEquals(0.5f, out[1], 1e-4f)
        assertEquals(0.0f, out[2], 1e-4f)
    }

    @Test
    fun `evaluates deterministic trilinear corners, midpoint, and lutIntensity blending`() {
        // Linear channel-remap LUT: outR = 1 - r, outG = g * 0.5, outB = b
        val lut = CubeLutParser.parse(
            buildCubeText(
                title = "Deterministic InvertR",
                size = 17,
                transform = { r, g, b -> Triple(1f - r, g * 0.5f, b) },
            ),
        ).getOrThrow()

        val out = FloatArray(3)
        // Exact grid corner (r=1, g=0, b=1) -> (0, 0, 1)
        CubeLutEvaluator.sampleTrilinear(lut, 1f, 0f, 1f, out)
        assertEquals(0f, out[0], 1e-5f)
        assertEquals(0f, out[1], 1e-5f)
        assertEquals(1f, out[2], 1e-5f)

        // Exact midpoint between grid nodes (r=1/32, g=3/32, b=5/32)
        val rMid = 1f / 32f
        val gMid = 3f / 32f
        val bMid = 5f / 32f
        CubeLutEvaluator.sampleTrilinear(lut, rMid, gMid, bMid, out)
        assertEquals(1f - rMid, out[0], 1e-4f)
        assertEquals(gMid * 0.5f, out[1], 1e-4f)
        assertEquals(bMid, out[2], 1e-4f)

        // Pixel blend test: ARGB (255, 200, 100, 50) -> LUT maps R=200/255 to 55/255, G=100/255 to 50/255
        val sourcePixel = (0xFF shl 24) or (200 shl 16) or (100 shl 8) or 50

        val intensityZero = intArrayOf(sourcePixel)
        CubeLutEvaluator.applyToneAndLutToArgbPixels(intensityZero, XmpToneParams(), lut, lutIntensity = 0f)
        assertEquals(sourcePixel, intensityZero[0])

        val intensityHalf = intArrayOf(sourcePixel)
        CubeLutEvaluator.applyToneAndLutToArgbPixels(intensityHalf, XmpToneParams(), lut, lutIntensity = 0.5f)
        val rHalf = (intensityHalf[0] ushr 16) and 0xFF
        val gHalf = (intensityHalf[0] ushr 8) and 0xFF
        val bHalf = intensityHalf[0] and 0xFF
        // Expected R ~= (200 + 55) / 2 = 128, G ~= (100 + 50) / 2 = 75, B = 50
        assertTrue(kotlin.math.abs(rHalf - 128) <= 1, "Expected rHalf ~= 128, got $rHalf")
        assertTrue(kotlin.math.abs(gHalf - 75) <= 1, "Expected gHalf ~= 75, got $gHalf")
        assertTrue(kotlin.math.abs(bHalf - 50) <= 1, "Expected bHalf ~= 50, got $bHalf")
        assertEquals(0xFF, (intensityHalf[0] ushr 24) and 0xFF)

        val intensityFull = intArrayOf(sourcePixel)
        CubeLutEvaluator.applyToneAndLutToArgbPixels(intensityFull, XmpToneParams(), lut, lutIntensity = 1.0f)
        val rFull = (intensityFull[0] ushr 16) and 0xFF
        val gFull = (intensityFull[0] ushr 8) and 0xFF
        val bFull = intensityFull[0] and 0xFF
        assertTrue(kotlin.math.abs(rFull - 55) <= 1, "Expected rFull ~= 55, got $rFull")
        assertTrue(kotlin.math.abs(gFull - 50) <= 1, "Expected gFull ~= 50, got $gFull")
        assertTrue(kotlin.math.abs(bFull - 50) <= 1, "Expected bFull ~= 50, got $bFull")
    }

    @Test
    fun `rejects invalid cube files with CubeLutParseException`() {
        val valid17 = buildCubeText("Valid", 17) { r, g, b -> Triple(r, g, b) }
        val lines = valid17.lines()
        val truncated17 = lines.dropLast(2).joinToString("\n")
        val extraRow17 = "$valid17\n0.5 0.5 0.5\n"

        val invalidSamples = listOf(
            // Missing LUT_3D_SIZE
            "TITLE \"No Size\"\n0.0 0.0 0.0\n",
            // Unsupported size 16
            "LUT_3D_SIZE 16\n0.0 0.0 0.0\n",
            // 1D LUT rejected
            "LUT_1D_SIZE 17\n0.0 0.0 0.0\n",
            // Truncated rows
            truncated17,
            // Extra row
            extraRow17,
            // Non-numeric token
            "LUT_3D_SIZE 17\n0.0 abc 0.0\n",
            // NaN token
            "LUT_3D_SIZE 17\nNaN 0.0 0.0\n",
            // Inverted domain (min >= max)
            buildCubeText(
                title = "Bad Domain",
                size = 17,
                domainMin = floatArrayOf(1f, 0f, 0f),
                domainMax = floatArrayOf(0f, 1f, 1f),
            ) { r, g, b -> Triple(r, g, b) },
        )

        for (sample in invalidSamples) {
            val result = CubeLutParser.parse(sample)
            assertTrue(result.isFailure, "Expected parse failure for sample: ${sample.take(60)}")
            assertInstanceOf(CubeLutParseException::class.java, result.exceptionOrNull())
        }
    }

    @Test
    fun `parses cube LUT with inline hash comments on LUT_3D_SIZE and RGB rows`() {
        val raw = buildCubeText("Inline Comments", 17) { r, g, b -> Triple(r, g, b) }
            .replace("LUT_3D_SIZE 17", "LUT_3D_SIZE 17 # 17-cube header comment")
            .replaceFirst("0.000000 0.000000 0.000000", "0.000000 0.000000 0.000000#attached-comment")

        val lut = CubeLutParser.parse(raw).getOrThrow()
        assertEquals(17, lut.size)
        assertEquals("Inline Comments", lut.title)
    }

    companion object {
        fun buildCubeText(
            title: String,
            size: Int,
            domainMin: FloatArray = floatArrayOf(0f, 0f, 0f),
            domainMax: FloatArray = floatArrayOf(1f, 1f, 1f),
            includeComments: Boolean = false,
            transform: (r: Float, g: Float, b: Float) -> Triple<Float, Float, Float>,
        ): String = buildString(size * size * size * 24) {
            if (includeComments) {
                appendLine("# Generated by FrameRelay unit tests")
                appendLine()
            }
            appendLine("""TITLE "$title"""")
            appendLine(
                String.format(
                    Locale.ROOT,
                    "DOMAIN_MIN %.4f %.4f %.4f",
                    domainMin[0],
                    domainMin[1],
                    domainMin[2],
                ),
            )
            appendLine(
                String.format(
                    Locale.ROOT,
                    "DOMAIN_MAX %.4f %.4f %.4f",
                    domainMax[0],
                    domainMax[1],
                    domainMax[2],
                ),
            )
            appendLine("LUT_3D_SIZE $size")
            if (includeComments) {
                appendLine("# RGB rows in Adobe R-fastest order")
            }
            val denom = (size - 1).toFloat()
            for (bIdx in 0 until size) {
                val b = bIdx / denom
                for (gIdx in 0 until size) {
                    val g = gIdx / denom
                    for (rIdx in 0 until size) {
                        val r = rIdx / denom
                        val (or, og, ob) = transform(r, g, b)
                        appendLine(String.format(Locale.ROOT, "%.6f %.6f %.6f", or, og, ob))
                    }
                }
            }
        }
    }
}
