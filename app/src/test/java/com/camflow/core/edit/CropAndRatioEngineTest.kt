package com.camflow.core.edit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CropAndRatioEngineTest {

    @Test
    fun `computes centered crop rects for all 5 ratios on landscape 6000x4000 and portrait 4000x6000`() {
        val sources = listOf(6000 to 4000, 4000 to 6000)

        for ((srcW, srcH) in sources) {
            for (ratio in CropAspectRatio.entries) {
                val pixelRect = CropAndRatioEngine.resolvePixelCropRect(srcW, srcH, ratio)

                assertTrue(pixelRect.left >= 0 && pixelRect.top >= 0)
                assertTrue(pixelRect.right <= srcW && pixelRect.bottom <= srcH)
                assertTrue(pixelRect.width > 0 && pixelRect.height > 0)

                // Verify centered symmetry (within 1px rounding)
                val rightMargin = srcW - pixelRect.right
                val bottomMargin = srcH - pixelRect.bottom
                assertTrue(kotlin.math.abs(pixelRect.left - rightMargin) <= 1)
                assertTrue(kotlin.math.abs(pixelRect.top - bottomMargin) <= 1)

                if (ratio == CropAspectRatio.ORIGINAL) {
                    assertEquals(srcW, pixelRect.width)
                    assertEquals(srcH, pixelRect.height)
                } else {
                    val expectedAspect = ratio.ratioW!!.toDouble() / ratio.ratioH!!.toDouble()
                    val actualAspect = pixelRect.width.toDouble() / pixelRect.height.toDouble()
                    assertEquals(
                        expectedAspect,
                        actualAspect,
                        1e-3,
                        "Aspect mismatch for $ratio on ${srcW}x$srcH -> $pixelRect",
                    )
                }
            }
        }

        // Exact pixel verification on 6000x4000
        assertEquals(
            PixelCropRect(1400, 0, 3200, 4000),
            CropAndRatioEngine.resolvePixelCropRect(6000, 4000, CropAspectRatio.RATIO_4_5),
        )
        assertEquals(
            PixelCropRect(1000, 0, 4000, 4000),
            CropAndRatioEngine.resolvePixelCropRect(6000, 4000, CropAspectRatio.RATIO_1_1),
        )
        assertEquals(
            PixelCropRect(0, 313, 6000, 3375),
            CropAndRatioEngine.resolvePixelCropRect(6000, 4000, CropAspectRatio.RATIO_16_9),
        )
    }

    @Test
    fun `clamps and normalizes out-of-bounds, inverted, and degenerate custom crop rects`() {
        val outOfBounds = CropAndRatioEngine.validateAndNormalizeCustomRect(
            NormalizedCropRect(left = -0.4f, top = 1.5f, right = 1.2f, bottom = 0.25f),
        )
        assertEquals(0f, outOfBounds.left, 1e-5f)
        assertEquals(0.25f, outOfBounds.top, 1e-5f)
        assertEquals(1f, outOfBounds.right, 1e-5f)
        assertEquals(1f, outOfBounds.bottom, 1e-5f)

        val collapsed = CropAndRatioEngine.validateAndNormalizeCustomRect(
            NormalizedCropRect(left = 0.5f, top = 0.5f, right = 0.5f, bottom = 0.5f),
        )
        assertTrue(collapsed.width >= NormalizedCropRect.MIN_SPAN - 1e-5f)
        assertTrue(collapsed.height >= NormalizedCropRect.MIN_SPAN - 1e-5f)

        val resolved = CropAndRatioEngine.resolvePixelCropRect(
            srcWidth = 2000,
            srcHeight = 1000,
            ratio = CropAspectRatio.ORIGINAL,
            customRect = NormalizedCropRect(left = -1f, top = 0.2f, right = 0.5f, bottom = 2.0f),
        )
        assertEquals(PixelCropRect(0, 200, 1000, 800), resolved)
    }

    @Test
    fun `computeSafeDecodeTargetEdge downsamples 45MP image safely while preserving 2048px crop detail`() {
        // 45MP landscape (8192x5464) with FAST_2048 + 9:16 vertical crop
        val targetEdge = CropAndRatioEngine.computeSafeDecodeTargetEdge(
            srcWidth = 8192,
            srcHeight = 5464,
            resizeMaxEdgePx = 2048,
            ratio = CropAspectRatio.RATIO_9_16,
            hardMaxEdgePx = 4096,
        )

        assertTrue(targetEdge != null)
        // Must allow inSampleSize=2 (4096x2732) so 9:16 crop is 1537x2732 (>= 2048px tall)
        assertTrue(targetEdge!! in 3070..4096, "Expected safe target in 3070..4096, got $targetEdge")

        // Verify simulated BitmapFactory inSampleSize yields >= 2048px on cropped longest edge
        var sample = 1
        while (8192 / (sample * 2) >= targetEdge) {
            sample *= 2
        }
        assertEquals(2, sample)
        val decodedW = 8192 / sample
        val decodedH = 5464 / sample
        val cropped = CropAndRatioEngine.resolvePixelCropRect(decodedW, decodedH, CropAspectRatio.RATIO_9_16)
        assertTrue(maxOf(cropped.width, cropped.height) >= 2048)

        // ORIGINAL resizeProfile still caps 45MP at hardMaxEdgePx = 4096
        assertEquals(
            4096,
            CropAndRatioEngine.computeSafeDecodeTargetEdge(
                srcWidth = 8192,
                srcHeight = 5464,
                resizeMaxEdgePx = null,
                ratio = CropAspectRatio.ORIGINAL,
                hardMaxEdgePx = 4096,
            ),
        )
        // Smaller image under hardMaxEdgePx with ORIGINAL needs no downsampling
        assertNull(
            CropAndRatioEngine.computeSafeDecodeTargetEdge(
                srcWidth = 3000,
                srcHeight = 2000,
                resizeMaxEdgePx = null,
                ratio = CropAspectRatio.ORIGINAL,
                hardMaxEdgePx = 4096,
            ),
        )
    }

    @Test
    fun `EditRecipeCodec round-trips recipes, detects identity, and rejects malformed JSON`() {
        val identity = EditRecipe()
        assertTrue(identity.isIdentity)
        assertEquals(identity, EditRecipeCodec.decode(null).getOrThrow())
        assertEquals(identity, EditRecipeCodec.decode("   ").getOrThrow())

        // LUT with intensity 0f is effectively identity when tone & crop are neutral
        val zeroIntensity = EditRecipe(lutPresetId = 9L, lutIntensity = 0f)
        assertTrue(zeroIntensity.isIdentity)

        val complex = EditRecipe(
            xmpPresetId = 42L,
            tone = XmpToneParams(
                exposure = 0.85f,
                contrast = 16f,
                highlights = -30f,
                shadows = 24f,
                whites = 8f,
                blacks = -12f,
                temperature = 14f,
                tint = -4f,
                vibrance = 19f,
                saturation = -5f,
            ),
            lutPresetId = 7L,
            lutIntensity = 0.75f,
            cropRatio = CropAspectRatio.RATIO_4_5,
            cropRect = NormalizedCropRect(0.1f, 0.05f, 0.9f, 0.95f),
        )
        assertFalse(complex.isIdentity)

        val encoded = EditRecipeCodec.encode(complex)
        val decoded = EditRecipeCodec.decode(encoded).getOrThrow()
        assertEquals(complex, decoded)

        // Tone-only codec round-trip
        val toneJson = EditRecipeCodec.encodeToneParams(complex.tone)
        assertEquals(complex.tone, EditRecipeCodec.decodeToneParams(toneJson).getOrThrow())

        // Corrupt JSON payloads fail cleanly (including malformed \uXXXX sign tricks)
        assertTrue(EditRecipeCodec.decode("{broken").isFailure)
        assertTrue(EditRecipeCodec.decode("""{"cropRatio":"UNKNOWN_RATIO"}""").isFailure)
        assertTrue(EditRecipeCodec.decode("""{"cropRatio":"\u+041ORIGINAL"}""").isFailure)
        assertTrue(EditRecipeCodec.decode("""{"tone":"not-an-object"}""").isFailure)
        assertTrue(EditRecipeCodec.decode("""{} trailing""").isFailure)
    }
}
