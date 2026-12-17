package com.camflow.feature.preview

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
import com.camflow.core.data.prefs.SettingsDataStore
import com.camflow.core.display.DisplayStateBroadcaster
import com.camflow.core.display.DisplaySyncMode
import com.camflow.core.edit.CropAspectRatio
import com.camflow.core.edit.EditPresetManager
import com.camflow.core.edit.EditRecipe
import com.camflow.core.edit.EditRecipeClipboard
import com.camflow.core.edit.EditRecipeCodec
import com.camflow.core.edit.QuickEditProcessor
import com.camflow.core.edit.XmpToneParams
import com.camflow.core.hardware.DeviceTelemetry
import com.camflow.core.hardware.DeviceTelemetryMonitor
import com.camflow.core.upload.DriveAuthManager
import com.camflow.core.upload.DriveAuthState
import com.camflow.core.upload.FifoUploadCoordinator
import com.camflow.core.upload.GoogleAccountProfile
import com.camflow.core.upload.UploadPoolError
import com.camflow.core.upload.UploadPoolState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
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
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

@OptIn(ExperimentalCoroutinesApi::class)
class LivePreviewViewModelTest {

    @TempDir
    lateinit var tempDir: File

    private val testDispatcher = StandardTestDispatcher()
    private var fakeNowMillis = 1_766_000_000_000L

    private lateinit var settingsFlow: MutableStateFlow<AppSettings>
    private lateinit var eventsFlow: MutableStateFlow<List<EventFolderEntity>>
    private lateinit var photosFlow: MutableStateFlow<List<PhotoItemEntity>>
    private lateinit var presetsFlow: MutableStateFlow<List<PresetEntity>>
    private lateinit var authStateFlow: MutableStateFlow<DriveAuthState>
    private lateinit var telemetryFlow: MutableStateFlow<DeviceTelemetry>
    private lateinit var poolStateFlow: MutableStateFlow<UploadPoolState>

    private val storedPhotos = LinkedHashMap<Long, PhotoItemEntity>()
    private val storedEvents = LinkedHashMap<Long, EventFolderEntity>()

    private lateinit var settingsDataStore: SettingsDataStore
    private lateinit var eventDao: EventDao
    private lateinit var photoDao: PhotoDao
    private lateinit var presetDao: PresetDao
    private lateinit var editPresetManager: EditPresetManager
    private lateinit var quickEditProcessor: QuickEditProcessor
    private lateinit var editRecipeClipboard: EditRecipeClipboard
    private lateinit var displayBroadcaster: DisplayStateBroadcaster
    private lateinit var uploadCoordinator: FifoUploadCoordinator
    private lateinit var driveAuthManager: DriveAuthManager
    private lateinit var deviceTelemetryMonitor: DeviceTelemetryMonitor
    private lateinit var viewModel: LivePreviewViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        fakeNowMillis = 1_766_000_000_000L
        storedPhotos.clear()
        storedEvents.clear()

        val defaultEvent = EventFolderEntity(id = 1L, name = "Gala_2026", isLocked = false)
        storedEvents[1L] = defaultEvent

        settingsFlow = MutableStateFlow(AppSettings(activeEventId = 1L, offlineTetherMode = false))
        eventsFlow = MutableStateFlow(listOf(defaultEvent))
        photosFlow = MutableStateFlow(emptyList())
        presetsFlow = MutableStateFlow(emptyList())
        authStateFlow = MutableStateFlow(
            DriveAuthState.SignedIn(GoogleAccountProfile(email = "studio@framerelay.app")),
        )
        telemetryFlow = MutableStateFlow(DeviceTelemetry())
        poolStateFlow = MutableStateFlow(UploadPoolState())

        settingsDataStore = mockk(relaxed = true)
        every { settingsDataStore.settingsFlow } returns settingsFlow

        eventDao = mockk(relaxed = true)
        every { eventDao.observeAll() } returns eventsFlow
        coEvery { eventDao.getById(any()) } answers { storedEvents[firstArg<Long>()] }

