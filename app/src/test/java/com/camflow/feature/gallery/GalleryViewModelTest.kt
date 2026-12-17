package com.camflow.feature.gallery

import com.camflow.core.data.db.EventDao
import com.camflow.core.data.db.EventFolderEntity
import com.camflow.core.data.db.LocalStorageState
import com.camflow.core.data.db.PhotoDao
import com.camflow.core.data.db.PhotoItemEntity
import com.camflow.core.data.db.PresetDao
import com.camflow.core.data.db.StorageBreakdown
import com.camflow.core.data.db.UploadStatus
import com.camflow.core.data.prefs.AppSettings
import com.camflow.core.data.prefs.SettingsDataStore
import com.camflow.core.data.storage.EventStorageManager
import com.camflow.core.display.DisplayStateBroadcaster
import com.camflow.core.edit.CropAspectRatio
import com.camflow.core.edit.EditPresetManager
import com.camflow.core.edit.EditRecipe
import com.camflow.core.edit.EditRecipeClipboard
import com.camflow.core.edit.EditRecipeCodec
import com.camflow.core.edit.XmpToneParams
import com.camflow.core.hardware.DeviceTelemetry
import com.camflow.core.hardware.DeviceTelemetryMonitor
import com.camflow.core.upload.FifoUploadCoordinator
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
class GalleryViewModelTest {

    @TempDir
    lateinit var tempDir: File

    private val testDispatcher = StandardTestDispatcher()
    private var fakeNowMillis = 1_766_000_000_000L

    private lateinit var settingsFlow: MutableStateFlow<AppSettings>
    private lateinit var eventsFlow: MutableStateFlow<List<EventFolderEntity>>
    private lateinit var activePhotosFlow: MutableStateFlow<List<PhotoItemEntity>>
    private lateinit var trashItemsFlow: MutableStateFlow<List<PhotoItemEntity>>
    private lateinit var storageFlow: MutableStateFlow<StorageBreakdown>
    private lateinit var telemetryFlow: MutableStateFlow<DeviceTelemetry>
    private lateinit var poolStateFlow: MutableStateFlow<UploadPoolState>

    private val storedEvents = LinkedHashMap<Long, EventFolderEntity>()
    private val storedPhotos = LinkedHashMap<Long, PhotoItemEntity>()
    private val deletedDiskPaths = mutableListOf<String>()

    private lateinit var settingsDataStore: SettingsDataStore
    private lateinit var eventDao: EventDao
    private lateinit var photoDao: PhotoDao
    private lateinit var presetDao: PresetDao
    private lateinit var storageManager: EventStorageManager
    private lateinit var editPresetManager: EditPresetManager
    private lateinit var editRecipeClipboard: EditRecipeClipboard
    private lateinit var displayBroadcaster: DisplayStateBroadcaster
    private lateinit var uploadCoordinator: FifoUploadCoordinator
    private lateinit var deviceTelemetryMonitor: DeviceTelemetryMonitor
    private lateinit var viewModel: GalleryViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        fakeNowMillis = 1_766_000_000_000L
        storedEvents.clear()
        storedPhotos.clear()
        deletedDiskPaths.clear()

        val event1 = EventFolderEntity(id = 1L, name = "Wedding_Day1", isLocked = false)
        val event2 = EventFolderEntity(id = 2L, name = "Locked_VIP", isLocked = true)
        storedEvents[1L] = event1
        storedEvents[2L] = event2

        settingsFlow = MutableStateFlow(AppSettings(activeEventId = 1L))
        eventsFlow = MutableStateFlow(listOf(event1, event2))
        activePhotosFlow = MutableStateFlow(emptyList())
        trashItemsFlow = MutableStateFlow(emptyList())
        storageFlow = MutableStateFlow(StorageBreakdown())
        telemetryFlow = MutableStateFlow(DeviceTelemetry())
        poolStateFlow = MutableStateFlow(UploadPoolState())

        settingsDataStore = mockk(relaxed = true)
        every { settingsDataStore.settingsFlow } returns settingsFlow
        coEvery { settingsDataStore.setActiveEventId(any()) } answers {
            settingsFlow.value = settingsFlow.value.copy(activeEventId = firstArg())
            syncPhotoFlows()
        }

