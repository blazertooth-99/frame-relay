package com.camflow.core.imaging

import com.camflow.core.data.prefs.ResizeProfile
import com.camflow.core.data.prefs.WatermarkPosition
import com.camflow.core.hardware.ExifDateExtractor
import com.camflow.core.hardware.ExtractedExif
import java.io.File
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ExportMathAndQrTest {

    @Test
    fun `ExifDateExtractor parses valid DateTimeOriginal and falls back on blank or corrupt input`() {
        val fallbackMillis = Instant.parse("2026-11-05T10:15:30Z").toEpochMilli()

        assertEquals(
            "2026-12-17",
            ExifDateExtractor.parseExifDateToKey("2026:12:17 15:43:06", fallbackMillis, ZoneOffset.UTC),
        )
        assertEquals(
            "2026-12-17",
            ExifDateExtractor.parseExifDateToKey("2026:12:17 15:43:06\n", fallbackMillis, ZoneOffset.UTC),
        )
        assertEquals(
            "2026-12-17",
            ExifDateExtractor.parseExifDateToKey("  2026:12:17 15:43:06\r\n", fallbackMillis, ZoneOffset.UTC),
        )
        assertEquals(
            "2026-11-05",
            ExifDateExtractor.parseExifDateToKey(null, fallbackMillis, ZoneOffset.UTC),
        )
        assertEquals(
            "2026-11-05",
            ExifDateExtractor.parseExifDateToKey("   ", fallbackMillis, ZoneOffset.UTC),
        )
        assertEquals(
            "2026-11-05",
            ExifDateExtractor.parseExifDateToKey("0000:00:00 00:00:00", fallbackMillis, ZoneOffset.UTC),
        )
        assertEquals(
            "2026-11-05",
            ExifDateExtractor.parseExifDateToKey("2026:13:99 12:00:00", fallbackMillis, ZoneOffset.UTC),
        )
        assertEquals(
            "2026-11-05",
            ExifDateExtractor.parseExifDateToKey("CORRUPT_EXIF", fallbackMillis, ZoneOffset.UTC),
        )
    }

    @Test
    fun `ExtractedExif toJson properly escapes special characters`() {
        val exif = ExtractedExif(
            captureDateKey = "2026-12-17",
            dateTimeOriginal = "2026:12:17 15:43:06",
            shutterSpeed = "1/500s",
            aperture = "f/2.8",
            iso = "800",
            focalLength = "85mm",
            cameraModel = "Sony \"A7IV\" \\ Test\nLine",
            orientation = 6,
        )

        val json = exif.toJson()
        assertTrue(json.startsWith("{") && json.endsWith("}"))
        assertTrue(json.contains("\"captureDateKey\":\"2026-12-17\""))
        assertTrue(json.contains("\"cameraModel\":\"Sony \\\"A7IV\\\" \\\\ Test\\nLine\""))
        assertTrue(json.contains("\"orientation\":6"))
    }

    @Test
    fun `computeTargetDimensions handles FAST_2048 landscape, portrait, no upscale, WEB_1200, and ORIGINAL`() {
        assertEquals(
            IntSize(2048, 1365),
            ImageMath.computeTargetDimensions(6000, 4000, ResizeProfile.FAST_2048.maxEdgePx),
        )
        assertEquals(
            IntSize(1365, 2048),
            ImageMath.computeTargetDimensions(4000, 6000, ResizeProfile.FAST_2048.maxEdgePx),
        )
        assertEquals(
            IntSize(1200, 800),
            ImageMath.computeTargetDimensions(1200, 800, ResizeProfile.FAST_2048.maxEdgePx),
            "Must never upscale images smaller than maxEdgePx",
        )
        assertEquals(
            IntSize(1200, 800),
            ImageMath.computeTargetDimensions(6000, 4000, ResizeProfile.WEB_1200.maxEdgePx),
        )
        assertEquals(
            IntSize(6000, 4000),
            ImageMath.computeTargetDimensions(6000, 4000, ResizeProfile.ORIGINAL.maxEdgePx),
        )
    }

    @Test
    fun `computeWatermarkRect keeps watermark inside bounds with margin for all 5 positions`() {
        val imageW = 2048
        val imageH = 1365
        val margin = minOf(imageW, imageH) * 0.04f

        val rects = WatermarkPosition.entries.associateWith { pos ->
            ImageMath.computeWatermarkRect(
                imageW = imageW,
                imageH = imageH,
                wmW = 600,
                wmH = 200,
                position = pos,
                scaleFraction = 0.18f,
                marginFraction = 0.04f,
            )
        }

        for ((pos, r) in rects) {
            assertTrue(r.left >= margin - 0.5f, "$pos left=${r.left} violated margin=$margin")
            assertTrue(r.top >= margin - 0.5f, "$pos top=${r.top} violated margin=$margin")
            assertTrue(r.right <= imageW - margin + 0.5f, "$pos right=${r.right} exceeded bound")
            assertTrue(r.bottom <= imageH - margin + 0.5f, "$pos bottom=${r.bottom} exceeded bound")
            assertTrue(r.right > r.left && r.bottom > r.top, "$pos rect must have positive area")
        }

        // Verify relative corner / center alignment
        val topLeft = rects.getValue(WatermarkPosition.TOP_LEFT)
        val topRight = rects.getValue(WatermarkPosition.TOP_RIGHT)
        val bottomLeft = rects.getValue(WatermarkPosition.BOTTOM_LEFT)
        val bottomRight = rects.getValue(WatermarkPosition.BOTTOM_RIGHT)
        val bottomCenter = rects.getValue(WatermarkPosition.BOTTOM_CENTER)

        assertTrue(topLeft.left < topRight.left)
        assertEquals(topLeft.top, topRight.top, 0.5f)
        assertTrue(bottomLeft.top > topLeft.bottom)
        assertEquals(bottomLeft.top, bottomRight.top, 0.5f)
        assertEquals(imageW / 2f, (bottomCenter.left + bottomCenter.right) / 2f, 0.5f)
    }

    @Test
    fun `QrGenerator encodeMatrix generates valid square matrix with white quiet zone and rejects invalid input`() {
        val url = "https://drive.google.com/file/d/1AbCdEfGhIjKlMnOpQrStUvWxYz/view?usp=sharing"
        val matrix = QrGenerator.encodeMatrix(content = url, sizePx = 256, quietZoneModules = 2)

        assertEquals(256, matrix.size)
        assertEquals(256 * 256, matrix.modules.size)
        // Pure white quiet-zone border at corners
        assertFalse(matrix.get(0, 0), "Top-left quiet zone module must be white (false)")
        assertFalse(matrix.get(matrix.size - 1, 0), "Top-right quiet zone module must be white")
        assertFalse(matrix.get(0, matrix.size - 1), "Bottom-left quiet zone module must be white")
        assertFalse(matrix.get(matrix.size - 1, matrix.size - 1), "Bottom-right quiet zone module must be white")
        assertTrue(matrix.modules.any { it }, "QR matrix must contain dark foreground modules")

        // Locked SKILL.md Section 4 color constants
        assertEquals(0xFFFFFFFF.toInt(), QrGenerator.QR_BACKGROUND_ARGB)
        assertEquals(0xFF09090B.toInt(), QrGenerator.QR_FOREGROUND_ARGB)

        assertThrows(IllegalArgumentException::class.java) {
            QrGenerator.encodeMatrix(content = "   ", sizePx = 256)
        }
        assertThrows(IllegalArgumentException::class.java) {
            QrGenerator.encodeMatrix(content = url, sizePx = 0)
        }
    }

    @Test
    fun `FastExportPipeline computeMd5Hex computes standard 32-char lowercase digest`(
        @TempDir tempDir: Path,
    ) {
        val sample = File(tempDir.toFile(), "hello.bin").apply {
            writeBytes("camflow-ptp".toByteArray(Charsets.UTF_8))
        }
        val md5 = FastExportPipeline.computeMd5Hex(sample)
        assertEquals(32, md5.length)
        assertEquals(md5.lowercase(), md5)
        assertEquals("d068c8231963f99e66fa7627e28e6a38", md5)
    }
}