        photoDao = mockk(relaxed = true)
        every { photoDao.observeByEventNewestFirst(any()) } returns photosFlow
        coEvery { photoDao.getById(any()) } answers { storedPhotos[firstArg<Long>()] }
        coEvery { photoDao.updateStarred(any(), any()) } answers {
            val id = firstArg<Long>()
            val starred = secondArg<Boolean>()
            val existing = storedPhotos[id] ?: return@answers 0
            storedPhotos[id] = existing.copy(isStarred = starred)
            emitActivePhotos()
            1
        }
        coEvery { photoDao.enqueueForUpload(any()) } answers {
            val id = firstArg<Long>()
            val existing = storedPhotos[id] ?: return@answers 0
            if (existing.uploadStatus in setOf(UploadStatus.UNREVIEWED, UploadStatus.FAILED, UploadStatus.REJECTED) &&
                existing.localState !in setOf(LocalStorageState.LOCAL_TRASH, LocalStorageState.THUMB_ONLY)
            ) {
                storedPhotos[id] = existing.copy(uploadStatus = UploadStatus.PENDING, lastError = null)
                emitActivePhotos()
                1
            } else {
                0
            }
        }
        coEvery { photoDao.rejectAndMoveToTrash(any(), any()) } answers {
            val id = firstArg<Long>()
            val trashedAt = secondArg<Long>()
            val existing = storedPhotos[id] ?: return@answers 0
            if (existing.uploadStatus != UploadStatus.UPLOADING &&
                existing.localState == LocalStorageState.LOCAL_FULL
            ) {
                val nextStatus = if (existing.uploadStatus == UploadStatus.UPLOADED) {
                    UploadStatus.UPLOADED
                } else {
                    UploadStatus.REJECTED
                }
                storedPhotos[id] = existing.copy(
                    uploadStatus = nextStatus,
                    localState = LocalStorageState.LOCAL_TRASH,
                    trashedAtMillis = trashedAt,
                )
                emitActivePhotos()
                1
            } else {
                0
            }
        }
        coEvery { photoDao.updateEditRecipe(any(), any()) } answers {
            val id = firstArg<Long>()
            val json = secondArg<String?>()
            val existing = storedPhotos[id] ?: return@answers 0
            storedPhotos[id] = existing.copy(editRecipeJson = json)
            emitActivePhotos()
            1
        }
        coEvery { photoDao.updateEditRecipeBatch(any(), any()) } answers {
            val ids = firstArg<List<Long>>()
            val json = secondArg<String?>()
            var count = 0
            for (id in ids) {
                val existing = storedPhotos[id] ?: continue
                storedPhotos[id] = existing.copy(editRecipeJson = json)
                count++
            }
            emitActivePhotos()
            count
        }

        presetDao = mockk(relaxed = true)
        every { presetDao.observeAll() } returns presetsFlow

        editPresetManager = EditPresetManager(
            presetDao = presetDao,
            photoDao = photoDao,
            presetsDir = File(tempDir, "presets"),
            ioDispatcher = testDispatcher,
            nowMillis = { fakeNowMillis },
        )
        quickEditProcessor = QuickEditProcessor(
            lutLoader = { presetId -> editPresetManager.loadCubeLut(presetId) },
            editDispatcher = testDispatcher,
        )
        editRecipeClipboard = EditRecipeClipboard()
        displayBroadcaster = DisplayStateBroadcaster(nowMillis = { fakeNowMillis })
        uploadCoordinator = mockk(relaxed = true)
        every { uploadCoordinator.poolState } returns poolStateFlow
        driveAuthManager = mockk(relaxed = true)
        every { driveAuthManager.authState } returns authStateFlow
        deviceTelemetryMonitor = mockk(relaxed = true)
        every { deviceTelemetryMonitor.telemetry } returns telemetryFlow