        eventDao = mockk(relaxed = true)
        every { eventDao.observeAll() } returns eventsFlow
        coEvery { eventDao.getById(any()) } answers { storedEvents[firstArg<Long>()] }
        coEvery { eventDao.setLocked(any(), any()) } answers {
            val id = firstArg<Long>()
            val locked = secondArg<Boolean>()
            storedEvents[id]?.let { storedEvents[id] = it.copy(isLocked = locked) }
            eventsFlow.value = storedEvents.values.toList()
        }

        photoDao = mockk(relaxed = true)
        every { photoDao.observeByEventNewestFirst(any()) } answers {
            activePhotosFlow
        }
        every { photoDao.observeStorageBreakdown(null) } returns storageFlow
        every { photoDao.observeTrashItems() } returns trashItemsFlow
        coEvery { photoDao.getByIds(any()) } answers {
            firstArg<List<Long>>().mapNotNull { storedPhotos[it] }
        }
        coEvery { photoDao.getTrashItems() } answers {
            storedPhotos.values.filter { it.localState == LocalStorageState.LOCAL_TRASH }
        }
        coEvery { photoDao.moveToTrash(any(), any()) } answers {
            val ids = firstArg<List<Long>>()
            val trashedAt = secondArg<Long>()
            var moved = 0
            for (id in ids) {
                val existing = storedPhotos[id] ?: continue
                storedPhotos[id] = existing.copy(
                    localState = LocalStorageState.LOCAL_TRASH,
                    trashedAtMillis = trashedAt,
                )
                moved++
            }
            syncPhotoFlows()
            moved
        }
        coEvery { photoDao.restoreFromTrash(any()) } answers {
            val ids = firstArg<List<Long>>()
            var restored = 0
            for (id in ids) {
                val existing = storedPhotos[id] ?: continue
                if (existing.localState == LocalStorageState.LOCAL_TRASH) {
                    storedPhotos[id] = existing.copy(
                        localState = LocalStorageState.LOCAL_FULL,
                        trashedAtMillis = null,
                    )
                    restored++
                }
            }
            syncPhotoFlows()
            restored
        }
        coEvery { photoDao.convertToThumbOnly(any()) } answers {
            val id = firstArg<Long>()
            val existing = storedPhotos[id] ?: return@answers 0
            storedPhotos[id] = existing.copy(
                localFullPath = null,
                fullFileSizeBytes = 0L,
                localState = LocalStorageState.THUMB_ONLY,
                trashedAtMillis = null,
            )
            syncPhotoFlows()
            1
        }
        coEvery { photoDao.deleteById(any()) } answers {
            val removed = storedPhotos.remove(firstArg<Long>())
            syncPhotoFlows()
            if (removed != null) 1 else 0
        }
        coEvery { photoDao.updatePinnedStateBatch(any(), any()) } answers {
            val ids = firstArg<List<Long>>()
            val targetState = secondArg<LocalStorageState>()
            var updated = 0
            for (id in ids) {
                val existing = storedPhotos[id] ?: continue
                if (existing.localState == LocalStorageState.LOCAL_FULL ||
                    existing.localState == LocalStorageState.KEPT_PINNED
                ) {
                    storedPhotos[id] = existing.copy(localState = targetState, trashedAtMillis = null)
                    updated++
                }
            }
            syncPhotoFlows()
            updated
        }
        coEvery { photoDao.updateEditRecipeBatch(any(), any()) } answers {
            val ids = firstArg<List<Long>>()
            val json = secondArg<String?>()
            var updated = 0
            for (id in ids) {
                val existing = storedPhotos[id] ?: continue
                storedPhotos[id] = existing.copy(editRecipeJson = json)
                updated++
            }
            syncPhotoFlows()
            updated
        }
        coEvery { photoDao.enqueueBatchForUpload(any()) } answers {
            val ids = firstArg<List<Long>>()
            var updated = 0
            for (id in ids) {
                val existing = storedPhotos[id] ?: continue
                if (existing.uploadStatus in setOf(UploadStatus.UNREVIEWED, UploadStatus.FAILED, UploadStatus.REJECTED) &&
                    existing.localState !in setOf(LocalStorageState.LOCAL_TRASH, LocalStorageState.THUMB_ONLY)
                ) {
                    storedPhotos[id] = existing.copy(uploadStatus = UploadStatus.PENDING, lastError = null)
                    updated++
                }
            }
            syncPhotoFlows()
            updated
        }

