package com.camflow.feature.dashboard

import com.camflow.core.data.db.EventDao
import com.camflow.core.data.db.EventFolderEntity
import com.camflow.core.data.db.LocalStorageState
import com.camflow.core.data.db.PhotoDao
import com.camflow.core.data.db.PhotoItemEntity
import com.camflow.core.data.db.StorageBreakdown
import com.camflow.core.data.db.UploadStatus
import com.camflow.core.data.prefs.AppSettings
import com.camflow.core.data.prefs.DisplayMode
import com.camflow.core.data.prefs.SettingsDataStore
import com.camflow.core.data.prefs.UploadMode
import com.camflow.core.display.DisplayServerState
import com.camflow.core.display.DisplayStateBroadcaster
import com.camflow.core.display.DisplaySyncMode
import com.camflow.core.display.HdmiDisplayState
import com.camflow.core.display.HdmiPresentationManager
import com.camflow.core.display.LocalDisplayServer
import com.camflow.core.hardware.CameraConnectionState
import com.camflow.core.hardware.CameraVendorProfile
import com.camflow.core.hardware.DeviceTelemetry
import com.camflow.core.hardware.DeviceTelemetryMonitor
import com.camflow.core.hardware.UsbDeviceMonitor
import com.camflow.core.hardware.formatBytesCompact
import com.camflow.core.hardware.formatSpeedMbps
import com.camflow.core.upload.DriveApiClient
import com.camflow.core.upload.DriveAuthManager
import com.camflow.core.upload.DriveAuthState
import com.camflow.core.upload.DriveFolderResult
import com.camflow.core.upload.FifoUploadCoordinator
import com.camflow.core.upload.GoogleAccountProfile
import com.camflow.core.upload.UploadChunkProgress
import com.camflow.core.upload.UploadPoolError
import com.camflow.core.upload.UploadPoolState
import com.camflow.ui.components.RecoveryBannerType
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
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