        viewModel = LivePreviewViewModel(
            settingsDataStore = settingsDataStore,
            eventDao = eventDao,
            photoDao = photoDao,
            editPresetManager = editPresetManager,
            quickEditProcessor = quickEditProcessor,
            editRecipeClipboard = editRecipeClipboard,
            displayBroadcaster = displayBroadcaster,
            uploadCoordinator = uploadCoordinator,
            driveAuthManager = driveAuthManager,
            deviceTelemetryMonitor = deviceTelemetryMonitor,
            ioDispatcher = testDispatcher,
            nowMillis = { fakeNowMillis },
        )
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `filmstrip auto-advance ON jumps to newest photo and OFF keeps current selection while incrementing unreviewedCount`() =
        runTest(testDispatcher) {
            seedPhotos(
                samplePhoto(id = 1L, status = UploadStatus.UNREVIEWED, createdAt = 100L),
            )
            advanceUntilIdle()
            assertEquals(1L, viewModel.uiState.value.selectedPhoto?.id)
            assertEquals(1, viewModel.uiState.value.unreviewedCount)

            // Auto-Advance ON (default) -> jumps to newly arrived shot #2
            seedPhotos(
                samplePhoto(id = 2L, status = UploadStatus.UNREVIEWED, createdAt = 200L),
            )
            advanceUntilIdle()
            assertEquals(2L, viewModel.uiState.value.selectedPhoto?.id)
            assertEquals(2, viewModel.uiState.value.unreviewedCount)

            // Turn Auto-Advance OFF -> shot #3 prepends to filmstrip without displacing selection #2
            viewModel.setAutoAdvance(false)
            advanceUntilIdle()
            seedPhotos(
                samplePhoto(id = 3L, status = UploadStatus.UNREVIEWED, createdAt = 300L),
            )
            advanceUntilIdle()

            assertEquals(2L, viewModel.uiState.value.selectedPhoto?.id)
            assertEquals(listOf(3L, 2L, 1L), viewModel.uiState.value.filmstripPhotos.map { it.id })
            assertEquals(3, viewModel.uiState.value.unreviewedCount)
        }

    @Test
    fun `toggleStar updates Room and notifies DisplayStateBroadcaster in STARRED_ONLY mode`() =
        runTest(testDispatcher) {
            displayBroadcaster.setSyncMode(DisplaySyncMode.STARRED_ONLY)
            seedPhotos(
                samplePhoto(id = 10L, status = UploadStatus.PENDING, isStarred = false, createdAt = 100L),
            )
            advanceUntilIdle()
            assertNull(displayBroadcaster.state.value.photo)

            viewModel.toggleStar(10L)
            advanceUntilIdle()

            assertTrue(storedPhotos[10L]?.isStarred == true)
            assertEquals(10L, displayBroadcaster.state.value.photo?.photoId)
            assertTrue(displayBroadcaster.state.value.photo?.isStarred == true)
            coVerify(exactly = 1) { photoDao.updateStarred(10L, true) }
        }

    @Test
    fun `rejectAndCancelQueue trashes PENDING clears TV display and refuses UPLOADING KEPT_PINNED and locked events`() =
        runTest(testDispatcher) {
            val pending = samplePhoto(id = 1L, status = UploadStatus.PENDING, localState = LocalStorageState.LOCAL_FULL, createdAt = 400L)
            val uploading = samplePhoto(id = 2L, status = UploadStatus.UPLOADING, localState = LocalStorageState.LOCAL_FULL, createdAt = 300L)
            val pinned = samplePhoto(id = 3L, status = UploadStatus.UPLOADED, localState = LocalStorageState.KEPT_PINNED, createdAt = 200L)
            val lockedEvent = EventFolderEntity(id = 2L, name = "LockedEvent", isLocked = true)
            storedEvents[2L] = lockedEvent
            val inLockedEvent = samplePhoto(id = 4L, eventId = 2L, status = UploadStatus.PENDING, createdAt = 100L)

            seedPhotos(pending, uploading, pinned, inLockedEvent)
            displayBroadcaster.pushPhotoToDisplay(pending)
            advanceUntilIdle()
            assertEquals(1L, displayBroadcaster.state.value.photo?.photoId)

            // 1. Eligible PENDING photo is rejected + trashed + cleared from TV display
            viewModel.rejectAndCancelQueue(1L)
            advanceUntilIdle()
            assertEquals(UploadStatus.REJECTED, storedPhotos[1L]?.uploadStatus)
            assertEquals(LocalStorageState.LOCAL_TRASH, storedPhotos[1L]?.localState)
            assertEquals(fakeNowMillis, storedPhotos[1L]?.trashedAtMillis)
            assertNull(displayBroadcaster.state.value.photo)

            // 2. UPLOADING photo is refused
            viewModel.rejectAndCancelQueue(2L)
            advanceUntilIdle()
            assertEquals(UploadStatus.UPLOADING, storedPhotos[2L]?.uploadStatus)
            assertTrue(viewModel.uiState.value.snackbarMessage?.contains("sedang diunggah") == true)

            // 3. KEPT_PINNED photo is refused
            viewModel.rejectAndCancelQueue(3L)
            advanceUntilIdle()
            assertEquals(LocalStorageState.KEPT_PINNED, storedPhotos[3L]?.localState)
            assertTrue(viewModel.uiState.value.snackbarMessage?.contains("Keep/Pin") == true)

            // 4. Locked event photo is refused
            viewModel.rejectAndCancelQueue(4L)
            advanceUntilIdle()
            assertEquals(LocalStorageState.LOCAL_FULL, storedPhotos[4L]?.localState)
            assertTrue(viewModel.uiState.value.snackbarMessage?.contains("terkunci") == true)
        }