        presetDao = mockk(relaxed = true)
        storageManager = EventStorageManager(
            photoDao = photoDao,
            eventDao = eventDao,
            ioDispatcher = testDispatcher,
            deletePhysicalFile = { path ->
                deletedDiskPaths += path
                val file = File(path)
                !file.exists() || file.delete()
            },
        )
        editPresetManager = EditPresetManager(
            presetDao = presetDao,
            photoDao = photoDao,
            presetsDir = File(tempDir, "presets"),
            ioDispatcher = testDispatcher,
            nowMillis = { fakeNowMillis },
        )
        editRecipeClipboard = EditRecipeClipboard()
        displayBroadcaster = DisplayStateBroadcaster(nowMillis = { fakeNowMillis })
        uploadCoordinator = mockk(relaxed = true)
        every { uploadCoordinator.poolState } returns poolStateFlow
        deviceTelemetryMonitor = mockk(relaxed = true)
        every { deviceTelemetryMonitor.telemetry } returns telemetryFlow

        viewModel = GalleryViewModel(
            settingsDataStore = settingsDataStore,
            eventDao = eventDao,
            photoDao = photoDao,
            storageManager = storageManager,
            editPresetManager = editPresetManager,
            editRecipeClipboard = editRecipeClipboard,
            displayBroadcaster = displayBroadcaster,
            uploadCoordinator = uploadCoordinator,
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
    fun `captureDateKey grouping formats Indonesian headers and supports 1-tap Pilih Tanggal plus all 3 smart selection pills`() =
        runTest(testDispatcher) {
            seedPhotos(
                samplePhoto(id = 1L, dateKey = "2026-12-17", status = UploadStatus.UPLOADED, localState = LocalStorageState.LOCAL_FULL, sizeBytes = 4_000_000L, createdAt = 300L),
                samplePhoto(id = 2L, dateKey = "2026-12-17", status = UploadStatus.PENDING, localState = LocalStorageState.LOCAL_FULL, sizeBytes = 5_000_000L, createdAt = 200L),
                samplePhoto(id = 3L, dateKey = "2026-12-17", status = UploadStatus.UPLOADED, localState = LocalStorageState.KEPT_PINNED, sizeBytes = 3_000_000L, createdAt = 150L),
                samplePhoto(id = 4L, dateKey = "2026-12-16", status = UploadStatus.UPLOADED, localState = LocalStorageState.LOCAL_FULL, sizeBytes = 2_000_000L, createdAt = 100L),
            )
            advanceUntilIdle()

            val groups = viewModel.uiState.value.dateGroups
            assertEquals(2, groups.size)
            assertEquals("Kamis, 17 Des 2026", groups[0].formattedDate)
            assertEquals(3, groups[0].photoCount)
            assertEquals(12_000_000L, groups[0].totalBytes)
            assertEquals("Rabu, 16 Des 2026", groups[1].formattedDate)

            // 1-tap Pilih Tanggal selects all 3 photos on 2026-12-17
            viewModel.toggleSelectDate("2026-12-17")
            advanceUntilIdle()
            assertEquals(setOf(1L, 2L, 3L), viewModel.uiState.value.selectedPhotoIds)
            assertEquals(12_000_000L, viewModel.uiState.value.selectedTotalBytes)
            assertTrue(viewModel.uiState.value.dateGroups[0].isAllSelected)

            // 1-tap again deselects date
            viewModel.toggleSelectDate("2026-12-17")
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.isSelectionMode)

            // Long press photo #2 -> Smart Pills: + Semua di Tanggal, + Hanya Sudah Upload, + Belum di-Keep
            viewModel.enterSelectionMode(2L)
            advanceUntilIdle()
            assertEquals("2026-12-17", viewModel.uiState.value.anchorDateKey)

            viewModel.selectSmartAllInAnchorDate()
            advanceUntilIdle()
            assertEquals(setOf(1L, 2L, 3L), viewModel.uiState.value.selectedPhotoIds)

            viewModel.selectSmartUploadedOnly()
            advanceUntilIdle()
            assertEquals(setOf(1L, 3L), viewModel.uiState.value.selectedPhotoIds)

            viewModel.selectSmartUnpinnedOnly()
            advanceUntilIdle()
            assertEquals(setOf(1L, 2L), viewModel.uiState.value.selectedPhotoIds)
        }