@OptIn(ExperimentalCoroutinesApi::class)
class DashboardViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    private lateinit var settingsFlow: MutableStateFlow<AppSettings>
    private lateinit var eventsFlow: MutableStateFlow<List<EventFolderEntity>>
    private lateinit var queuePhotosFlow: MutableStateFlow<List<PhotoItemEntity>>
    private lateinit var storageFlow: MutableStateFlow<StorageBreakdown>
    private lateinit var cameraStateFlow: MutableStateFlow<CameraConnectionState>
    private lateinit var authStateFlow: MutableStateFlow<DriveAuthState>
    private lateinit var poolStateFlow: MutableStateFlow<UploadPoolState>
    private lateinit var serverStateFlow: MutableStateFlow<DisplayServerState>
    private lateinit var hdmiStateFlow: MutableStateFlow<HdmiDisplayState>
    private lateinit var telemetryFlow: MutableStateFlow<DeviceTelemetry>

    private lateinit var settingsDataStore: SettingsDataStore
    private lateinit var eventDao: EventDao
    private lateinit var photoDao: PhotoDao
    private lateinit var usbDeviceMonitor: UsbDeviceMonitor
    private lateinit var driveAuthManager: DriveAuthManager
    private lateinit var driveApiClient: DriveApiClient
    private lateinit var uploadCoordinator: FifoUploadCoordinator
    private lateinit var displayBroadcaster: DisplayStateBroadcaster
    private lateinit var localDisplayServer: LocalDisplayServer
    private lateinit var hdmiPresentationManager: HdmiPresentationManager
    private lateinit var deviceTelemetryMonitor: DeviceTelemetryMonitor
    private lateinit var viewModel: DashboardViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        settingsFlow = MutableStateFlow(AppSettings())
        eventsFlow = MutableStateFlow(emptyList())
        queuePhotosFlow = MutableStateFlow(emptyList())
        storageFlow = MutableStateFlow(StorageBreakdown())
        cameraStateFlow = MutableStateFlow(CameraConnectionState.Disconnected)
        authStateFlow = MutableStateFlow(
            DriveAuthState.SignedIn(GoogleAccountProfile(email = "studio@framerelay.app")),
        )
        poolStateFlow = MutableStateFlow(UploadPoolState())
        serverStateFlow = MutableStateFlow(DisplayServerState())
        hdmiStateFlow = MutableStateFlow(HdmiDisplayState())
        telemetryFlow = MutableStateFlow(DeviceTelemetry(batteryPercent = 88, temperatureCelsius = 34.5f))

        settingsDataStore = mockk(relaxed = true)
        every { settingsDataStore.settingsFlow } returns settingsFlow
        coEvery { settingsDataStore.setUploadMode(any()) } answers {
            val mode = firstArg<UploadMode>()
            settingsFlow.update { it.copy(uploadMode = mode) }
        }
        coEvery { settingsDataStore.setDisplaySyncMode(any()) } answers {
            val mode = firstArg<DisplaySyncMode>()
            settingsFlow.update { it.copy(displaySyncMode = mode) }
        }
        coEvery { settingsDataStore.setActiveEventId(any()) } answers {
            val id = firstArg<Long?>()
            settingsFlow.update { it.copy(activeEventId = id) }
        }

        eventDao = mockk(relaxed = true)
        every { eventDao.observeAll() } returns eventsFlow
        coEvery { eventDao.insert(any()) } answers {
            val entity = firstArg<EventFolderEntity>()
            val insertedId = (eventsFlow.value.maxOfOrNull { it.id } ?: 0L) + 1L
            eventsFlow.update { listOf(entity.copy(id = insertedId)) + it }
            insertedId
        }

        photoDao = mockk(relaxed = true)
        every { photoDao.observeQueuePhotos() } returns queuePhotosFlow
        every { photoDao.observeStorageBreakdown(null) } returns storageFlow

        usbDeviceMonitor = mockk(relaxed = true)
        every { usbDeviceMonitor.state } returns cameraStateFlow

        driveAuthManager = mockk(relaxed = true)
        every { driveAuthManager.authState } returns authStateFlow
        coEvery { driveAuthManager.getAccessToken() } returns "oauth-token-123"

        driveApiClient = mockk(relaxed = true)

        uploadCoordinator = mockk(relaxed = true)
        every { uploadCoordinator.poolState } returns poolStateFlow
        every { uploadCoordinator.pause() } answers {
            poolStateFlow.update { it.copy(isPaused = true) }
        }
        every { uploadCoordinator.resume() } answers {
            poolStateFlow.update { it.copy(isPaused = false, poolError = UploadPoolError.None) }
        }

        displayBroadcaster = DisplayStateBroadcaster()

        localDisplayServer = mockk(relaxed = true)
        every { localDisplayServer.serverState } returns serverStateFlow
        coEvery { localDisplayServer.start(any()) } answers {
            val port = firstArg<Int>()
            val started = DisplayServerState(
                isRunning = true,
                hostAddress = "192.168.43.1",
                port = port,
                url = "http://192.168.43.1:$port",
                connectedClients = 1,
            )
            serverStateFlow.value = started
            started
        }
        coEvery { localDisplayServer.stop() } answers {
            serverStateFlow.update { it.copy(isRunning = false, url = null, connectedClients = 0) }
        }

        hdmiPresentationManager = mockk(relaxed = true)
        every { hdmiPresentationManager.hdmiState } returns hdmiStateFlow

        deviceTelemetryMonitor = mockk(relaxed = true)
        every { deviceTelemetryMonitor.telemetry } returns telemetryFlow

        viewModel = DashboardViewModel(
            settingsDataStore = settingsDataStore,
            eventDao = eventDao,
            photoDao = photoDao,
            usbDeviceMonitor = usbDeviceMonitor,
            driveAuthManager = driveAuthManager,
            driveApiClient = driveApiClient,
            uploadCoordinator = uploadCoordinator,
            displayBroadcaster = displayBroadcaster,
            localDisplayServer = localDisplayServer,
            hdmiPresentationManager = hdmiPresentationManager,
            deviceTelemetryMonitor = deviceTelemetryMonitor,
            ioDispatcher = testDispatcher,
        )
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `three-way upload mode switch syncs SettingsDataStore FifoUploadCoordinator and DisplayBroadcaster`() =
        runTest(testDispatcher) {
            // AUTO_PRESET must be preserved when switching between AUTO_ALL and STARRED_ONLY
            settingsFlow.update { it.copy(uploadMode = UploadMode.AUTO_PRESET) }
            advanceUntilIdle()

            viewModel.setUploadSwitchMode(DashboardUploadMode.STARRED_ONLY)
            advanceUntilIdle()

            assertEquals(DashboardUploadMode.STARRED_ONLY, viewModel.uiState.value.uploadSwitchMode)
            assertEquals(UploadMode.AUTO_PRESET, settingsFlow.value.uploadMode)
            assertEquals(DisplaySyncMode.STARRED_ONLY, displayBroadcaster.state.value.syncMode)
            coVerify(exactly = 1) { settingsDataStore.setDisplaySyncMode(DisplaySyncMode.STARRED_ONLY) }
            verify(exactly = 1) { uploadCoordinator.resume() }

            viewModel.setUploadSwitchMode(DashboardUploadMode.PAUSED_MANUAL)
            advanceUntilIdle()

            assertEquals(DashboardUploadMode.PAUSED_MANUAL, viewModel.uiState.value.uploadSwitchMode)
            assertEquals(DisplaySyncMode.MANUAL_ONLY, displayBroadcaster.state.value.syncMode)
            coVerify(exactly = 1) { settingsDataStore.setUploadMode(UploadMode.MANUAL_QUICK_EDIT) }
            verify(exactly = 1) { uploadCoordinator.pause() }

            viewModel.setUploadSwitchMode(DashboardUploadMode.AUTO_ALL)
            advanceUntilIdle()

            assertEquals(DashboardUploadMode.AUTO_ALL, viewModel.uiState.value.uploadSwitchMode)
            assertEquals(UploadMode.AUTO_SOOC, settingsFlow.value.uploadMode)
            assertEquals(DisplaySyncMode.AUTO_ALL, displayBroadcaster.state.value.syncMode)
            verify(exactly = 2) { uploadCoordinator.resume() }
        }

    @Test
    fun `fifo queue caps active slots at 3 uploading with live progress and preserves pending order`() =
        runTest(testDispatcher) {
            val photos = listOf(
                samplePhoto(id = 1L, fileName = "DSC00001.JPG", status = UploadStatus.UPLOADING, createdAt = 100L),
                samplePhoto(id = 2L, fileName = "DSC00002.JPG", status = UploadStatus.UPLOADING, createdAt = 200L),
                samplePhoto(id = 3L, fileName = "DSC00003.JPG", status = UploadStatus.UPLOADING, createdAt = 300L),
                samplePhoto(id = 4L, fileName = "DSC00004.JPG", status = UploadStatus.UPLOADING, createdAt = 400L),
                samplePhoto(id = 5L, fileName = "DSC00005.JPG", status = UploadStatus.PENDING, createdAt = 500L),
                samplePhoto(id = 6L, fileName = "DSC00006.JPG", status = UploadStatus.PENDING, createdAt = 600L),
                samplePhoto(
                    id = 7L,
                    fileName = "DSC00007.JPG",
                    status = UploadStatus.FAILED,
                    createdAt = 700L,
                    lastError = "HTTP 503",
                ),
            )
            queuePhotosFlow.value = photos
            poolStateFlow.value = UploadPoolState(
                activeUploads = mapOf(
                    1L to UploadChunkProgress(1L, uploadedBytes = 1_000_000L, totalBytes = 2_000_000L, bytesPerSec = 1_250_000L),
                    2L to UploadChunkProgress(2L, uploadedBytes = 500_000L, totalBytes = 2_000_000L, bytesPerSec = 900_000L),
                ),
            )
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(3, state.activeSlots.size)
            assertEquals(listOf(1L, 2L, 3L), state.activeSlots.map { it.photoId })
            assertEquals(50, state.activeSlots[0].progressPercent)
            assertEquals(1_250_000L, state.activeSlots[0].bytesPerSec)

            assertEquals(listOf(5L, 6L, 7L), state.pendingQueue.map { it.photoId })
            assertEquals("HTTP 503", state.pendingQueue.last().lastError)
        }

    @Test
    fun `recovery banners emit accurately for Offline Signal USB Wrong Mode Auth Expired and Quota Full`() =
        runTest(testDispatcher) {
            cameraStateFlow.value = CameraConnectionState.WrongUsbMode(
                vendor = CameraVendorProfile.NIKON,
                hint = CameraVendorProfile.NIKON.pcRemoteHint,
            )
            poolStateFlow.value = UploadPoolState(
                isPaused = true,
                poolError = UploadPoolError.NetworkOffline(pendingCount = 4),
            )
            advanceUntilIdle()

            val types1 = viewModel.uiState.value.recoveryBanners.map { it.type }
            assertEquals(
                listOf(RecoveryBannerType.USB_WRONG_MODE, RecoveryBannerType.OFFLINE_SIGNAL),
                types1,
            )

            cameraStateFlow.value = CameraConnectionState.Connected("Z6II", CameraVendorProfile.NIKON)
            poolStateFlow.value = UploadPoolState(isPaused = true, poolError = UploadPoolError.AuthExpired)
            advanceUntilIdle()
            assertEquals(
                listOf(RecoveryBannerType.AUTH_EXPIRED),
                viewModel.uiState.value.recoveryBanners.map { it.type },
            )

            poolStateFlow.value = UploadPoolState(
                isPaused = true,
                poolError = UploadPoolError.DriveQuotaFull,
                autoCleanupSuppressed = true,
            )
            advanceUntilIdle()
            assertEquals(
                listOf(RecoveryBannerType.DRIVE_QUOTA_FULL),
                viewModel.uiState.value.recoveryBanners.map { it.type },
            )
        }

    @Test
    fun `storage breakdown and external display server toggle update state accurately`() = runTest(testDispatcher) {
        val breakdown = StorageBreakdown(
            uploadedBytes = 300_000_000L,
            keptBytes = 120_000_000L,
            pendingBytes = 50_000_000L,
            trashBytes = 25_000_000L,
            totalBytes = 495_000_000L,
        )
        storageFlow.value = breakdown
        settingsFlow.update { it.copy(displayPort = 8090, displayMode = DisplayMode.LOCAL_WEBSOCKET) }
        advanceUntilIdle()

        assertEquals(breakdown, viewModel.uiState.value.storageBreakdown)
        assertFalse(viewModel.uiState.value.displayServerState.isRunning)

        viewModel.toggleDisplayServer()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.displayServerState.isRunning)
        assertEquals("http://192.168.43.1:8090", viewModel.uiState.value.displayServerState.url)
        coVerify(exactly = 1) { localDisplayServer.start(8090) }

        viewModel.toggleDisplayServer()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.displayServerState.isRunning)
        coVerify(exactly = 1) { localDisplayServer.stop() }
        verify(exactly = 1) { hdmiPresentationManager.stop() }
    }

    @Test
    fun `retryFailedUploads requeues failed items and resumes coordinator when offline or paused`() =
        runTest(testDispatcher) {
            poolStateFlow.value = UploadPoolState(
                isPaused = true,
                poolError = UploadPoolError.NetworkOffline(pendingCount = 3),
            )
            coEvery { uploadCoordinator.retryFailed() } returns 3
            advanceUntilIdle()

            viewModel.retryFailedUploads()
            advanceUntilIdle()

            coVerify(exactly = 1) { uploadCoordinator.retryFailed() }
            verify(exactly = 1) { uploadCoordinator.resume() }
        }

    @Test
    fun `creating public event folder calls DriveApiClient once and persists active event ID`() =
        runTest(testDispatcher) {
            coEvery {
                driveApiClient.createPublicEventFolder("Gala_Dinner_2026", "oauth-token-123")
            } returns DriveFolderResult(
                folderId = "drv_gala_1",
                webViewLink = "https://drive.google.com/drive/folders/drv_gala_1",
            )

            viewModel.openFolderModal()
            viewModel.createOrSelectEventFolder(
                name = "Gala_Dinner_2026",
                driveFolderUrlOrId = null,
                enablePublicFolderAccess = true,
            )
            advanceUntilIdle()

            coVerify(exactly = 1) {
                driveApiClient.createPublicEventFolder("Gala_Dinner_2026", "oauth-token-123")
            }
            val activeEvent = viewModel.uiState.value.activeEvent
            assertEquals("Gala_Dinner_2026", activeEvent?.name)
            assertEquals("drv_gala_1", activeEvent?.driveFolderId)
            assertEquals("https://drive.google.com/drive/folders/drv_gala_1", activeEvent?.driveFolderUrl)
            assertFalse(viewModel.uiState.value.showFolderModal)
            assertNull(viewModel.uiState.value.eventError)
        }

    @Test
    fun `telemetry formatting and Drive folder URL parser handle valid and invalid inputs`() {
        assertEquals("1.50 GB", formatBytesCompact(1_610_612_736L))
        assertEquals("420.0 MB", formatBytesCompact(440_401_920L))
        assertEquals("12.0 Mbps", formatSpeedMbps(1_500_000L))

        val fromUrl = DashboardViewModel.parseDriveFolderInput(
            "https://drive.google.com/drive/folders/1AbC_dEf2345678?usp=sharing",
        )
        assertEquals("1AbC_dEf2345678", fromUrl?.first)
        assertNull(DashboardViewModel.parseDriveFolderInput("not valid!!!"))
    }

    private fun samplePhoto(
        id: Long,
        fileName: String,
        status: UploadStatus,
        createdAt: Long,
        lastError: String? = null,
    ): PhotoItemEntity = PhotoItemEntity(
        id = id,
        eventId = 1L,
        fileName = fileName,
        captureDateKey = "2026-12-17",
        localFullPath = "/data/files/$fileName",
        thumbPath = "/data/cache/$fileName",
        fullFileSizeBytes = 2_000_000L,
        thumbFileSizeBytes = 40_000L,
        uploadStatus = status,
        localState = LocalStorageState.LOCAL_FULL,
        lastError = lastError,
        createdAtMillis = createdAt,
    )
}
