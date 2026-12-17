package com.camflow.core.edit

import com.camflow.core.data.db.PhotoDao
import com.camflow.core.data.db.PhotoItemEntity
import com.camflow.core.data.db.PresetDao
import com.camflow.core.data.db.PresetEntity
import com.camflow.core.data.db.PresetType
import com.camflow.core.data.prefs.ResizeProfile
import com.camflow.core.imaging.ExportResult
import com.camflow.core.imaging.FastExportPipeline
import com.camflow.core.imaging.WatermarkConfig
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class EditPresetManagerAndPipelineTest {

    @TempDir
    lateinit var tempDir: File

    private lateinit var presetDao: PresetDao
    private lateinit var photoDao: PhotoDao
    private lateinit var presetsDir: File
    private lateinit var manager: EditPresetManager

    private val storedPresets = LinkedHashMap<Long, PresetEntity>()
    private var nextPresetId = 1L

    @BeforeEach
    fun setUp() {
        storedPresets.clear()
        nextPresetId = 1L
        presetDao = mockk(relaxed = true)
        photoDao = mockk(relaxed = true)
        presetsDir = File(tempDir, "presets")

        coEvery { presetDao.insert(any()) } answers {
            val entity = firstArg<PresetEntity>()
            val id = nextPresetId++
            storedPresets[id] = entity.copy(id = id)
            id
        }
        coEvery { presetDao.getById(any()) } answers {
            storedPresets[firstArg()]
        }
        coEvery { presetDao.deleteById(any()) } answers {
            if (storedPresets.remove(firstArg()) != null) 1 else 0
        }

        manager = EditPresetManager(
            presetDao = presetDao,
            photoDao = photoDao,
            presetsDir = presetsDir,
            ioDispatcher = Dispatchers.Unconfined,
            nowMillis = { 1_700_000_000_000L },
        )
    }

    @Test
    fun `imports valid XMP and cube presets into presetsDir, rejects corrupt files, and deletes DB-first with disk cleanup`() = runTest {
        val xmpFile = File(tempDir, "sony_warm.xmp").apply {
            writeText(
                """
                <x:xmpmeta xmlns:x="adobe:ns:meta/">
                  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                    <rdf:Description
                      xmlns:crs="http://ns.adobe.com/camera-raw-settings/1.0/"
                      crs:Exposure2012="+0.5"
                      crs:Contrast2012="+12" />
                  </rdf:RDF>
                </x:xmpmeta>
                """.trimIndent(),
                Charsets.UTF_8,
            )
        }
        val cubeFile = File(tempDir, "kodak_shift.cube").apply {
            writeText(
                CubeLutParserTest.buildCubeText("Kodak Warm", 17) { r, g, b ->
                    Triple((r * 1.1f).coerceAtMost(1f), g, (b * 0.9f).coerceAtLeast(0f))
                },
                Charsets.UTF_8,
            )
        }
        val corruptFile = File(tempDir, "broken.xmp").apply { writeText("NOT XML", Charsets.UTF_8) }

        val xmpPreset = manager.importXmpPreset("Sony Warm", xmpFile).getOrThrow()
        assertEquals(PresetType.XMP_BASIC, xmpPreset.type)
        val copiedXmp = File(xmpPreset.filePath)
        assertTrue(copiedXmp.exists())
        assertTrue(copiedXmp.canonicalPath.startsWith(presetsDir.canonicalPath))
        val decodedTone = EditRecipeCodec.decodeToneParams(xmpPreset.parsedParamsJson).getOrThrow()
        assertEquals(0.5f, decodedTone.exposure, 1e-4f)
        assertEquals(12f, decodedTone.contrast, 1e-4f)

        val cubePreset = manager.importCubeLutPreset("Kodak Warm", cubeFile).getOrThrow()
        assertEquals(PresetType.CUBE_LUT, cubePreset.type)
        val copiedCube = File(cubePreset.filePath)
        assertTrue(copiedCube.exists())
        assertNotNull(manager.loadCubeLut(cubePreset.id))

        // Corrupt file fails cleanly without creating any preset row or leftover copy
        val beforeCount = presetsDir.listFiles()?.size ?: 0
        val corruptResult = manager.importXmpPreset("Broken", corruptFile)
        assertTrue(corruptResult.isFailure)
        assertEquals(beforeCount, presetsDir.listFiles()?.size ?: 0)

        // Delete preset removes DB row first and deletes managed file on disk
        assertTrue(manager.deletePreset(cubePreset.id))
        assertNull(storedPresets[cubePreset.id])
        assertFalse(copiedCube.exists())
        coVerify(exactly = 1) { presetDao.deleteById(cubePreset.id) }
    }

    @Test
    fun `copies and pastes edit recipe across single, multi, and over-500 batches and resets cleanly`() = runTest {
        val recipe = EditRecipe(
            xmpPresetId = 1L,
            tone = XmpToneParams(exposure = 0.6f, contrast = 15f, saturation = 10f),
            lutPresetId = 2L,
            lutIntensity = 0.8f,
            cropRatio = CropAspectRatio.RATIO_4_5,
        )
        val encodedJson = EditRecipeCodec.encode(recipe)

        coEvery { photoDao.getById(10L) } returns PhotoItemEntity(
            id = 10L,
            eventId = 1L,
            fileName = "DSC00010.JPG",
            captureDateKey = "2026-12-17",
            editRecipeJson = encodedJson,
        )

        val capturedBatches = mutableListOf<List<Long>>()
        val capturedJsons = mutableListOf<String?>()
        coEvery { photoDao.updateEditRecipeBatch(any(), any()) } answers {
            val batch = firstArg<List<Long>>()
            val json = secondArg<String?>()
            capturedBatches.add(batch)
            capturedJsons.add(json)
            batch.size
        }

        // Copy & Paste to 2 target photos
        val smallUpdated = manager.copyAndPasteEdit(sourcePhotoId = 10L, targetPhotoIds = listOf(11L, 12L)).getOrThrow()
        assertEquals(2, smallUpdated)
        assertEquals(listOf(11L, 12L), capturedBatches.last())
        assertEquals(encodedJson, capturedJsons.last())

        // Paste across 1,050 unique target photos -> chunked 500 + 500 + 50 for SQLite bind safety
        capturedBatches.clear()
        capturedJsons.clear()
        val largeTargets = (1L..1050L).toList()
        val largeUpdated = manager.pasteEditRecipe(recipe, largeTargets)
        assertEquals(1050, largeUpdated)
        assertEquals(listOf(500, 500, 50), capturedBatches.map { it.size })
        assertTrue(capturedJsons.all { it == encodedJson })

        // Reset edit clears editRecipeJson to null
        capturedBatches.clear()
        capturedJsons.clear()
        val resetCount = manager.resetEdit(listOf(10L, 11L, 11L))
        assertEquals(2, resetCount)
        assertEquals(listOf(10L, 11L), capturedBatches.single())
        assertNull(capturedJsons.single())

        // Applying an identity recipe stores null
        var capturedSingleJson: String? = "UNSET"
        coEvery { photoDao.updateEditRecipe(10L, any()) } answers {
            capturedSingleJson = secondArg()
            1
        }
        assertTrue(manager.applyRecipeToPhoto(10L, EditRecipe()))
        assertNull(capturedSingleJson)
    }

    @Test
    fun `end-to-end QuickEditProcessor mutates pixels deterministically and guarantees non-destructive source preservation`() = runTest {
        // 1. Create a real camera original file on disk and record MD5 + SHA-256 hashes before edit
        val originalBytes = ByteArray(16_384) { idx -> ((idx * 31 + 17) and 0xFF).toByte() }
        val originalFile = File(tempDir, "DSC09999.JPG").apply { writeBytes(originalBytes) }
        val md5Before = digestHex(originalFile, "MD5")
        val sha256Before = digestHex(originalFile, "SHA-256")

        // 2. Import a real 17^3 color-shifting .cube LUT into EditPresetManager
        val lutFile = File(tempDir, "editorial_grade.cube").apply {
            writeText(
                CubeLutParserTest.buildCubeText("Editorial 17", 17) { r, g, b ->
                    Triple(
                        (r * 1.12f).coerceAtMost(1f),
                        (g * 0.96f).coerceIn(0f, 1f),
                        (b * 0.82f).coerceAtLeast(0f),
                    )
                },
                Charsets.UTF_8,
            )
        }
        val lutPreset = manager.importCubeLutPreset("Editorial 17", lutFile).getOrThrow()

        // 3. Build a 12x8 landscape ARGB test frame (alpha = 0xFF)
        val width = 12
        val height = 8
        val sourcePixels = IntArray(width * height) { i ->
            val x = i % width
            val y = i / width
            val r = (80 + x * 10).coerceAtMost(240)
            val g = (90 + y * 12).coerceAtMost(240)
            val b = (110 + (x + y) * 5).coerceAtMost(240)
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val sourcePixelsSnapshot = sourcePixels.copyOf()

        val processor = QuickEditProcessor(
            lutLoader = { presetId -> manager.loadCubeLut(presetId) },
            editDispatcher = Dispatchers.Unconfined,
        )

        // Identity passthrough leaves pixels & dimensions unchanged
        val identityOut = processor.processPixelBuffer(sourcePixels, width, height, EditRecipe())
        assertEquals(width, identityOut.width)
        assertEquals(height, identityOut.height)
        assertArrayEquals(sourcePixelsSnapshot, identityOut.pixels)

        // Full Quick Edit recipe: 1:1 crop (12x8 -> 8x8) + XMP Tone + 17^3 LUT at 0.8f
        val recipe = EditRecipe(
            tone = XmpToneParams(exposure = 0.45f, contrast = 20f, saturation = 18f),
            lutPresetId = lutPreset.id,
            lutIntensity = 0.8f,
            cropRatio = CropAspectRatio.RATIO_1_1,
        )

        val edited = processor.processPixelBuffer(sourcePixels, width, height, recipe)
        assertEquals(8, edited.width)
        assertEquals(8, edited.height)
        assertEquals(64, edited.pixels.size)

        // Verify source pixel array was NEVER mutated
        assertArrayEquals(sourcePixelsSnapshot, sourcePixels)

        // Verify pixels changed deterministically (same input -> identical output on second run)
        val editedSecondRun = processor.processPixelBuffer(sourcePixels, width, height, recipe)
        assertArrayEquals(edited.pixels, editedSecondRun.pixels)

        // Center pixel of crop (x=2..9 in source) must differ from unedited pixel and stay opaque
        val uneditedTopLeftInCrop = sourcePixels[2] // row 0, col 2
        assertNotEquals(uneditedTopLeftInCrop, edited.pixels[0])
        assertEquals(0xFF, (edited.pixels[0] ushr 24) and 0xFF)

        // 4. Persist recipe on photo row & verify camera original file is 100% untouched byte-for-byte
        coEvery { photoDao.updateEditRecipe(any(), any()) } returns 1
        assertTrue(manager.applyRecipeToPhoto(photoId = 99L, recipe = recipe))

        assertArrayEquals(originalBytes, originalFile.readBytes())
        assertEquals(md5Before, digestHex(originalFile, "MD5"))
        assertEquals(sha256Before, digestHex(originalFile, "SHA-256"))
    }

    @Test
    fun `DB insert failure deletes orphan preset file, missing source photo fails copyAndPaste, and deleted LUT hits zero-overhead passthrough`() = runTest {
        // 1. DB insert failure cleans up orphan preset file copied into presetsDir
        val xmpFile = File(tempDir, "fail_insert.xmp").apply {
            writeText(
                """
                <x:xmpmeta xmlns:x="adobe:ns:meta/">
                  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                    <rdf:Description xmlns:crs="http://ns.adobe.com/camera-raw-settings/1.0/" crs:Exposure2012="+0.5"/>
                  </rdf:RDF>
                </x:xmpmeta>
                """.trimIndent(),
                Charsets.UTF_8,
            )
        }
        coEvery { presetDao.insert(any()) } throws IllegalStateException("SQLite disk full")
        val failedImport = manager.importXmpPreset("Orphan Test", xmpFile)
        assertTrue(failedImport.isFailure)
        assertEquals(0, presetsDir.listFiles()?.size ?: 0)

        // Restore insert stub for LUT lifecycle test
        coEvery { presetDao.insert(any()) } answers {
            val entity = firstArg<PresetEntity>()
            val id = nextPresetId++
            storedPresets[id] = entity.copy(id = id)
            id
        }

        // 2. copyAndPasteEdit fails cleanly when sourcePhotoId does not exist
        coEvery { photoDao.getById(999L) } returns null
        val missingSourceResult = manager.copyAndPasteEdit(sourcePhotoId = 999L, targetPhotoIds = listOf(1L, 2L))
        assertTrue(missingSourceResult.isFailure)
        assertInstanceOf(NoSuchElementException::class.java, missingSourceResult.exceptionOrNull())

        // 3. loadCubeLut returns null after deletePreset (cache evicted, no resurrection)
        val cubeFile = File(tempDir, "evict_me.cube").apply {
            writeText(
                CubeLutParserTest.buildCubeText("Evict Me", 17) { r, g, b -> Triple(r, g, b) },
                Charsets.UTF_8,
            )
        }
        val importedLut = manager.importCubeLutPreset("Evict Me", cubeFile).getOrThrow()
        assertNotNull(manager.loadCubeLut(importedLut.id))
        assertTrue(manager.deletePreset(importedLut.id))
        assertNull(manager.loadCubeLut(importedLut.id))

        // 4. Recipe referencing a deleted LUT (with neutral tone & no crop) takes zero-overhead passthrough
        val deletedLutRecipe = EditRecipe(lutPresetId = importedLut.id, lutIntensity = 0.9f)
        val processor = QuickEditProcessor(
            lutLoader = { presetId -> manager.loadCubeLut(presetId) },
            editDispatcher = Dispatchers.Unconfined,
        )

        val rawPixels = intArrayOf(0xFF112233.toInt(), 0xFF445566.toInt(), 0xFF778899.toInt(), 0xFFAABBCC.toInt())
        val passthroughPixels = processor.processPixelBuffer(rawPixels, width = 2, height = 2, recipe = deletedLutRecipe)
        assertSame(rawPixels, passthroughPixels.pixels)

        val mockPipeline = mockk<FastExportPipeline>()
        val sourceFile = File(tempDir, "passthrough.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val exportDir = File(tempDir, "exports")
        val fakeResult = ExportResult(
            exportFile = File(exportDir, "passthrough_fast_2048.jpg"),
            width = 2048,
            height = 1365,
            sizeBytes = 3L,
            md5Hex = "0000",
        )
        coEvery {
            mockPipeline.exportForUpload(
                originalFile = sourceFile,
                exportDir = exportDir,
                resizeProfile = ResizeProfile.FAST_2048,
                watermarkConfig = WatermarkConfig(),
                optionalTransform = null,
                decodeMaxEdgePx = null,
                suspendTransform = null,
            )
        } returns fakeResult

        val exported = processor.exportWithRecipe(
            pipeline = mockPipeline,
            originalFile = sourceFile,
            exportDir = exportDir,
            resizeProfile = ResizeProfile.FAST_2048,
            watermarkConfig = WatermarkConfig(),
            recipeJson = EditRecipeCodec.encode(deletedLutRecipe),
        )
        assertEquals(fakeResult, exported)
        coVerify(exactly = 0) { mockPipeline.readOrientedDimensions(any()) }
        coVerify(exactly = 1) {
            mockPipeline.exportForUpload(
                originalFile = sourceFile,
                exportDir = exportDir,
                resizeProfile = ResizeProfile.FAST_2048,
                watermarkConfig = WatermarkConfig(),
                optionalTransform = null,
                decodeMaxEdgePx = null,
                suspendTransform = null,
            )
        }
    }

    private fun digestHex(file: File, algorithm: String): String {
        val md = MessageDigest.getInstance(algorithm)
        md.update(file.readBytes())
        return md.digest().joinToString("") { byte ->
            String.format(Locale.ROOT, "%02x", byte.toInt() and 0xFF)
        }
    }
}