    @Test
    fun `all 5 filters search query and all 5 sort orders produce exact deterministic results`() =
        runTest(testDispatcher) {
            seedPhotos(
                samplePhoto(id = 1L, fileName = "DSC_ALPHA.JPG", dateKey = "2026-12-17", status = UploadStatus.UPLOADED, localState = LocalStorageState.LOCAL_FULL, sizeBytes = 1_000_000L, createdAt = 100L),
                samplePhoto(id = 2L, fileName = "DSC_BRAVO.JPG", dateKey = "2026-12-17", status = UploadStatus.PENDING, localState = LocalStorageState.LOCAL_FULL, sizeBytes = 5_000_000L, createdAt = 300L),
                samplePhoto(id = 3L, fileName = "DSC_CHARLIE.JPG", dateKey = "2026-12-17", status = UploadStatus.FAILED, localState = LocalStorageState.LOCAL_FULL, sizeBytes = 3_000_000L, createdAt = 200L),
                samplePhoto(id = 4L, fileName = "DSC_DELTA.JPG", dateKey = "2026-12-17", status = UploadStatus.UPLOADED, localState = LocalStorageState.KEPT_PINNED, sizeBytes = 2_000_000L, createdAt = 400L),
            )
            advanceUntilIdle()

            // Sort checks on ALL
            assertEquals(listOf(4L, 2L, 3L, 1L), visiblePhotoIds())

            viewModel.setSort(GallerySort.OLDEST)
            advanceUntilIdle()
            assertEquals(listOf(1L, 3L, 2L, 4L), visiblePhotoIds())

            viewModel.setSort(GallerySort.LARGEST)
            advanceUntilIdle()
            assertEquals(listOf(2L, 3L, 4L, 1L), visiblePhotoIds())

            viewModel.setSort(GallerySort.SMALLEST)
            advanceUntilIdle()
            assertEquals(listOf(1L, 4L, 3L, 2L), visiblePhotoIds())

            viewModel.setSort(GallerySort.UPLOAD_STATUS)
            advanceUntilIdle()
            // FAILED(3) -> PENDING(2) -> UPLOADED(4 newest, 1 oldest)
            assertEquals(listOf(3L, 2L, 4L, 1L), visiblePhotoIds())

            // Filter checks
            viewModel.setSort(GallerySort.NEWEST)
            viewModel.setFilter(GalleryFilter.UPLOADED)
            advanceUntilIdle()
            assertEquals(listOf(4L, 1L), visiblePhotoIds())

            viewModel.setFilter(GalleryFilter.PENDING)
            advanceUntilIdle()
            assertEquals(listOf(2L), visiblePhotoIds())

            viewModel.setFilter(GalleryFilter.FAILED)
            advanceUntilIdle()
            assertEquals(listOf(3L), visiblePhotoIds())

            viewModel.setFilter(GalleryFilter.KEPT)
            advanceUntilIdle()
            assertEquals(listOf(4L), visiblePhotoIds())

            // Search check
            viewModel.setFilter(GalleryFilter.ALL)
            viewModel.setSearchQuery("charlie")
            advanceUntilIdle()
            assertEquals(listOf(3L), visiblePhotoIds())
        }