    @Test
    fun `pushToTv pushes directly to DisplayStateBroadcaster and uploadNow enqueues and kicks FifoUploadCoordinator`() =
        runTest(testDispatcher) {
            displayBroadcaster.setSyncMode(DisplaySyncMode.MANUAL_ONLY)
            seedPhotos(
                samplePhoto(id = 20L, status = UploadStatus.UNREVIEWED, createdAt = 100L),
            )
            advanceUntilIdle()

            viewModel.pushToTv(20L)
            advanceUntilIdle()
            assertEquals(20L, displayBroadcaster.state.value.photo?.photoId)

            viewModel.uploadNow(20L)
            advanceUntilIdle()
            assertEquals(UploadStatus.PENDING, storedPhotos[20L]?.uploadStatus)
            coVerify(exactly = 1) { photoDao.enqueueForUpload(20L) }
            verify(exactly = 1) { uploadCoordinator.kick() }
        }

    @Test
    fun `quick editor applies xmp preset cube lut crop saves copies pastes and resets via real EditPresetManager`() =
        runTest(testDispatcher) {
            val xmpTone = XmpToneParams(exposure = 0.75f, contrast = 18f, saturation = 10f)
            val xmpPreset = PresetEntity(
                id = 51L,
                name = "Warm Editorial",
                type = PresetType.XMP_BASIC,
                filePath = "/tmp/warm.xmp",
                parsedParamsJson = EditRecipeCodec.encodeToneParams(xmpTone),
            )
            val lutPreset = PresetEntity(
                id = 52L,
                name = "Film 2383",
                type = PresetType.CUBE_LUT,
                filePath = "/tmp/film.cube",
            )
            presetsFlow.value = listOf(xmpPreset, lutPreset)
            seedPhotos(
                samplePhoto(id = 1L, status = UploadStatus.UNREVIEWED, createdAt = 200L),
                samplePhoto(id = 2L, status = UploadStatus.UNREVIEWED, createdAt = 100L),
            )
            advanceUntilIdle()

            viewModel.openEditor()
            viewModel.applyXmpPreset(xmpPreset)
            viewModel.selectCubeLut(52L)
            viewModel.updateLutIntensity(0.65f)
            viewModel.updateTone { it.copy(shadows = 25f) }
            viewModel.selectCropRatio(CropAspectRatio.RATIO_4_5)
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.hasUnsavedEdit)
            val draft = viewModel.uiState.value.draftRecipe
            assertEquals(51L, draft.xmpPresetId)
            assertEquals(52L, draft.lutPresetId)
            assertEquals(0.65f, draft.lutIntensity)
            assertEquals(25f, draft.tone.shadows)
            assertEquals(CropAspectRatio.RATIO_4_5, draft.cropRatio)

