package com.camflow.feature.settings

import com.camflow.core.data.db.EventDao
import com.camflow.core.data.db.EventFolderEntity
import com.camflow.core.data.db.LocalStorageState
import com.camflow.core.data.db.PhotoDao
import com.camflow.core.data.db.PhotoItemEntity
import com.camflow.core.data.db.PresetDao
import com.camflow.core.data.db.PresetEntity
import com.camflow.core.data.db.PresetType
import com.camflow.core.data.db.UploadStatus
import com.camflow.core.data.prefs.AppSettings
import com.camflow.core.data.prefs.DisplayMode
import com.camflow.core.data.prefs.ResizeProfile
import com.camflow.core.data.prefs.SettingsDataStore
import com.camflow.core.data.prefs.WatermarkPosition
import com.camflow.core.data.storage.EventStorageManager
import com.camflow.core.edit.EditPresetManager
import com.camflow.core.theme.AppThemeMode
import com.camflow.core.upload.FifoUploadCoordinator
import com.camflow.core.upload.UploadPoolState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    @TempDir
    lateinit var tempDir: File

    private val testDispatcher = StandardTestDispatcher()

    private lateinit var settingsFlow: MutableStateFlow<AppSettings>
    private lateinit var presetsFlow: MutableStateFlow<List<PresetEntity>>
    private lateinit var lockedEventCountFlow: MutableStateFlow<Int>
    private lateinit var activeQueueCountFlow: MutableStateFlow<Int>
    private lateinit var poolStateFlow: MutableStateFlow<UploadPoolState>

    private val storedPresets = LinkedHashMap<Long, PresetEntity>()
    private var nextPresetId = 1L
    private var clearAndVacuumCalls = 0
    private var storageMutatedCalls = 0

    private lateinit var settingsDataStore: SettingsDataStore
    private lateinit var presetDao: PresetDao
    private lateinit var editPresetManager: EditPresetManager
    private lateinit var storageManager: EventStorageManager
    private lateinit var eventDao: EventDao
    private lateinit var photoDao: PhotoDao
    private lateinit var uploadCoordinator: FifoUploadCoordinator
    private lateinit var viewModel: SettingsViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        storedPresets.clear()
        nextPresetId = 1L
        clearAndVacuumCalls = 0
        storageMutatedCalls = 0

        settingsFlow = MutableStateFlow(AppSettings())
        presetsFlow = MutableStateFlow(emptyList())
        lockedEventCountFlow = MutableStateFlow(0)
        activeQueueCountFlow = MutableStateFlow(0)
        poolStateFlow = MutableStateFlow(UploadPoolState())

        settingsDataStore = mockk(relaxed = true)
        every { settingsDataStore.settingsFlow } returns settingsFlow
        coEvery { settingsDataStore.setThemeMode(any()) } answers {
            settingsFlow.update { it.copy(themeMode = firstArg()) }
        }
        coEvery { settingsDataStore.setResizeProfile(any()) } answers {
            settingsFlow.update { it.copy(resizeProfile = firstArg()) }
        }
        coEvery {
            settingsDataStore.setWatermarkConfig(any(), any(), any(), any(), any())
        } answers {
            settingsFlow.update {
                it.copy(
                    watermarkEnabled = firstArg(),
                    watermarkLogoPath = secondArg(),
                    watermarkPosition = thirdArg(),
                    watermarkOpacity = arg(3),
                    watermarkText = arg(4),
                )
            }
        }
        coEvery { settingsDataStore.setDisplayMode(any()) } answers {
            settingsFlow.update { it.copy(displayMode = firstArg()) }
        }
        coEvery { settingsDataStore.setDisplayPort(any()) } answers {
            settingsFlow.update { it.copy(displayPort = firstArg()) }
        }
        coEvery { settingsDataStore.setDisplayAutoStart(any()) } answers {
            settingsFlow.update { it.copy(displayAutoStart = firstArg()) }
        }
        coEvery { settingsDataStore.setAutoPurgeTrash24h(any()) } answers {
            settingsFlow.update { it.copy(autoPurgeTrash24h = firstArg()) }
        }

        presetDao = mockk(relaxed = true)
        every { presetDao.observeAll() } returns presetsFlow
        coEvery { presetDao.insert(any()) } answers {
            val entity = firstArg<PresetEntity>()
            val id = nextPresetId++
            val saved = entity.copy(id = id)
            storedPresets[id] = saved
            presetsFlow.value = storedPresets.values.toList()
            id
        }
        coEvery { presetDao.getById(any()) } answers { storedPresets[firstArg<Long>()] }
        coEvery { presetDao.deleteById(any()) } answers {
            val removed = storedPresets.remove(firstArg<Long>())
            presetsFlow.value = storedPresets.values.toList()
            if (removed != null) 1 else 0
        }

        eventDao = mockk(relaxed = true)
        every { eventDao.observeLockedEventCount() } returns lockedEventCountFlow
        coEvery { eventDao.countLockedEvents() } answers { lockedEventCountFlow.value }
        coEvery { eventDao.getById(any()) } returns EventFolderEntity(id = 1L, name = "Event", isLocked = false)

        photoDao = mockk(relaxed = true)
        every { photoDao.observeActiveQueueCount() } returns activeQueueCountFlow
        coEvery { photoDao.countActiveQueuePhotos() } answers { activeQueueCountFlow.value }
        coEvery { photoDao.countByUploadStatus(UploadStatus.PENDING) } answers { activeQueueCountFlow.value }
        coEvery { photoDao.countByUploadStatus(UploadStatus.UPLOADING) } returns 0

        editPresetManager = EditPresetManager(
            presetDao = presetDao,
            photoDao = photoDao,
            presetsDir = File(tempDir, "presets"),
            ioDispatcher = testDispatcher,
        )

        storageManager = EventStorageManager(
            photoDao = photoDao,
            eventDao = eventDao,
            ioDispatcher = testDispatcher,
            runClearAndVacuum = { clearAndVacuumCalls++ },
            deletePhysicalFile = { true },
        )

        uploadCoordinator = mockk(relaxed = true)
        every { uploadCoordinator.poolState } returns poolStateFlow
        every { uploadCoordinator.isAutoCleanupSuppressed } returns false

        viewModel = SettingsViewModel(
            settingsDataStore = settingsDataStore,
            editPresetManager = editPresetManager,
            storageManager = storageManager,
            eventDao = eventDao,
            photoDao = photoDao,
            uploadCoordinator = uploadCoordinator,
            ioDispatcher = testDispatcher,
            onStorageMutated = { storageMutatedCalls++ },
        )
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `theme switching persists to SettingsDataStore and updates uiState`() = runTest(testDispatcher) {
        viewModel.setThemeMode(AppThemeMode.OUTDOOR_DAYLIGHT)
        advanceUntilIdle()
        assertEquals(AppThemeMode.OUTDOOR_DAYLIGHT, viewModel.uiState.value.settings.themeMode)

        viewModel.setThemeMode(AppThemeMode.NIGHT_DARKROOM)
        advanceUntilIdle()
        assertEquals(AppThemeMode.NIGHT_DARKROOM, viewModel.uiState.value.settings.themeMode)

        coVerify(exactly = 1) { settingsDataStore.setThemeMode(AppThemeMode.OUTDOOR_DAYLIGHT) }
        coVerify(exactly = 1) { settingsDataStore.setThemeMode(AppThemeMode.NIGHT_DARKROOM) }
    }

    @Test
    fun `export profile watermark display port autoStart and autoPurge24h persist accurately`() =
        runTest(testDispatcher) {
            viewModel.setResizeProfile(ResizeProfile.WEB_1200)
            viewModel.setWatermarkConfig(
                enabled = true,
                logoPath = "/data/files/logo.png",
                position = WatermarkPosition.TOP_LEFT,
                opacity = 0.6f,
                text = "STUDIO A",
            )
            viewModel.setDisplayMode(DisplayMode.HDMI_PRESENTATION)
            viewModel.setDisplayPort(9090)
            viewModel.setDisplayAutoStart(true)
            viewModel.setAutoPurgeTrash24h(false)
            advanceUntilIdle()

            val s = viewModel.uiState.value.settings
            assertEquals(ResizeProfile.WEB_1200, s.resizeProfile)
            assertTrue(s.watermarkEnabled)
            assertEquals("/data/files/logo.png", s.watermarkLogoPath)
            assertEquals(WatermarkPosition.TOP_LEFT, s.watermarkPosition)
            assertEquals(0.6f, s.watermarkOpacity)
            assertEquals("STUDIO A", s.watermarkText)
            assertEquals(DisplayMode.HDMI_PRESENTATION, s.displayMode)
            assertEquals(9090, s.displayPort)
            assertTrue(s.displayAutoStart)
            assertFalse(s.autoPurgeTrash24h)
        }

    @Test
    fun `importing xmp and cube presets delegates to EditPresetManager rejects unsupported and deletes cleanly`() =
        runTest(testDispatcher) {
            val xmpFile = File(tempDir, "warm.xmp").apply {
                writeText(
                    """
                    <x:xmpmeta xmlns:x="adobe:ns:meta/">
                      <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                        <rdf:Description xmlns:crs="http://ns.adobe.com/camera-raw-settings/1.0/" crs:Exposure2012="+0.50" crs:Contrast2012="+12" />
                      </rdf:RDF>
                    </x:xmpmeta>
                    """.trimIndent(),
                )
            }
            val cubeFile = writeIdentityCube17(File(tempDir, "film.cube"))
            val badFile = File(tempDir, "notes.txt").apply { writeText("invalid") }

            viewModel.importPresetFile("Warm", xmpFile)
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.errorMessage)
            assertTrue(viewModel.uiState.value.statusMessage?.contains("Warm") == true)
            assertEquals(1, viewModel.uiState.value.presets.size)
            assertEquals(PresetType.XMP_BASIC, viewModel.uiState.value.presets.first().type)

            viewModel.importPresetFile("Film", cubeFile)
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.errorMessage)
            assertEquals(2, viewModel.uiState.value.presets.size)
            assertEquals(PresetType.CUBE_LUT, viewModel.uiState.value.presets.last().type)

            viewModel.importPresetFile("Bad", badFile, deleteSourceAfterImport = true)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.errorMessage?.contains(".txt") == true)
            assertFalse(badFile.exists())
            assertEquals(2, viewModel.uiState.value.presets.size)

            val firstId = viewModel.uiState.value.presets.first().id
            viewModel.deletePreset(firstId)
            advanceUntilIdle()
            assertEquals(1, viewModel.uiState.value.presets.size)
            assertEquals("Preset dihapus.", viewModel.uiState.value.statusMessage)
        }

    @Test
    fun `cleanUploadedCache converts old uploaded photos to THUMB_ONLY and reports freed size`() =
        runTest(testDispatcher) {
            settingsFlow.update { it.copy(autoCleanKeepLastN = 1) }
            advanceUntilIdle()
            val newest = PhotoItemEntity(
                id = 2L,
                eventId = 1L,
                fileName = "DSC00002.JPG",
                captureDateKey = "2026-12-17",
                localFullPath = "/tmp/DSC00002.JPG",
                fullFileSizeBytes = 10_485_760L,
                uploadStatus = UploadStatus.UPLOADED,
                localState = LocalStorageState.LOCAL_FULL,
                createdAtMillis = 200L,
            )
            val older = newest.copy(
                id = 1L,
                fileName = "DSC00001.JPG",
                localFullPath = "/tmp/DSC00001.JPG",
                fullFileSizeBytes = 52_428_800L, // 50.0 MB
                createdAtMillis = 100L,
            )
            coEvery { photoDao.getUploadedLocalFullNewestFirst() } returns listOf(newest, older)
            coEvery { photoDao.convertToThumbOnly(1L) } returns 1

            viewModel.cleanUploadedCache()
            advanceUntilIdle()

            coVerify(exactly = 1) { photoDao.convertToThumbOnly(1L) }
            coVerify(exactly = 0) { photoDao.convertToThumbOnly(2L) }
            assertEquals(1, storageMutatedCalls)
            assertNull(viewModel.uiState.value.errorMessage)
            assertTrue(viewModel.uiState.value.statusMessage?.contains("50.0 MB") == true)
        }

    @Test
    fun `resetAndVacuumDatabase blocks on locked events or active queue and succeeds when clear`() =
        runTest(testDispatcher) {
            // 1. Blocked by locked event
            lockedEventCountFlow.value = 1
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.canResetDatabase)

            viewModel.resetAndVacuumDatabase()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.errorMessage?.contains("event terkunci") == true)
            assertEquals(0, clearAndVacuumCalls)

            // 2. Blocked by active queue
            lockedEventCountFlow.value = 0
            activeQueueCountFlow.value = 2
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.canResetDatabase)

            viewModel.resetAndVacuumDatabase()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.errorMessage?.contains("antrean upload aktif") == true)
            assertEquals(0, clearAndVacuumCalls)

            // 3. Succeeds when both clear
            activeQueueCountFlow.value = 0
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.canResetDatabase)

            viewModel.resetAndVacuumDatabase()
            advanceUntilIdle()
            assertEquals(1, clearAndVacuumCalls)
            assertEquals(1, storageMutatedCalls)
            assertNull(viewModel.uiState.value.errorMessage)
            assertTrue(viewModel.uiState.value.statusMessage?.contains("VACUUM") == true)

            viewModel.reportError("SAF read failed")
            advanceUntilIdle()
            assertEquals("SAF read failed", viewModel.uiState.value.errorMessage)
        }

    private fun writeIdentityCube17(target: File): File {
        target.bufferedWriter().use { writer ->
            writer.write("TITLE \"Film\"\n")
            writer.write("LUT_3D_SIZE 17\n")
            for (b in 0 until 17) {
                for (g in 0 until 17) {
                    for (r in 0 until 17) {
                        writer.write(
                            String.format(
                                Locale.US,
                                "%.6f %.6f %.6f\n",
                                r / 16.0,
                                g / 16.0,
                                b / 16.0,
                            ),
                        )
                    }
                }
            }
        }
        return target
    }
}