    @Test
    fun `safety lock protects PENDING UPLOADING KEPT_PINNED and locked events from deleteLocalSelected and moveSelectedToTrash`() =
        runTest(testDispatcher) {
            seedPhotos(
                samplePhoto(id = 10L, eventId = 1L, status = UploadStatus.PENDING, localState = LocalStorageState.LOCAL_FULL),
                samplePhoto(id = 11L, eventId = 1L, status = UploadStatus.UPLOADING, localState = LocalStorageState.LOCAL_FULL),
                samplePhoto(id = 12L, eventId = 1L, status = UploadStatus.UPLOADED, localState = LocalStorageState.KEPT_PINNED),
                samplePhoto(id = 13L, eventId = 1L, status = UploadStatus.FAILED, localState = LocalStorageState.LOCAL_FULL),
            )
            advanceUntilIdle()

            // Try deleteLocalSelected on all 4 protected photos
            viewModel.toggleSelectDate("2026-12-17")
            advanceUntilIdle()
            viewModel.deleteLocalSelected()
            advanceUntilIdle()

            assertEquals(LocalStorageState.LOCAL_FULL, storedPhotos[10L]?.localState)
            assertEquals(LocalStorageState.LOCAL_FULL, storedPhotos[11L]?.localState)
            assertEquals(LocalStorageState.KEPT_PINNED, storedPhotos[12L]?.localState)
            assertEquals(LocalStorageState.LOCAL_FULL, storedPhotos[13L]?.localState)
            assertTrue(deletedDiskPaths.isEmpty())
            assertTrue(viewModel.uiState.value.snackbarMessage?.contains("4 foto dilindungi") == true)

            // Try moveSelectedToTrash on all 4 protected photos
            viewModel.toggleSelectDate("2026-12-17")
            advanceUntilIdle()
            viewModel.moveSelectedToTrash()
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.trashItems.isEmpty())
            assertTrue(viewModel.uiState.value.snackbarMessage?.contains("4 foto dilindungi") == true)