            // Save edit to photo #1
            viewModel.saveDraftEdit()
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.hasUnsavedEdit)
            assertNotNull(storedPhotos[1L]?.editRecipeJson)

            // Copy edit from photo #1 -> switch to photo #2 -> Paste edit
            viewModel.copyEdit()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.hasCopiedRecipe)

            viewModel.selectPhoto(2L)
            advanceUntilIdle()
            viewModel.pasteEdit()
            advanceUntilIdle()

            val pastedDecoded = EditRecipeCodec.decode(storedPhotos[2L]?.editRecipeJson).getOrThrow()
            assertEquals(draft.normalized(), pastedDecoded)

            // Reset edit on photo #2
            viewModel.resetEdit()
            advanceUntilIdle()
            assertNull(storedPhotos[2L]?.editRecipeJson)
            assertEquals(EditRecipe(), viewModel.uiState.value.draftRecipe)
        }

    @Test
    fun `qrDisplayState enforces Offline HiddenOffline online PENDING Preparing and online UPLOADED Ready`() =
        runTest(testDispatcher) {
            seedPhotos(
                samplePhoto(
                    id = 30L,
                    status = UploadStatus.PENDING,
                    driveFileUrl = null,
                    createdAt = 100L,
                ),
            )
            advanceUntilIdle()
            assertEquals(PreviewQrState.Preparing, viewModel.uiState.value.qrDisplayState)

            // Transition photo to UPLOADED with Drive URL -> Ready
            storedPhotos[30L] = storedPhotos[30L]!!.copy(
                uploadStatus = UploadStatus.UPLOADED,
                driveFileUrl = "https://drive.google.com/file/d/abc30/view",
            )
            emitActivePhotos()
            advanceUntilIdle()
            assertEquals(
                PreviewQrState.Ready(
                    url = "https://drive.google.com/file/d/abc30/view",
                    fileName = "DSC00030.JPG",
                ),
                viewModel.uiState.value.qrDisplayState,
            )

            // Switch to Offline Tether Mode -> HiddenOffline immediately
            settingsFlow.update { it.copy(offlineTetherMode = true) }
            advanceUntilIdle()
            assertEquals(PreviewQrState.HiddenOffline, viewModel.uiState.value.qrDisplayState)
        }

    @Test
    fun `rejectAndCancelQueue refuses THUMB_ONLY and preserves UPLOADED status when trashing uploaded photo`() =
        runTest(testDispatcher) {
            val thumbOnly = samplePhoto(
                id = 60L,
                status = UploadStatus.UPLOADED,
                localState = LocalStorageState.THUMB_ONLY,
                driveFileUrl = "https://drive.google.com/file/d/60/view",
                createdAt = 300L,
            )
            val uploadedFull = samplePhoto(
                id = 61L,
                status = UploadStatus.UPLOADED,
                localState = LocalStorageState.LOCAL_FULL,
                driveFileUrl = "https://drive.google.com/file/d/61/view",
                createdAt = 200L,
            )
            seedPhotos(thumbOnly, uploadedFull)
            displayBroadcaster.pushPhotoToDisplay(uploadedFull)
            advanceUntilIdle()

            // THUMB_ONLY is refused
            viewModel.rejectAndCancelQueue(60L)
            advanceUntilIdle()
            assertEquals(LocalStorageState.THUMB_ONLY, storedPhotos[60L]?.localState)
            assertTrue(viewModel.uiState.value.snackbarMessage?.contains("Thumb-Only") == true)
            coVerify(exactly = 0) { photoDao.rejectAndMoveToTrash(60L, any()) }

            // UPLOADED + LOCAL_FULL moves to LOCAL_TRASH while preserving UploadStatus.UPLOADED & clearing TV
            viewModel.rejectAndCancelQueue(61L)
            advanceUntilIdle()
            assertEquals(LocalStorageState.LOCAL_TRASH, storedPhotos[61L]?.localState)
            assertEquals(UploadStatus.UPLOADED, storedPhotos[61L]?.uploadStatus)
            assertEquals("https://drive.google.com/file/d/61/view", storedPhotos[61L]?.driveFileUrl)
            assertNull(displayBroadcaster.state.value.photo)
        }

    @Test
    fun `uploadNow resumes paused coordinator in Manual mode and respects AuthExpired and DriveQuotaFull blocks`() =
        runTest(testDispatcher) {
            seedPhotos(
                samplePhoto(id = 70L, status = UploadStatus.UNREVIEWED, createdAt = 300L),
                samplePhoto(id = 71L, status = UploadStatus.UNREVIEWED, createdAt = 200L),
                samplePhoto(id = 72L, status = UploadStatus.UNREVIEWED, createdAt = 100L),
            )
            advanceUntilIdle()

            // 1. Paused Manual mode (poolError == None) -> calls resume() so Upload Now does not deadlock
            poolStateFlow.value = UploadPoolState(isPaused = true, poolError = UploadPoolError.None)
            viewModel.uploadNow(70L)
            advanceUntilIdle()
            assertEquals(UploadStatus.PENDING, storedPhotos[70L]?.uploadStatus)
            verify(exactly = 1) { uploadCoordinator.resume() }

            // 2. AuthExpired -> enqueues PENDING but does NOT resume() and reports clear auth pause message
            poolStateFlow.value = UploadPoolState(isPaused = true, poolError = UploadPoolError.AuthExpired)
            viewModel.uploadNow(71L)
            advanceUntilIdle()
            assertEquals(UploadStatus.PENDING, storedPhotos[71L]?.uploadStatus)
            verify(exactly = 1) { uploadCoordinator.resume() }
            assertTrue(viewModel.uiState.value.snackbarMessage?.contains("kedaluwarsa") == true)

            // 3. DriveQuotaFull -> enqueues PENDING but does NOT resume() and reports quota pause message
            poolStateFlow.value = UploadPoolState(
                isPaused = true,
                poolError = UploadPoolError.DriveQuotaFull,
                autoCleanupSuppressed = true,
            )
            viewModel.uploadNow(72L)
            advanceUntilIdle()
            assertEquals(UploadStatus.PENDING, storedPhotos[72L]?.uploadStatus)
            verify(exactly = 1) { uploadCoordinator.resume() }
            assertTrue(viewModel.uiState.value.snackbarMessage?.contains("kuota Google Drive penuh") == true)
        }

    @Test
    fun `switching active event closes Quick Editor cleanly`() = runTest(testDispatcher) {
        val event2 = EventFolderEntity(id = 2L, name = "Reception", isLocked = false)
        storedEvents[2L] = event2
        eventsFlow.value = storedEvents.values.toList()
        seedPhotos(samplePhoto(id = 80L, eventId = 1L, createdAt = 100L))
        advanceUntilIdle()

        viewModel.openEditor()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isEditorOpen)

        settingsFlow.update { it.copy(activeEventId = 2L) }
        emitActivePhotos()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isEditorOpen)
    }

    @Test
    fun `parseExifSummary formats shutter aperture iso focalLength and falls back safely on malformed input`() {
        val fullExif = """{"shutterSpeed":"1/500s","aperture":"f/2.8","iso":"800","focalLength":"50mm"}"""
        assertEquals("1/500s · f/2.8 · ISO 800 · 50mm", parseExifSummary(fullExif))

        val partialNumericIso = """{"shutterSpeed":"1/125s","iso":1600,"cameraModel":"A7IV"}"""
        assertEquals("1/125s · ISO 1600", parseExifSummary(partialNumericIso))

        assertEquals(DEFAULT_EXIF_SUMMARY, parseExifSummary(null))
        assertEquals(DEFAULT_EXIF_SUMMARY, parseExifSummary(""))
        assertEquals(DEFAULT_EXIF_SUMMARY, parseExifSummary("{broken-json"))
    }

    private fun seedPhotos(vararg photos: PhotoItemEntity) {
        for (photo in photos) {
            storedPhotos[photo.id] = photo
        }
        emitActivePhotos()
    }

    private fun emitActivePhotos() {
        val activeEventId = settingsFlow.value.activeEventId ?: 1L
        photosFlow.value = storedPhotos.values
            .filter { it.eventId == activeEventId && it.localState != LocalStorageState.LOCAL_TRASH }
            .sortedByDescending { it.createdAtMillis }
    }

    private fun samplePhoto(
        id: Long,
        eventId: Long = 1L,
        status: UploadStatus = UploadStatus.UNREVIEWED,
        localState: LocalStorageState = LocalStorageState.LOCAL_FULL,
        isStarred: Boolean = false,
        driveFileUrl: String? = null,
        createdAt: Long = 100L,
    ): PhotoItemEntity = PhotoItemEntity(
        id = id,
        eventId = eventId,
        fileName = "DSC000$id.JPG",
        captureDateKey = "2026-12-17",
        localFullPath = "/data/files/DSC000$id.JPG",
        thumbPath = "/data/cache/DSC000${id}_thumb.jpg",
        fullFileSizeBytes = 4_000_000L,
        thumbFileSizeBytes = 40_000L,
        uploadStatus = status,
        localState = localState,
        isStarred = isStarred,
        driveFileUrl = driveFileUrl,
        createdAtMillis = createdAt,
    )
}