            // Switch to Locked Event (eventId = 2L) -> even UPLOADED LOCAL_FULL is immune!
            viewModel.selectEvent(2L)
            advanceUntilIdle()
            seedPhotos(
                samplePhoto(id = 20L, eventId = 2L, status = UploadStatus.UPLOADED, localState = LocalStorageState.LOCAL_FULL),
            )
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.isActiveEventLocked)

            viewModel.enterSelectionMode(20L)
            advanceUntilIdle()
            viewModel.deleteLocalSelected()
            advanceUntilIdle()
            assertEquals(LocalStorageState.LOCAL_FULL, storedPhotos[20L]?.localState)

            viewModel.enterSelectionMode(20L)
            advanceUntilIdle()
            viewModel.moveSelectedToTrash()
            advanceUntilIdle()
            assertEquals(LocalStorageState.LOCAL_FULL, storedPhotos[20L]?.localState)
        }

    @Test
    fun `deleteLocalSelected converts eligible UPLOADED LOCAL_FULL to THUMB_ONLY preserving thumbPath and driveFileUrl`() =
        runTest(testDispatcher) {
            val fullFile = File(tempDir, "full_100.jpg").apply { writeBytes(ByteArray(2048)) }
            val thumbFile = File(tempDir, "thumb_100.jpg").apply { writeBytes(ByteArray(128)) }

            seedPhotos(
                samplePhoto(
                    id = 100L,
                    status = UploadStatus.UPLOADED,
                    localState = LocalStorageState.LOCAL_FULL,
                    localFullPath = fullFile.absolutePath,
                    thumbPath = thumbFile.absolutePath,
                    sizeBytes = 5_242_880L, // 5.0 MB
                    driveFileUrl = "https://drive.google.com/file/d/drive100/view",
                ),
            )
            advanceUntilIdle()

            viewModel.enterSelectionMode(100L)
            advanceUntilIdle()
            viewModel.deleteLocalSelected()
            advanceUntilIdle()

            val updated = storedPhotos[100L]!!
            assertEquals(LocalStorageState.THUMB_ONLY, updated.localState)
            assertNull(updated.localFullPath)
            assertEquals(0L, updated.fullFileSizeBytes)
            assertEquals(thumbFile.absolutePath, updated.thumbPath)
            assertEquals("https://drive.google.com/file/d/drive100/view", updated.driveFileUrl)
            assertFalse(fullFile.exists(), "Physical full JPG should be removed")
            assertTrue(thumbFile.exists(), "Physical thumbnail MUST remain intact")
            assertTrue(viewModel.uiState.value.snackbarMessage?.contains("5.0 MB") == true)
            assertTrue(viewModel.uiState.value.snackbarMessage?.contains("Google Drive tetap aman") == true)
        }

    @Test
    fun `batch pasteEditToSelected applies copied recipe via real EditPresetManager and togglePinSelected pins photos`() =
        runTest(testDispatcher) {
            val recipe = EditRecipe(
                tone = XmpToneParams(exposure = 0.5f, contrast = 15f),
                cropRatio = CropAspectRatio.RATIO_1_1,
            )
            editRecipeClipboard.copy(recipe)
            seedPhotos(
                samplePhoto(id = 1L, status = UploadStatus.UPLOADED, localState = LocalStorageState.LOCAL_FULL),
                samplePhoto(id = 2L, status = UploadStatus.UPLOADED, localState = LocalStorageState.LOCAL_FULL),
            )
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.hasCopiedRecipe)

            viewModel.toggleSelectDate("2026-12-17")
            advanceUntilIdle()
            viewModel.pasteEditToSelected()
            advanceUntilIdle()

            assertEquals(recipe.normalized(), EditRecipeCodec.decode(storedPhotos[1L]?.editRecipeJson).getOrThrow())
            assertEquals(recipe.normalized(), EditRecipeCodec.decode(storedPhotos[2L]?.editRecipeJson).getOrThrow())

            viewModel.toggleSelectDate("2026-12-17")
            advanceUntilIdle()
            viewModel.togglePinSelected()
            advanceUntilIdle()
            assertEquals(LocalStorageState.KEPT_PINNED, storedPhotos[1L]?.localState)
            assertEquals(LocalStorageState.KEPT_PINNED, storedPhotos[2L]?.localState)
        }

    @Test
    fun `trash drawer restores single or all items and emptyTrashNow purges local files without touching Drive`() =
        runTest(testDispatcher) {
            val full1 = File(tempDir, "trash_1.jpg").apply { writeBytes(ByteArray(1024)) }
            val thumb1 = File(tempDir, "trash_1_thumb.jpg").apply { writeBytes(ByteArray(64)) }
            val full2 = File(tempDir, "trash_2.jpg").apply { writeBytes(ByteArray(1024)) }
            val thumb2 = File(tempDir, "trash_2_thumb.jpg").apply { writeBytes(ByteArray(64)) }

            seedPhotos(
                samplePhoto(
                    id = 50L,
                    status = UploadStatus.UPLOADED,
                    localState = LocalStorageState.LOCAL_FULL,
                    localFullPath = full1.absolutePath,
                    thumbPath = thumb1.absolutePath,
                    sizeBytes = 2_097_152L,
                    driveFileUrl = "https://drive.google.com/file/d/50/view",
                ),
                samplePhoto(
                    id = 51L,
                    status = UploadStatus.UNREVIEWED,
                    localState = LocalStorageState.LOCAL_FULL,
                    localFullPath = full2.absolutePath,
                    thumbPath = thumb2.absolutePath,
                    sizeBytes = 3_145_728L,
                    driveFileUrl = null,
                ),
            )
            advanceUntilIdle()

            // Move both to Trash
            viewModel.toggleSelectDate("2026-12-17")
            advanceUntilIdle()
            viewModel.moveSelectedToTrash()
            advanceUntilIdle()
            assertEquals(2, viewModel.uiState.value.trashItems.size)

            // Restore photo #50 back to LOCAL_FULL
            viewModel.openTrashSheet()
            viewModel.restoreTrashItem(50L)
            advanceUntilIdle()
            assertEquals(LocalStorageState.LOCAL_FULL, storedPhotos[50L]?.localState)
            assertEquals(1, viewModel.uiState.value.trashItems.size)

            // Move #50 back to Trash, then emptyTrashNow -> #50 becomes THUMB_ONLY (Drive URL intact), #51 deleted
            viewModel.enterSelectionMode(50L)
            advanceUntilIdle()
            viewModel.moveSelectedToTrash()
            advanceUntilIdle()
            assertEquals(2, viewModel.uiState.value.trashItems.size)

            viewModel.emptyTrashNow()
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.trashItems.isEmpty())
            assertEquals(LocalStorageState.THUMB_ONLY, storedPhotos[50L]?.localState)
            assertEquals("https://drive.google.com/file/d/50/view", storedPhotos[50L]?.driveFileUrl)
            assertTrue(thumb1.exists(), "Uploaded photo thumb must remain after emptyTrashNow")
            assertFalse(full1.exists())
            assertNull(storedPhotos[51L], "Unuploaded trashed photo row should be deleted on emptyTrashNow")
            assertFalse(full2.exists())
            assertFalse(thumb2.exists())
            assertTrue(viewModel.uiState.value.snackbarMessage?.contains("Google Drive tetap aman") == true)
            coVerify(atLeast = 1) { deviceTelemetryMonitor.refreshStorage() }
        }

    @Test
    fun `deleteLocalSelected notifies DisplayStateBroadcaster to clear stale localFullPath even when filter hides selected photo`() =
        runTest(testDispatcher) {
            val fullFile = File(tempDir, "disp_full.jpg").apply { writeBytes(ByteArray(1024)) }
            val thumbFile = File(tempDir, "disp_thumb.jpg").apply { writeBytes(ByteArray(128)) }
            val photo = samplePhoto(
                id = 200L,
                fileName = "DSC_DISPLAY.JPG",
                status = UploadStatus.UPLOADED,
                localState = LocalStorageState.LOCAL_FULL,
                localFullPath = fullFile.absolutePath,
                thumbPath = thumbFile.absolutePath,
                driveFileUrl = "https://drive.google.com/file/d/200/view",
            )
            seedPhotos(photo)
            displayBroadcaster.pushPhotoToDisplay(photo)
            advanceUntilIdle()
            assertEquals(fullFile.absolutePath, displayBroadcaster.state.value.photo?.localFullPath)

            // Select photo, then apply a filter that hides it from dateGroups before executing deleteLocalSelected
            viewModel.enterSelectionMode(200L)
            viewModel.setFilter(GalleryFilter.FAILED)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.dateGroups.isEmpty())

            viewModel.deleteLocalSelected()
            advanceUntilIdle()

            assertEquals(LocalStorageState.THUMB_ONLY, storedPhotos[200L]?.localState)
            assertNull(
                displayBroadcaster.state.value.photo?.localFullPath,
                "DisplayStateBroadcaster must clear stale localFullPath on THUMB_ONLY conversion",
            )
            assertEquals(thumbFile.absolutePath, displayBroadcaster.state.value.photo?.thumbPath)
        }

    @Test
    fun `retryAllFailed and retrySelectedFailed refuse offline mode preserve AuthExpired and DriveQuotaFull pauses and resume NetworkOffline`() =
        runTest(testDispatcher) {
            seedPhotos(
                samplePhoto(id = 300L, status = UploadStatus.FAILED, localState = LocalStorageState.LOCAL_FULL),
            )
            coEvery { uploadCoordinator.retryFailed() } returns 1
            advanceUntilIdle()

            // 1. Offline mode refuses both retryAllFailed and retrySelectedFailed
            settingsFlow.value = settingsFlow.value.copy(offlineTetherMode = true)
            advanceUntilIdle()

            viewModel.retryAllFailed()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.snackbarMessage?.contains("Mode Offline") == true)
            coVerify(exactly = 0) { uploadCoordinator.retryFailed() }
            verify(exactly = 0) { uploadCoordinator.resume() }

            viewModel.enterSelectionMode(300L)
            advanceUntilIdle()
            viewModel.retrySelectedFailed()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.snackbarMessage?.contains("Mode Offline") == true)
            coVerify(exactly = 0) { photoDao.enqueueBatchForUpload(any()) }

            // 2. Online + DriveQuotaFull -> NEVER calls resume() (preserves autoCleanupSuppressed)
            settingsFlow.value = settingsFlow.value.copy(offlineTetherMode = false)
            poolStateFlow.value = UploadPoolState(
                isPaused = true,
                poolError = UploadPoolError.DriveQuotaFull,
                autoCleanupSuppressed = true,
            )
            advanceUntilIdle()

            viewModel.retryAllFailed()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.snackbarMessage?.contains("kuota Google Drive penuh") == true)
            verify(exactly = 0) { uploadCoordinator.resume() }

            viewModel.retrySelectedFailed()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.snackbarMessage?.contains("kuota Google Drive penuh") == true)
            verify(exactly = 0) { uploadCoordinator.resume() }

            // 3. Online + AuthExpired -> NEVER calls resume()
            poolStateFlow.value = UploadPoolState(isPaused = true, poolError = UploadPoolError.AuthExpired)
            advanceUntilIdle()
            viewModel.retryAllFailed()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.snackbarMessage?.contains("kedaluwarsa") == true)
            verify(exactly = 0) { uploadCoordinator.resume() }

            // 4. Online + NetworkOffline -> requeues and calls resume()
            poolStateFlow.value = UploadPoolState(
                isPaused = true,
                poolError = UploadPoolError.NetworkOffline(pendingCount = 1),
            )
            advanceUntilIdle()
            viewModel.retryAllFailed()
            advanceUntilIdle()
            coVerify(exactly = 1) { uploadCoordinator.retryFailed() }
            verify(exactly = 1) { uploadCoordinator.resume() }

            viewModel.retrySelectedFailed()
            advanceUntilIdle()
            coVerify(exactly = 1) { photoDao.enqueueBatchForUpload(listOf(300L)) }
            verify(exactly = 2) { uploadCoordinator.resume() }
        }

    @Test
    fun `formatCaptureDateHeader and formatRemainingTrashTime format deterministic Indonesian labels`() {
        assertEquals("Kamis, 17 Des 2026", formatCaptureDateHeader("2026-12-17"))
        assertEquals("Minggu, 1 Jan 2023", formatCaptureDateHeader("2023-01-01"))
        assertEquals("invalid-date", formatCaptureDateHeader("invalid-date"))

        val now = 2_000_000_000_000L
        val elapsed1h45m = (1L * 60L + 45L) * 60_000L
        assertEquals("22j 15m tersisa", formatRemainingTrashTime(now - elapsed1h45m, now))

        val elapsed23h30m = (23L * 60L + 30L) * 60_000L
        assertEquals("30m tersisa", formatRemainingTrashTime(now - elapsed23h30m, now))

        val elapsed25h = 25L * 60L * 60_000L
        assertEquals("Siap dihapus otomatis", formatRemainingTrashTime(now - elapsed25h, now))
        assertEquals("Siap dihapus otomatis", formatRemainingTrashTime(null, now))
    }

    private fun visiblePhotoIds(): List<Long> =
        viewModel.uiState.value.dateGroups.flatMap { group -> group.photos.map { it.id } }

    private fun seedPhotos(vararg photos: PhotoItemEntity) {
        for (photo in photos) {
            storedPhotos[photo.id] = photo
        }
        syncPhotoFlows()
    }

    private fun syncPhotoFlows() {
        val activeEventId = settingsFlow.value.activeEventId ?: 1L
        activePhotosFlow.value = storedPhotos.values
            .filter { it.eventId == activeEventId && it.localState != LocalStorageState.LOCAL_TRASH }
            .sortedByDescending { it.createdAtMillis }
        trashItemsFlow.value = storedPhotos.values
            .filter { it.localState == LocalStorageState.LOCAL_TRASH }
            .sortedByDescending { it.trashedAtMillis ?: 0L }
    }

    private fun samplePhoto(
        id: Long,
        eventId: Long = 1L,
        fileName: String = "DSC000$id.JPG",
        dateKey: String = "2026-12-17",
        status: UploadStatus = UploadStatus.UPLOADED,
        localState: LocalStorageState = LocalStorageState.LOCAL_FULL,
        localFullPath: String? = "/data/files/$fileName",
        thumbPath: String? = "/data/cache/${fileName}_thumb.jpg",
        sizeBytes: Long = 4_000_000L,
        driveFileUrl: String? = "https://drive.google.com/file/d/$id/view",
        createdAt: Long = 100L + id,
    ): PhotoItemEntity = PhotoItemEntity(
        id = id,
        eventId = eventId,
        fileName = fileName,
        captureDateKey = dateKey,
        localFullPath = localFullPath,
        thumbPath = thumbPath,
        fullFileSizeBytes = sizeBytes,
        thumbFileSizeBytes = 40_000L,
        uploadStatus = status,
        localState = localState,
        driveFileUrl = driveFileUrl,
        createdAtMillis = createdAt,
    )
}
