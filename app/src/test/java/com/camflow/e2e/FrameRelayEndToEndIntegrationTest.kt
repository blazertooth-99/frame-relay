package com.camflow.e2e

import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.camflow.core.data.db.EventFolderEntity
import com.camflow.core.data.db.LocalStorageState
import com.camflow.core.data.db.PhotoItemEntity
import com.camflow.core.data.db.PresetType
import com.camflow.core.data.db.UploadStatus
import com.camflow.core.data.prefs.SettingsDataStore
import com.camflow.core.data.prefs.UploadMode
import com.camflow.core.data.storage.EventStorageManager
import com.camflow.core.display.DisplayStateBroadcaster
import com.camflow.core.display.DisplaySyncMode
import com.camflow.core.display.LocalDisplayServer
import com.camflow.core.edit.CropAspectRatio
import com.camflow.core.edit.CubeLutParser
import com.camflow.core.edit.EditPresetManager
import com.camflow.core.edit.EditRecipeClipboard
import com.camflow.core.edit.EditRecipeCodec
import com.camflow.core.edit.QuickEditProcessor
import com.camflow.core.edit.XmpBasicParser
import com.camflow.core.hardware.CameraVendorProfile
import com.camflow.core.hardware.DeviceTelemetry
import com.camflow.core.hardware.DeviceTelemetryMonitor
import com.camflow.core.hardware.ExifDateExtractor
import com.camflow.core.hardware.ExtractedExif
import com.camflow.core.hardware.PtpConstants
import com.camflow.core.hardware.PtpFormatFilter
import com.camflow.core.hardware.PtpPacketCodec
import com.camflow.core.hardware.PtpTransport
import com.camflow.core.hardware.UsbBulkPtpTransport
import com.camflow.core.hardware.UsbDeviceMonitor
import com.camflow.core.hardware.UsbModeAssessment
import com.camflow.core.hardware.UsbPtpEngine
import com.camflow.core.imaging.ExportResult
import com.camflow.core.imaging.FastExportPipeline
import com.camflow.core.imaging.QrGenerator
import com.camflow.core.upload.DriveApiClient
import com.camflow.core.upload.DriveAuthManager
import com.camflow.core.upload.DriveAuthState
import com.camflow.core.upload.DriveJsonCodec
import com.camflow.core.upload.DriveTokenProvider
import com.camflow.core.upload.FifoUploadCoordinator
import com.camflow.core.upload.GoogleAccountProfile
import com.camflow.core.upload.ResumableUploader
import com.camflow.core.upload.UploadBackoffPolicy
import com.camflow.core.upload.UploadPoolError
import com.camflow.feature.gallery.GalleryViewModel
import com.camflow.feature.preview.LivePreviewViewModel
import com.camflow.feature.preview.PreviewQrState
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.time.ZoneOffset
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Pure-JVM End-to-End integration test suite wiring all Task 1–7 FrameRelay modules together:
 * - [InMemoryFrameRelayDb] (SQL-faithful Room DAOs + reactive StateFlows)
 * - [UsbPtpEngine] + binary [PtpPacketCodec] + [PtpFormatFilter] + [ExifDateExtractor]
 * - [DriveApiClient] + [ResumableUploader] + [FifoUploadCoordinator] -> real [MockWebServer]
 * - [DisplayStateBroadcaster] + real Ktor CIO [LocalDisplayServer] + real OkHttp WebSocket client
 * - [EventStorageManager], [EditPresetManager], [EditRecipeClipboard], [QuickEditProcessor],
 *   [XmpBasicParser], [CubeLutParser], [CropAndRatioEngine], [QrGenerator]
 * - [LivePreviewViewModel] & [GalleryViewModel]
 *
 * Strictly zero `Thread.sleep`, zero arbitrary `delay()`, and zero Robolectric/emulator dependency.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FrameRelayEndToEndIntegrationTest {

    @TempDir
    lateinit var tempDir: File

    private lateinit var originalsDir: File
    private lateinit var thumbsDir: File
    private lateinit var exportsDir: File
    private lateinit var presetsDir: File

    private lateinit var mainExecutor: ExecutorService
    private lateinit var mainDispatcher: ExecutorCoroutineDispatcher
    private lateinit var e2eScope: CoroutineScope

    private lateinit var db: InMemoryFrameRelayDb
    private lateinit var settingsDataStore: SettingsDataStore
    private lateinit var storageManager: EventStorageManager
    private lateinit var editPresetManager: EditPresetManager
    private lateinit var editRecipeClipboard: EditRecipeClipboard
    private lateinit var quickEditProcessor: QuickEditProcessor
    private lateinit var displayBroadcaster: DisplayStateBroadcaster
    private lateinit var displayServer: LocalDisplayServer
    private lateinit var usbEngine: UsbPtpEngine

    private lateinit var mockWebServer: MockWebServer
    private lateinit var driveBaseUrl: String
    private lateinit var okHttpClient: OkHttpClient
    private lateinit var driveApiClient: DriveApiClient
    private lateinit var resumableUploader: ResumableUploader
    private lateinit var tokenProvider: FakeDriveTokenProvider

    private lateinit var authStateFlow: MutableStateFlow<DriveAuthState>
    private lateinit var telemetryFlow: MutableStateFlow<DeviceTelemetry>
    private lateinit var driveAuthManager: DriveAuthManager
    private lateinit var deviceTelemetryMonitor: DeviceTelemetryMonitor

    private var activeCoordinator: FifoUploadCoordinator? = null
    private lateinit var viewModelStore: ViewModelStore
    private val viewModelSeq = AtomicInteger(0)
    private val openWebSockets = CopyOnWriteArrayList<WebSocket>()

    private val recordedRequests = CopyOnWriteArrayList<CapturedHttpRequest>()
    private val requestInterceptor = AtomicReference<((CapturedHttpRequest) -> MockResponse?)?>(null)
    private val uploadSessions = ConcurrentHashMap<String, DriveUploadSession>()
    private val sessionSeq = AtomicInteger(0)
    private val folderSeq = AtomicInteger(0)

    @Volatile
    private var clockMillis: Long = BASE_TIME_MILLIS

    @BeforeEach
    fun setUp() {
        clockMillis = BASE_TIME_MILLIS
        originalsDir = File(tempDir, "originals").apply { mkdirs() }
        thumbsDir = File(tempDir, "thumbs").apply { mkdirs() }
        exportsDir = File(tempDir, "exports").apply { mkdirs() }
        presetsDir = File(tempDir, "presets").apply { mkdirs() }

        mainExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "e2e-main").apply { isDaemon = true }
        }
        mainDispatcher = mainExecutor.asCoroutineDispatcher()
        Dispatchers.setMain(mainDispatcher)

        e2eScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        viewModelStore = ViewModelStore()
        viewModelSeq.set(0)

        db = InMemoryFrameRelayDb()
        settingsDataStore = SettingsDataStore(InMemoryPreferencesDataStore())
        storageManager = EventStorageManager(
            photoDao = db.photoDao,
            eventDao = db.eventDao,
            ioDispatcher = Dispatchers.IO,
            runInTransaction = { block -> db.runInTransaction(block) },
            runClearAndVacuum = { db.clearAndVacuum() },
        )
        editPresetManager = EditPresetManager(
            presetDao = db.presetDao,
            photoDao = db.photoDao,
            presetsDir = presetsDir,
            ioDispatcher = Dispatchers.IO,
            nowMillis = { clockMillis },
        )
        editRecipeClipboard = EditRecipeClipboard()
        quickEditProcessor = QuickEditProcessor(
            lutLoader = { presetId -> editPresetManager.loadCubeLut(presetId) },
            editDispatcher = Dispatchers.Default.limitedParallelism(2),
        )
        displayBroadcaster = DisplayStateBroadcaster(nowMillis = { clockMillis })
        displayServer = LocalDisplayServer(
            broadcaster = displayBroadcaster,
            photoLookup = { id -> db.photoDao.getById(id) },
            allowedRoots = listOf(originalsDir, thumbsDir),
            scope = e2eScope,
            hostAddressProvider = { "127.0.0.1" },
            bindHost = "127.0.0.1",
        )
        usbEngine = UsbPtpEngine(ioDispatcher = Dispatchers.IO)

        recordedRequests.clear()
        requestInterceptor.set(null)
        uploadSessions.clear()
        sessionSeq.set(0)
        folderSeq.set(0)

        mockWebServer = MockWebServer()
        mockWebServer.dispatcher = createDriveDispatcher()
        mockWebServer.start()
        driveBaseUrl = mockWebServer.url("/").toString().trimEnd('/')

        okHttpClient = OkHttpClient.Builder().build()
        driveApiClient = DriveApiClient(
            okHttpClient = okHttpClient,
            baseUrl = driveBaseUrl,
            ioDispatcher = Dispatchers.IO,
        )
        resumableUploader = ResumableUploader(
            okHttpClient = okHttpClient,
            baseUrl = driveBaseUrl,
            chunkSizeBytes = ResumableUploader.MIN_CHUNK_BYTES,
            ioDispatcher = Dispatchers.IO,
        )
        tokenProvider = FakeDriveTokenProvider(initialToken = "valid-access-token")

        authStateFlow = MutableStateFlow(
            DriveAuthState.SignedIn(GoogleAccountProfile(email = "studio@framerelay.app", displayName = "Studio")),
        )
        telemetryFlow = MutableStateFlow(
            DeviceTelemetry(batteryPercent = 88, temperatureCelsius = 34.5f, isCharging = true),
        )
        driveAuthManager = mockk(relaxed = true)
        every { driveAuthManager.authState } returns authStateFlow
        deviceTelemetryMonitor = mockk(relaxed = true)
        every { deviceTelemetryMonitor.telemetry } returns telemetryFlow
    }

    @AfterEach
    fun tearDown() = runBlocking {
        activeCoordinator?.stop()
        activeCoordinator = null
        for (ws in openWebSockets) {
            runCatching { ws.close(1000, "tearDown") }
        }
        openWebSockets.clear()
        displayServer.stop()
        if (::viewModelStore.isInitialized) {
            viewModelStore.clear()
        }
        e2eScope.cancel()
        runCatching { mockWebServer.shutdown() }
        okHttpClient.connectionPool.evictAll()
        okHttpClient.dispatcher.executorService.shutdown()
        Dispatchers.resetMain()
        mainDispatcher.close()
        mainExecutor.shutdownNow()
    }

    // -------------------------------------------------------------------------
    // Scenario 1: Happy Path E2E (Auto All)
    // -------------------------------------------------------------------------
    @Test
    fun `1 happy path Auto All skips RAW, parses EXIF date, pushes live WS preview, grants 1x folder permission, uploads and serves QR SVG`() =
        runBlocking {
            val eventId = db.eventDao.insert(
                EventFolderEntity(name = "Wedding_Gala_2026", driveFolderId = null, createdAtMillis = clockMillis),
            )
            settingsDataStore.setActiveEventId(eventId)
            settingsDataStore.setUploadMode(UploadMode.AUTO_SOOC)
            settingsDataStore.setDisplaySyncMode(DisplaySyncMode.AUTO_ALL)
            displayBroadcaster.applySettings(settingsDataStore.settingsFlow.first())

            val startedServer = displayServer.start(port = 0)
            assertTrue(startedServer.isRunning)
            val wsClient = openWsClient(startedServer.port)

            val coordinator = createCoordinator()
            val previewVm = createLivePreviewViewModel(coordinator)

            withTimeout(TIMEOUT_MS) {
                wsClient.opened.await()
                val idleFrame = wsClient.messages.receive()
                assertTrue(idleFrame.contains(""""state":"IDLE""""))

                // Mock USB camera sends ObjectAdded for RAW (.ARW) + JPG (.JPG)
                val jpgBytes = syntheticJpegBytes(seed = 11, sizeBytes = 4096)
                val transport = MockPtpTransport()
                    .registerObject(
                        handle = 1001,
                        fileName = "DSC00001.ARW",
                        objectFormat = PtpConstants.FORMAT_EXIF_JPEG, // even misleading format code must be blocked
                        bytes = ByteArray(1024) { 0x1A },
                    )
                    .registerObject(
                        handle = 1002,
                        fileName = "DSC00001.JPG",
                        objectFormat = PtpConstants.FORMAT_EXIF_JPEG,
                        bytes = jpgBytes,
                    )

                // RAW must be filtered BEFORE GetObject (0 getObjectBytes calls)
                val rawEventPacket = buildObjectAddedEvent(1001)
                assertEquals(1001, PtpPacketCodec.decodeObjectAddedHandle(rawEventPacket))
                val rawCapture = usbEngine.processObjectAddedEvent(
                    eventBytes = rawEventPacket,
                    transport = transport,
                    eventId = eventId,
                    originalsDir = originalsDir,
                    thumbsDir = thumbsDir,
                    nowMillis = clockMillis,
                    exifExtractor = fixedExifExtractor("2026:12:17 19:45:10"),
                )
                assertNull(rawCapture, "RAW .ARW must be skipped before GetObject")
                assertFalse(1001 in transport.getObjectBytesCalls, "RAW must trigger 0 GetObject transfers")
                assertTrue(PtpFormatFilter.isSupportedJpg("DSC00001.JPG", PtpConstants.FORMAT_EXIF_JPEG))
                assertFalse(PtpFormatFilter.isSupportedJpg("DSC00001.ARW", PtpConstants.FORMAT_EXIF_JPEG))

                // JPG transfers atomically, parses EXIF DateTimeOriginal -> captureDateKey, writes thumb
                val jpgCapture = usbEngine.processObjectAddedEvent(
                    eventBytes = buildObjectAddedEvent(1002),
                    transport = transport,
                    eventId = eventId,
                    originalsDir = originalsDir,
                    thumbsDir = thumbsDir,
                    nowMillis = clockMillis,
                    thumbnailGenerator = ::writeSyntheticThumb,
                    exifExtractor = fixedExifExtractor("2026:12:17 19:45:10"),
                )
                assertNotNull(jpgCapture)
                assertEquals("2026-12-17", jpgCapture!!.captureDateKey)
                assertEquals(listOf(1002), transport.getObjectBytesCalls)
                assertTrue(File(jpgCapture.localFullPath).exists())
                assertNotNull(jpgCapture.thumbPath)
                assertTrue(File(jpgCapture.thumbPath!!).exists())

                // Insert into DB as PENDING (Auto All) -> Track 2A pushes preview immediately over WS
                val photoId = db.photoDao.insert(
                    PhotoItemEntity(
                        eventId = eventId,
                        fileName = jpgCapture.fileName,
                        captureDateKey = jpgCapture.captureDateKey,
                        localFullPath = jpgCapture.localFullPath,
                        thumbPath = jpgCapture.thumbPath,
                        fullFileSizeBytes = jpgCapture.fullFileSizeBytes,
                        thumbFileSizeBytes = jpgCapture.thumbFileSizeBytes,
                        exifJson = jpgCapture.exifJson,
                        uploadStatus = UploadStatus.PENDING,
                        localState = LocalStorageState.LOCAL_FULL,
                        createdAtMillis = clockMillis,
                    ),
                )
                val insertedPhoto = requireNotNull(db.photoDao.getById(photoId))
                displayBroadcaster.onPhotoCaptured(insertedPhoto)

                val generatingFrame = awaitWsMessage(wsClient.messages) { msg ->
                    msg.contains(""""id":$photoId""") && msg.contains(""""qrStatus":"GENERATING"""")
                }
                assertTrue(generatingFrame.contains(""""state":"PHOTO""""))
                assertTrue(generatingFrame.contains(""""qrSvgUrl":null"""))
                assertTrue(generatingFrame.contains(""""captureDateKey":"2026-12-17""""))

                // Kick FIFO upload -> creates Drive folder + 1x folder permission + resumable upload -> READY WS
                coordinator.drainPendingAndAwait()

                val uploadedPhoto = requireNotNull(db.photoDao.getById(photoId))
                assertEquals(UploadStatus.UPLOADED, uploadedPhoto.uploadStatus)
                assertNotNull(uploadedPhoto.driveFileId)
                assertNotNull(uploadedPhoto.driveFileUrl)

                val readyFrame = awaitWsMessage(wsClient.messages) { msg ->
                    msg.contains(""""id":$photoId""") && msg.contains(""""qrStatus":"READY"""")
                }
                assertTrue(readyFrame.contains(""""qrSvgUrl":"/api/qr/$photoId?v="""))
                assertTrue(readyFrame.contains(""""uploadStatus":"UPLOADED""""))

                // Verify LivePreviewViewModel reflects uploaded photo + Ready QR state
                val previewState = previewVm.uiState.first { state ->
                    state.selectedPhoto?.id == photoId && state.qrDisplayState is PreviewQrState.Ready
                }
                val qrReady = previewState.qrDisplayState as PreviewQrState.Ready
                assertEquals(uploadedPhoto.driveFileUrl, qrReady.url)
                assertEquals("1/500s · f/2.8 · ISO 400 · 50mm", previewState.exifSummary)

                // Verify MockWebServer received EXACTLY 1 folder permission & 0 per-file permissions & 0 DELETEs
                val folderId = requireNotNull(db.eventDao.getById(eventId)?.driveFolderId)
                val permissionCalls = recordedRequests.filter { it.path.contains("/permissions") }
                assertEquals(1, permissionCalls.size, "Must grant public reader permission EXACTLY once at folder level")
                assertEquals("POST", permissionCalls.single().method)
                assertEquals("/drive/v3/files/$folderId/permissions", permissionCalls.single().path)
                assertEquals("""{"role":"reader","type":"anyone"}""", permissionCalls.single().bodyText)
                assertTrue(recordedRequests.none { it.method == "DELETE" }, "Must NEVER issue Drive DELETE")

                // Verify HTTP /api/photo/{id} and /api/qr/{id} on live Ktor CIO server
                val baseUrl = requireNotNull(startedServer.url)
                okHttpClient.newCall(Request.Builder().url("$baseUrl/api/photo/$photoId").get().build())
                    .execute().use { resp ->
                        assertEquals(200, resp.code)
                        assertEquals("no-store", resp.header("Cache-Control"))
                        assertArrayEquals(jpgBytes, resp.body?.bytes())
                    }

                okHttpClient.newCall(Request.Builder().url("$baseUrl/api/qr/$photoId").get().build())
                    .execute().use { resp ->
                        assertEquals(200, resp.code)
                        assertTrue(resp.header("Content-Type").orEmpty().startsWith("image/svg+xml"))
                        val svg = resp.body?.string().orEmpty()
                        assertTrue(svg.contains("""fill="#FFFFFF""""), "QR quiet-zone MUST be pure #FFFFFF")
                        assertTrue(svg.contains("""fill="#09090B""""), "QR foreground MUST be #09090B")
                    }

                // Cross-check ZXing QrGenerator matrix directly
                val qrMatrix = QrGenerator.encodeMatrix(uploadedPhoto.driveFileUrl!!)
                assertTrue(qrMatrix.size >= 21)
                assertEquals(0xFFFFFFFF.toInt(), QrGenerator.QR_BACKGROUND_ARGB)
                assertEquals(0xFF09090B.toInt(), QrGenerator.QR_FOREGROUND_ARGB)
            }
        }

    // -------------------------------------------------------------------------
    // Scenario 2: All 3 Upload Modes & External Display Sync
    // -------------------------------------------------------------------------
    @Test
    fun `2 all 3 upload modes enforce AUTO_ALL, STARRED_ONLY via toggleStar, and MANUAL_ONLY via pushToTv and uploadNow`() =
        runBlocking {
            val eventId = db.eventDao.insert(
                EventFolderEntity(
                    name = "Mode_Switch_Event",
                    driveFolderId = "drv_folder_modes",
                    driveFolderUrl = "https://drive.google.com/drive/folders/drv_folder_modes",
                    createdAtMillis = clockMillis,
                ),
            )
            settingsDataStore.setActiveEventId(eventId)
            val startedServer = displayServer.start(port = 0)
            val wsClient = openWsClient(startedServer.port)

            val coordinator = createCoordinator()
            val previewVm = createLivePreviewViewModel(coordinator)

            withTimeout(TIMEOUT_MS) {
                wsClient.opened.await()
                wsClient.messages.receive() // initial IDLE

                // --- Mode 1: AUTO_ALL ---
                settingsDataStore.setUploadMode(UploadMode.AUTO_SOOC)
                settingsDataStore.setDisplaySyncMode(DisplaySyncMode.AUTO_ALL)
                displayBroadcaster.applySettings(settingsDataStore.settingsFlow.first())

                val p1 = insertCapturedPhoto(eventId, "MODE_AUTO_1.JPG", UploadStatus.PENDING, isStarred = false)
                displayBroadcaster.onPhotoCaptured(p1)
                val autoMsg = awaitWsMessage(wsClient.messages) { it.contains(""""id":${p1.id}""") }
                assertTrue(autoMsg.contains(""""syncMode":"AUTO_ALL""""))

                coordinator.drainPendingAndAwait()
                awaitWsMessage(wsClient.messages) {
                    it.contains(""""id":${p1.id}""") && it.contains(""""qrStatus":"READY"""")
                }

                // --- Mode 2: STARRED_ONLY ---
                settingsDataStore.setUploadMode(UploadMode.AUTO_SOOC)
                settingsDataStore.setDisplaySyncMode(DisplaySyncMode.STARRED_ONLY)
                displayBroadcaster.applySettings(settingsDataStore.settingsFlow.first())

                val p2 = insertCapturedPhoto(eventId, "MODE_STAR_2.JPG", UploadStatus.UNREVIEWED, isStarred = false)
                displayBroadcaster.onPhotoCaptured(p2)
                // Unstarred capture MUST NOT replace active display photo p1
                assertEquals(p1.id, displayBroadcaster.state.value.photo?.photoId)
                assertEquals(DisplaySyncMode.STARRED_ONLY, displayBroadcaster.state.value.syncMode)

                // Wait for LivePreviewViewModel to observe p2, then star via ViewModel
                previewVm.uiState.first { state -> state.filmstripPhotos.any { it.id == p2.id } }
                previewVm.toggleStar(p2.id)

                val starMsg = awaitWsMessage(wsClient.messages) {
                    it.contains(""""id":${p2.id}""") && it.contains(""""isStarred":true""")
                }
                assertTrue(starMsg.contains(""""syncMode":"STARRED_ONLY""""))
                assertTrue(db.photoDao.getById(p2.id)!!.isStarred)

                // --- Mode 3: MANUAL_ONLY (Paused / Manual) ---
                settingsDataStore.setUploadMode(UploadMode.MANUAL_QUICK_EDIT)
                displayBroadcaster.applySettings(settingsDataStore.settingsFlow.first())
                assertEquals(DisplaySyncMode.MANUAL_ONLY, displayBroadcaster.state.value.syncMode)

                val requestCountBeforeManual = recordedRequests.size
                val p3 = insertCapturedPhoto(eventId, "MODE_MANUAL_3.JPG", UploadStatus.UNREVIEWED, isStarred = false)
                displayBroadcaster.onPhotoCaptured(p3)

                // Must neither push to WS nor enqueue upload
                assertEquals(p2.id, displayBroadcaster.state.value.photo?.photoId)
                assertEquals(UploadStatus.UNREVIEWED, db.photoDao.getById(p3.id)!!.uploadStatus)
                assertEquals(requestCountBeforeManual, recordedRequests.size)

                // Explicit pushToTv pushes p3 to WS without uploading
                previewVm.uiState.first { state -> state.filmstripPhotos.any { it.id == p3.id } }
                previewVm.pushToTv(p3.id)
                val manualPushMsg = awaitWsMessage(wsClient.messages) {
                    it.contains(""""id":${p3.id}""") && it.contains(""""qrStatus":"GENERATING"""")
                }
                assertTrue(manualPushMsg.contains(""""syncMode":"MANUAL_ONLY""""))
                assertEquals(UploadStatus.UNREVIEWED, db.photoDao.getById(p3.id)!!.uploadStatus)
                assertEquals(requestCountBeforeManual, recordedRequests.size)

                // Explicit uploadNow enqueues & uploads p3 -> WS transitions to READY
                previewVm.uploadNow(p3.id)
                db.photoDao.observeByEventNewestFirst(eventId).first { list ->
                    list.firstOrNull { it.id == p3.id }?.uploadStatus == UploadStatus.UPLOADED
                }
                val manualReadyMsg = awaitWsMessage(wsClient.messages) {
                    it.contains(""""id":${p3.id}""") && it.contains(""""qrStatus":"READY"""")
                }
                assertTrue(manualReadyMsg.contains(""""qrSvgUrl":"/api/qr/${p3.id}?v="""))
            }
        }

    // -------------------------------------------------------------------------
    // Scenario 3: Offline Tether Mode (Zero-Internet)
    // -------------------------------------------------------------------------
    @Test
    fun `3 offline tether mode captures, previews, and broadcasts over WS with QR hidden and 404 on QR endpoint`() =
        runBlocking {
            val eventId = db.eventDao.insert(
                EventFolderEntity(name = "Offline_Field_Event", createdAtMillis = clockMillis),
            )
            settingsDataStore.setActiveEventId(eventId)
            settingsDataStore.setOfflineTetherMode(true)
            authStateFlow.value = DriveAuthState.OfflineMode
            tokenProvider.currentToken = null
            tokenProvider.refreshResult = null
            displayBroadcaster.applySettings(settingsDataStore.settingsFlow.first())

            val startedServer = displayServer.start(port = 0)
            val wsClient = openWsClient(startedServer.port)
            val coordinator = createCoordinator()
            val previewVm = createLivePreviewViewModel(coordinator)

            withTimeout(TIMEOUT_MS) {
                wsClient.opened.await()
                val initialOfflineMsg = wsClient.messages.receive()
                assertTrue(initialOfflineMsg.contains(""""offlineMode":true"""))
                assertTrue(initialOfflineMsg.contains(""""showQrPanel":false"""))
                assertTrue(initialOfflineMsg.contains(""""qrStatus":"HIDDEN_OFFLINE""""))

                val jpgBytes = syntheticJpegBytes(seed = 33, sizeBytes = 2048)
                val transport = MockPtpTransport().registerObject(
                    handle = 3001,
                    fileName = "OFFLINE_001.JPG",
                    objectFormat = PtpConstants.FORMAT_EXIF_JPEG,
                    bytes = jpgBytes,
                )
                val captured = requireNotNull(
                    usbEngine.processObjectAddedEvent(
                        eventBytes = buildObjectAddedEvent(3001),
                        transport = transport,
                        eventId = eventId,
                        originalsDir = originalsDir,
                        thumbsDir = thumbsDir,
                        nowMillis = clockMillis,
                        thumbnailGenerator = ::writeSyntheticThumb,
                        exifExtractor = fixedExifExtractor("2026:12:17 20:00:00"),
                    ),
                )

                val photoId = db.photoDao.insert(
                    PhotoItemEntity(
                        eventId = eventId,
                        fileName = captured.fileName,
                        captureDateKey = captured.captureDateKey,
                        localFullPath = captured.localFullPath,
                        thumbPath = captured.thumbPath,
                        fullFileSizeBytes = captured.fullFileSizeBytes,
                        thumbFileSizeBytes = captured.thumbFileSizeBytes,
                        exifJson = captured.exifJson,
                        uploadStatus = UploadStatus.UNREVIEWED,
                        localState = LocalStorageState.LOCAL_FULL,
                        createdAtMillis = clockMillis,
                    ),
                )
                displayBroadcaster.onPhotoCaptured(requireNotNull(db.photoDao.getById(photoId)))

                val wsFrame = awaitWsMessage(wsClient.messages) { it.contains(""""id":$photoId""") }
                assertTrue(wsFrame.contains(""""offlineMode":true"""))
                assertTrue(wsFrame.contains(""""showQrPanel":false"""))
                assertTrue(wsFrame.contains(""""qrStatus":"HIDDEN_OFFLINE""""))
                assertTrue(wsFrame.contains(""""qrSvgUrl":null"""))

                // HTTP /api/photo works offline; /api/qr returns 404
                val baseUrl = requireNotNull(startedServer.url)
                okHttpClient.newCall(Request.Builder().url("$baseUrl/api/photo/$photoId").get().build())
                    .execute().use { resp ->
                        assertEquals(200, resp.code)
                        assertArrayEquals(jpgBytes, resp.body?.bytes())
                    }
                okHttpClient.newCall(Request.Builder().url("$baseUrl/api/qr/$photoId").get().build())
                    .execute().use { resp ->
                        assertEquals(404, resp.code)
                    }

                // LivePreviewViewModel exposes PreviewQrState.HiddenOffline and blocks uploadNow gracefully
                val previewState = previewVm.uiState.first {
                    it.selectedPhoto?.id == photoId && it.isOfflineMode
                }
                assertEquals(PreviewQrState.HiddenOffline, previewState.qrDisplayState)

                previewVm.uploadNow(photoId)
                val afterAttempt = previewVm.uiState.first { it.snackbarMessage != null }
                assertTrue(afterAttempt.snackbarMessage!!.contains("Mode Offline", ignoreCase = true))
                assertEquals(0, recordedRequests.size, "Zero network calls permitted in Offline Tether Mode")
            }
        }

    // -------------------------------------------------------------------------
    // Scenario 4: F1 — Signal Drop & Resumable Chunking
    // -------------------------------------------------------------------------
    @Test
    fun `4 F1 mid-upload 503 drops chunk 2, releases slot immediately, triggers backoff and WorkManager fallback, and resumes from exact offset`() =
        runBlocking {
            // Verify full UploadBackoffPolicy schedule (5s -> 15s -> 30s cap)
            assertEquals(5_000L, UploadBackoffPolicy.delayForAttempt(1))
            assertEquals(15_000L, UploadBackoffPolicy.delayForAttempt(2))
            assertEquals(30_000L, UploadBackoffPolicy.delayForAttempt(3))
            assertEquals(30_000L, UploadBackoffPolicy.delayForAttempt(4))

            val eventId = db.eventDao.insert(
                EventFolderEntity(
                    name = "F1_Signal_Drop",
                    driveFolderId = "drv_folder_f1",
                    createdAtMillis = clockMillis,
                ),
            )

            // 600 KiB file -> 3 chunks at MIN_CHUNK_BYTES (256 KiB + 256 KiB + 88 KiB)
            val totalBytes = 600 * 1024
            val p1 = insertCapturedPhoto(
                eventId = eventId,
                fileName = "F1_CHUNKED.JPG",
                status = UploadStatus.PENDING,
                sizeBytes = totalBytes,
            )

            val droppedChunk2Once = AtomicInteger(0)
            requestInterceptor.set { req ->
                if (req.method == "PUT" &&
                    req.contentRange == "bytes 262144-524287/$totalBytes" &&
                    droppedChunk2Once.compareAndSet(0, 1)
                ) {
                    MockResponse()
                        .setResponseCode(503)
                        .setBody("""{"error":{"message":"Simulated 4G signal drop"}}""")
                } else {
                    null
                }
            }

            val backoffDelays = CopyOnWriteArrayList<Long>()
            val workFallbackCount = AtomicInteger(0)
            val backoffEntered = CompletableDeferred<Long>()
            val releaseBackoff = CompletableDeferred<Unit>()

            val coordinator = createCoordinator(
                delayFn = { ms ->
                    backoffDelays.add(ms)
                    backoffEntered.complete(ms)
                    releaseBackoff.await()
                },
                onScheduleWorkFallback = { workFallbackCount.incrementAndGet() },
            )

            withTimeout(TIMEOUT_MS) {
                coordinator.kick()

                // Wait until chunk 2 drops with 503 and enters backoff
                val firstBackoffMs = backoffEntered.await()
                assertEquals(5_000L, firstBackoffMs)
                assertEquals(1, workFallbackCount.get(), "WorkManager fallback must be scheduled on 503")

                // Photo 1 must be FAILED with sessionUri & 262,144 confirmed bytes, and slot released immediately
                val failedP1 = requireNotNull(db.photoDao.getById(p1.id))
                assertEquals(UploadStatus.FAILED, failedP1.uploadStatus)
                assertNotNull(failedP1.uploadSessionUri)
                assertEquals(262_144L, failedP1.uploadedBytes)
                assertEquals(1, failedP1.retryCount)
                coordinator.poolState.first { p1.id !in it.activeUploads }

                // Prove slot is unblocked while p1 waits on backoff: p2 uploads cleanly right away!
                val p2 = insertCapturedPhoto(
                    eventId = eventId,
                    fileName = "F1_FAST_SECOND.JPG",
                    status = UploadStatus.PENDING,
                    sizeBytes = 2048,
                )
                coordinator.kick()
                db.photoDao.observeByEventNewestFirst(eventId).first { list ->
                    list.firstOrNull { it.id == p2.id }?.uploadStatus == UploadStatus.UPLOADED
                }

                // Release backoff -> p1 probes offset and resumes ONLY remaining chunks (262144..614399)
                releaseBackoff.complete(Unit)
                db.photoDao.observeByEventNewestFirst(eventId).first { list ->
                    list.firstOrNull { it.id == p1.id }?.uploadStatus == UploadStatus.UPLOADED
                }

                val uploadedP1 = requireNotNull(db.photoDao.getById(p1.id))
                assertEquals(UploadStatus.UPLOADED, uploadedP1.uploadStatus)
                assertNull(uploadedP1.uploadSessionUri)
                assertEquals(totalBytes.toLong(), uploadedP1.uploadedBytes)

                // Verify PUT bytes */614400 offset probe occurred and chunk 1 (bytes 0-262143) was sent ONLY ONCE!
                val p1SessionPath = requireNotNull(failedP1.uploadSessionUri).substringAfter(driveBaseUrl)
                val p1Puts = recordedRequests.filter { it.method == "PUT" && it.path == p1SessionPath }
                val ranges = p1Puts.map { it.contentRange }
                assertTrue("bytes */$totalBytes" in ranges, "Resume MUST probe exact server offset")
                assertEquals(
                    1,
                    ranges.count { it == "bytes 0-262143/$totalBytes" },
                    "Chunk 1 must NEVER be re-uploaded on resume",
                )
                assertEquals(
                    2,
                    ranges.count { it == "bytes 262144-524287/$totalBytes" },
                    "Chunk 2: 1 failed attempt + 1 resumed success",
                )
                assertEquals(1, ranges.count { it == "bytes 524288-614399/$totalBytes" })
            }
        }

    // -------------------------------------------------------------------------
    // Scenario 5: F2 — USB Disconnect & MSC vs MTP Mode
    // -------------------------------------------------------------------------
    @Test
    fun `5 F2 detects MSC vs MTP interface classes with vendor hints and terminates capture loop cleanly on USB disconnect`() =
        runBlocking {
            // Part A: MSC vs MTP / PTP detection & all vendor PC Remote recovery hints
            assertEquals(
                UsbModeAssessment.MASS_STORAGE_DETECTED,
                UsbDeviceMonitor.assessInterfaceClasses(listOf(PtpConstants.USB_CLASS_MASS_STORAGE)),
            )
            assertEquals(
                UsbModeAssessment.PTP_READY,
                UsbDeviceMonitor.assessInterfaceClasses(listOf(PtpConstants.USB_CLASS_STILL_IMAGE)),
            )
            assertEquals(
                UsbModeAssessment.PTP_READY,
                UsbDeviceMonitor.assessInterfaceClasses(
                    listOf(PtpConstants.USB_CLASS_MASS_STORAGE, PtpConstants.USB_CLASS_STILL_IMAGE),
                ),
            )
            assertEquals(
                UsbModeAssessment.UNSUPPORTED,
                UsbDeviceMonitor.assessInterfaceClasses(listOf(3)),
            )

            assertEquals(CameraVendorProfile.SONY, CameraVendorProfile.fromVendorId(0x054C))
            assertEquals(CameraVendorProfile.CANON, CameraVendorProfile.fromVendorId(0x04A9))
            assertEquals(CameraVendorProfile.NIKON, CameraVendorProfile.fromVendorId(0x04B0))
            assertEquals(CameraVendorProfile.FUJIFILM, CameraVendorProfile.fromVendorId(0x04CB))
            for (profile in CameraVendorProfile.ALL + CameraVendorProfile.GENERIC) {
                assertTrue(profile.pcRemoteHint.isNotBlank(), "Missing hint for ${profile.name}")
            }

            // Part B1: Simulated ENODEV disconnect mid-stream during UsbPtpEngine.startCaptureLoop
            val eventId = db.eventDao.insert(EventFolderEntity(name = "F2_Usb_Event", createdAtMillis = clockMillis))
            val transport = MockPtpTransport().registerObject(
                handle = 5001,
                fileName = "BEFORE_UNPLUG.JPG",
                objectFormat = PtpConstants.FORMAT_EXIF_JPEG,
                bytes = syntheticJpegBytes(seed = 51, sizeBytes = 1024),
            )
            transport.enqueueEvent { buildObjectAddedEvent(5001) }
            transport.enqueueEvent { throw IOException("ENODEV: USB OTG camera disconnected") }

            val collectorStarted = CompletableDeferred<Unit>()
            val capturedDeferred = CompletableDeferred<String>()
            val disconnectError = CompletableDeferred<Throwable>()
            val collectorJob = e2eScope.launch {
                val event = usbEngine.capturedPhotos
                    .onSubscription { collectorStarted.complete(Unit) }
                    .first()
                capturedDeferred.complete(event.fileName)
            }

            val instantProfile = CameraVendorProfile.SONY.copy(objectAddedDelayMs = 0L)
            withTimeout(TIMEOUT_MS) {
                collectorStarted.await()
                val loopJob = usbEngine.startCaptureLoop(
                    scope = e2eScope,
                    transport = transport,
                    vendorProfile = instantProfile,
                    eventId = eventId,
                    originalsDir = originalsDir,
                    thumbsDir = thumbsDir,
                    clock = { clockMillis },
                    exifExtractor = fixedExifExtractor("2026:12:17 21:00:00"),
                    onError = { err -> disconnectError.complete(err) },
                )

                val capturedName = capturedDeferred.await()
                val err = disconnectError.await()
                loopJob.join()
                collectorJob.join()

                assertEquals("BEFORE_UNPLUG.JPG", capturedName)
                assertTrue(err is IOException)
                assertTrue(err.message.orEmpty().contains("ENODEV"))
                assertFalse(loopJob.isActive)
            }

            // Part B2: Real UsbBulkPtpTransport closed cleanly while startCaptureLoop polls null
            val connection = mockk<UsbDeviceConnection>(relaxed = true)
            val usbInterface = mockk<UsbInterface>(relaxed = true)
            val bulkOut = mockk<UsbEndpoint>(relaxed = true)
            val bulkIn = mockk<UsbEndpoint>(relaxed = true)
            val interruptIn = mockk<UsbEndpoint>(relaxed = true)
            every { bulkIn.maxPacketSize } returns 512
            every { interruptIn.maxPacketSize } returns 64

            val okResp = buildResponseContainer(PtpConstants.RESP_OK, transactionId = 0)
            every { connection.bulkTransfer(bulkOut, any(), any(), any(), any()) } answers { arg<Int>(3) }
            every { connection.bulkTransfer(bulkIn, any(), any(), any()) } answers {
                val dest = arg<ByteArray>(1)
                okResp.copyInto(dest)
                okResp.size
            }
            val polledOnce = CompletableDeferred<Unit>()
            lateinit var bulkTransport: UsbBulkPtpTransport
            every { connection.bulkTransfer(interruptIn, any(), any(), any()) } answers {
                // Simulate cable detach: transport closes and returns -1 (mapped to null)
                bulkTransport.close()
                polledOnce.complete(Unit)
                -1
            }

            bulkTransport = UsbBulkPtpTransport(connection, usbInterface, bulkOut, bulkIn, interruptIn)
            var bulkError: Throwable? = null
            val bulkLoopJob = usbEngine.startCaptureLoop(
                scope = e2eScope,
                transport = bulkTransport,
                vendorProfile = instantProfile,
                eventId = eventId,
                originalsDir = originalsDir,
                thumbsDir = thumbsDir,
                onError = { bulkError = it },
            )

            withTimeout(TIMEOUT_MS) {
                polledOnce.await()
                bulkLoopJob.join()
                assertTrue(bulkTransport.isClosed)
                assertNull(bulkError, "Closed UsbBulkPtpTransport must exit loop cleanly without error")
            }
        }

    // -------------------------------------------------------------------------
    // Scenario 6: F3 — Drive Auth 401 / Rate Limit 429 / Quota 403
    // -------------------------------------------------------------------------
    @Test
    fun `6 F3 handles 401 auth pause and recovery, 429 Retry-After backoff success, and 403 quota pause with autoCleanupSuppressed`() =
        runBlocking {
            val eventId = db.eventDao.insert(
                EventFolderEntity(
                    name = "F3_Drive_Errors",
                    driveFolderId = "drv_folder_f3",
                    createdAtMillis = clockMillis,
                ),
            )

            val recordedDelays = CopyOnWriteArrayList<Long>()
            val workFallbackCalls = AtomicInteger(0)
            val coordinator = createCoordinator(
                delayFn = { ms -> recordedDelays.add(ms) },
                onScheduleWorkFallback = { workFallbackCalls.incrementAndGet() },
            )

            withTimeout(TIMEOUT_MS) {
                // --- Sub-case A: HTTP 401 + failed refresh -> AuthExpired pause -> re-auth + resume ---
                val pAuth = insertCapturedPhoto(eventId, "F3_AUTH_401.JPG", UploadStatus.PENDING)
                tokenProvider.currentToken = "expired-token"
                tokenProvider.refreshResult = null
                requestInterceptor.set { req ->
                    if (req.authorization == "Bearer expired-token") {
                        MockResponse().setResponseCode(401).setBody("""{"error":{"message":"Invalid Credentials"}}""")
                    } else {
                        null
                    }
                }

                coordinator.drainPendingAndAwait()
                val pausedAuthState = coordinator.poolState.value
                assertTrue(pausedAuthState.isPaused)
                assertEquals(UploadPoolError.AuthExpired, pausedAuthState.poolError)
                assertFalse(pausedAuthState.autoCleanupSuppressed)
                val failedAuth = requireNotNull(db.photoDao.getById(pAuth.id))
                assertEquals(UploadStatus.FAILED, failedAuth.uploadStatus)
                assertEquals(0, failedAuth.retryCount, "401 must not burn retry budget")

                // Re-authenticate & resume -> completes UPLOADED with new Bearer token
                tokenProvider.currentToken = "reauth-fresh-token"
                requestInterceptor.set(null)
                assertEquals(1, coordinator.retryFailed())
                coordinator.resume()
                coordinator.drainPendingAndAwait()

                assertEquals(UploadStatus.UPLOADED, db.photoDao.getById(pAuth.id)!!.uploadStatus)
                assertFalse(coordinator.poolState.value.isPaused)
                assertEquals(UploadPoolError.None, coordinator.poolState.value.poolError)
                assertTrue(recordedRequests.any { it.authorization == "Bearer reauth-fresh-token" })

                // --- Sub-case B: HTTP 429 with Retry-After: 8 -> honors server backoff & succeeds ---
                val pRate = insertCapturedPhoto(eventId, "F3_RATE_429.JPG", UploadStatus.PENDING)
                val fail429Once = AtomicInteger(0)
                requestInterceptor.set { req ->
                    if (req.method == "POST" &&
                        req.path.startsWith("/upload/drive/v3/files") &&
                        fail429Once.compareAndSet(0, 1)
                    ) {
                        MockResponse()
                            .setResponseCode(429)
                            .addHeader("Retry-After", "8")
                            .setBody("""{"error":{"message":"Rate Limit Exceeded"}}""")
                    } else {
                        null
                    }
                }

                coordinator.kick()
                db.photoDao.observeByEventNewestFirst(eventId).first { list ->
                    list.firstOrNull { it.id == pRate.id }?.uploadStatus == UploadStatus.UPLOADED
                }
                assertTrue(8_000L in recordedDelays, "429 Retry-After: 8 must drive >= 8,000 ms backoff")
                assertTrue(workFallbackCalls.get() >= 1)

                // --- Sub-case C: HTTP 403 storageQuotaExceeded -> DriveQuotaFull + autoCleanupSuppressed ---
                val pQuota = insertCapturedPhoto(eventId, "F3_QUOTA_403.JPG", UploadStatus.PENDING)
                requestInterceptor.set { req ->
                    if (req.method == "POST" && req.path.startsWith("/upload/drive/v3/files")) {
                        MockResponse()
                            .setResponseCode(403)
                            .setBody(
                                """{"error":{"code":403,"message":"Drive full","errors":[{"domain":"global","reason":"storageQuotaExceeded"}]}}""",
                            )
                    } else {
                        null
                    }
                }

                coordinator.drainPendingAndAwait()
                val quotaState = coordinator.poolState.value
                assertTrue(quotaState.isPaused)
                assertEquals(UploadPoolError.DriveQuotaFull, quotaState.poolError)
                assertTrue(quotaState.autoCleanupSuppressed, "Quota full MUST suppress auto-cleanup")
                assertTrue(coordinator.isAutoCleanupSuppressed)
                val quotaPhoto = requireNotNull(db.photoDao.getById(pQuota.id))
                assertEquals(LocalStorageState.LOCAL_FULL, quotaPhoto.localState)
                assertTrue(File(quotaPhoto.localFullPath!!).exists(), "Local file MUST remain intact on quota full")
            }
        }

    // -------------------------------------------------------------------------
    // Scenario 7: F4 — Burst Shooting Stress + FIFO 3-Slot + Non-Blocking Culling
    // -------------------------------------------------------------------------
    @Test
    fun `7 F4 15-shot burst caps concurrency at 3 in strict FIFO order, preserves non-blocking filmstrip culling, and cancels rejected pending photo`() =
        runBlocking {
            val eventId = db.eventDao.insert(
                EventFolderEntity(
                    name = "F4_Burst_15",
                    driveFolderId = "drv_folder_f4",
                    createdAtMillis = clockMillis,
                ),
            )
            settingsDataStore.setActiveEventId(eventId)

            val coordinator = createCoordinator()
            val previewVm = createLivePreviewViewModel(coordinator)

            withTimeout(TIMEOUT_MS) {
                val transport = MockPtpTransport()
                val capturedIds = mutableListOf<Long>()

                // Capture shot #1 first and disable Auto-Advance on LivePreviewViewModel
                val firstHandle = 7001
                transport.registerObject(
                    handle = firstHandle,
                    fileName = "BURST_0001.JPG",
                    objectFormat = PtpConstants.FORMAT_EXIF_JPEG,
                    bytes = syntheticJpegBytes(seed = 1, sizeBytes = 1024),
                )
                val firstCaptured = requireNotNull(
                    usbEngine.processObjectAddedEvent(
                        eventBytes = buildObjectAddedEvent(firstHandle),
                        transport = transport,
                        eventId = eventId,
                        originalsDir = originalsDir,
                        thumbsDir = thumbsDir,
                        nowMillis = BASE_TIME_MILLIS + 100L,
                        thumbnailGenerator = ::writeSyntheticThumb,
                        exifExtractor = fixedExifExtractor("2026:12:17 22:00:01"),
                    ),
                )
                val firstId = db.photoDao.insert(
                    PhotoItemEntity(
                        eventId = eventId,
                        fileName = firstCaptured.fileName,
                        captureDateKey = firstCaptured.captureDateKey,
                        localFullPath = firstCaptured.localFullPath,
                        thumbPath = firstCaptured.thumbPath,
                        fullFileSizeBytes = firstCaptured.fullFileSizeBytes,
                        thumbFileSizeBytes = firstCaptured.thumbFileSizeBytes,
                        exifJson = firstCaptured.exifJson,
                        uploadStatus = UploadStatus.UNREVIEWED,
                        localState = LocalStorageState.LOCAL_FULL,
                        createdAtMillis = BASE_TIME_MILLIS + 100L,
                    ),
                )
                capturedIds.add(firstId)

                previewVm.uiState.first { it.selectedPhoto?.id == firstId }
                previewVm.setAutoAdvance(false)
                previewVm.uiState.first { !it.autoAdvance }

                // Fire remaining 14 consecutive burst shots (total 15)
                for (index in 2..15) {
                    val handle = 7000 + index
                    val ts = BASE_TIME_MILLIS + index * 100L
                    transport.registerObject(
                        handle = handle,
                        fileName = "BURST_%04d.JPG".format(Locale.ROOT, index),
                        objectFormat = PtpConstants.FORMAT_EXIF_JPEG,
                        bytes = syntheticJpegBytes(seed = index, sizeBytes = 1024),
                    )
                    val ev = requireNotNull(
                        usbEngine.processObjectAddedEvent(
                            eventBytes = buildObjectAddedEvent(handle),
                            transport = transport,
                            eventId = eventId,
                            originalsDir = originalsDir,
                            thumbsDir = thumbsDir,
                            nowMillis = ts,
                            thumbnailGenerator = ::writeSyntheticThumb,
                            exifExtractor = fixedExifExtractor("2026:12:17 22:00:%02d".format(Locale.ROOT, index)),
                        ),
                    )
                    val id = db.photoDao.insert(
                        PhotoItemEntity(
                            eventId = eventId,
                            fileName = ev.fileName,
                            captureDateKey = ev.captureDateKey,
                            localFullPath = ev.localFullPath,
                            thumbPath = ev.thumbPath,
                            fullFileSizeBytes = ev.fullFileSizeBytes,
                            thumbFileSizeBytes = ev.thumbFileSizeBytes,
                            exifJson = ev.exifJson,
                            uploadStatus = UploadStatus.UNREVIEWED,
                            localState = LocalStorageState.LOCAL_FULL,
                            createdAtMillis = ts,
                        ),
                    )
                    capturedIds.add(id)
                }

                // Auto-Advance OFF: active photo stays locked on shot #1 while filmstrip & unreviewedCount reach 15
                val burstPreviewState = previewVm.uiState.first {
                    it.filmstripPhotos.size == 15 && it.unreviewedCount == 15
                }
                assertEquals(firstId, burstPreviewState.selectedPhoto?.id, "Auto-Advance OFF must never hijack selection")
                assertEquals(15, burstPreviewState.unreviewedCount)

                // Enqueue all 15 to PENDING, then cancel shot #15 via LivePreviewViewModel.rejectAndCancelQueue()
                db.photoDao.enqueueBatchForUpload(capturedIds)
                val rejectedPhotoId = capturedIds.last()
                previewVm.rejectAndCancelQueue(rejectedPhotoId)

                previewVm.uiState.first { state ->
                    state.filmstripPhotos.size == 14 && state.filmstripPhotos.none { it.id == rejectedPhotoId }
                }
                val rejectedRow = requireNotNull(db.photoDao.getById(rejectedPhotoId))
                assertEquals(UploadStatus.REJECTED, rejectedRow.uploadStatus)
                assertEquals(LocalStorageState.LOCAL_TRASH, rejectedRow.localState)

                // Track real HTTP concurrency in MockWebServer (barrier on first 3 PUTs proves concurrency hits 3 & never exceeds 3)
                val currentConcurrent = AtomicInteger(0)
                val peakConcurrent = AtomicInteger(0)
                val putCounter = AtomicInteger(0)
                val firstThreeGate = CountDownLatch(3)
                val uploadedFileNames = CopyOnWriteArrayList<String>()

                requestInterceptor.set { req ->
                    if (req.method == "PUT" && req.path.startsWith("/upload/session/")) {
                        val active = currentConcurrent.incrementAndGet()
                        peakConcurrent.accumulateAndGet(active, ::maxOf)
                        try {
                            if (putCounter.incrementAndGet() <= 3) {
                                firstThreeGate.countDown()
                                firstThreeGate.await(5, TimeUnit.SECONDS)
                            }
                            val sessionId = req.path.substringAfterLast('/')
                            uploadSessions[sessionId]?.let { uploadedFileNames.add(it.fileName) }
                            null // fall through to standard resumable handler
                        } finally {
                            currentConcurrent.decrementAndGet()
                        }
                    } else {
                        null
                    }
                }

                db.resetClaimedUploadOrder()
                coordinator.drainPendingAndAwait()

                assertEquals(3, peakConcurrent.get(), "Semaphore(3) must reach 3 and NEVER exceed 3 concurrent uploads")
                val expectedFifoIds = capturedIds.dropLast(1)
                assertEquals(expectedFifoIds, db.claimedUploadOrder, "Uploads must be claimed in strict FIFO order")
                assertEquals(14, uploadedFileNames.size)
                assertFalse("BURST_0015.JPG" in uploadedFileNames, "Rejected PENDING photo must NEVER be uploaded")

                for (id in expectedFifoIds) {
                    assertEquals(UploadStatus.UPLOADED, db.photoDao.getById(id)!!.uploadStatus)
                }
                assertEquals(UploadStatus.REJECTED, db.photoDao.getById(rejectedPhotoId)!!.uploadStatus)
            }
        }

    // -------------------------------------------------------------------------
    // Scenario 8: F5 — Cache, Select-by-Date, Safety Lock & Trash Lifecycle
    // -------------------------------------------------------------------------
    @Test
    fun `8 F5 enforces Keep-Pin immunity, 1-tap Select-by-Date THUMB_ONLY keeping WS and QR alive, Safety Lock, Trash restore and 24h purge, with ZERO Drive deletes`() =
        runBlocking {
            val unlockedEventId = db.eventDao.insert(
                EventFolderEntity(
                    name = "F5_Unlocked",
                    driveFolderId = "drv_folder_f5_open",
                    isLocked = false,
                    createdAtMillis = clockMillis,
                ),
            )
            val lockedEventId = db.eventDao.insert(
                EventFolderEntity(
                    name = "F5_Locked_VIP",
                    driveFolderId = "drv_folder_f5_vip",
                    isLocked = true,
                    createdAtMillis = clockMillis + 10L,
                ),
            )
            settingsDataStore.setActiveEventId(unlockedEventId)

            val startedServer = displayServer.start(port = 0)
            val coordinator = createCoordinator()
            val galleryVm = createGalleryViewModel(coordinator)

            withTimeout(TIMEOUT_MS) {
                // Seed photos on 2026-12-17 and 2026-12-16
                val p1Pin = insertCapturedPhoto(
                    eventId = unlockedEventId,
                    fileName = "P1_PIN.JPG",
                    status = UploadStatus.UPLOADED,
                    captureDateKey = "2026-12-17",
                    sizeBytes = 10_000,
                    driveFileUrl = "https://drive.google.com/file/d/drv_p1/view",
                )
                val p2Delete = insertCapturedPhoto(
                    eventId = unlockedEventId,
                    fileName = "P2_DEL.JPG",
                    status = UploadStatus.UPLOADED,
                    captureDateKey = "2026-12-17",
                    sizeBytes = 20_000,
                    driveFileUrl = "https://drive.google.com/file/d/drv_p2/view",
                )
                val p3Pending = insertCapturedPhoto(
                    eventId = unlockedEventId,
                    fileName = "P3_PENDING.JPG",
                    status = UploadStatus.PENDING,
                    captureDateKey = "2026-12-17",
                    sizeBytes = 15_000,
                )
                val p4Uploading = insertCapturedPhoto(
                    eventId = unlockedEventId,
                    fileName = "P4_UPLOADING.JPG",
                    status = UploadStatus.UPLOADING,
                    captureDateKey = "2026-12-17",
                    sizeBytes = 12_000,
                )
                val p5OtherDate = insertCapturedPhoto(
                    eventId = unlockedEventId,
                    fileName = "P5_DEC16.JPG",
                    status = UploadStatus.UPLOADED,
                    captureDateKey = "2026-12-16",
                    sizeBytes = 18_000,
                    driveFileUrl = "https://drive.google.com/file/d/drv_p5/view",
                )
                val p6LockedEvent = insertCapturedPhoto(
                    eventId = lockedEventId,
                    fileName = "P6_LOCKED.JPG",
                    status = UploadStatus.UPLOADED,
                    captureDateKey = "2026-12-17",
                    sizeBytes = 25_000,
                    driveFileUrl = "https://drive.google.com/file/d/drv_p6/view",
                )

                // Wait for GalleryViewModel to observe active event and both date groups
                galleryVm.uiState.first { state ->
                    state.activeEvent?.id == unlockedEventId && state.dateGroups.size == 2
                }

                // 1. Pin P1 via GalleryViewModel -> KEPT_PINNED
                galleryVm.enterSelectionMode(p1Pin.id)
                galleryVm.uiState.first { p1Pin.id in it.selectedPhotoIds }
                galleryVm.togglePinSelected()
                galleryVm.uiState.first { !it.isBusy && it.storageBreakdown.keptBytes == 10_000L }
                assertEquals(LocalStorageState.KEPT_PINNED, db.photoDao.getById(p1Pin.id)!!.localState)

                // Display P2 before local delete
                displayBroadcaster.pushPhotoToDisplay(p2Delete)

                // 2. 1-tap Pilih Tanggal ("2026-12-17") -> deleteLocalSelected()
                galleryVm.toggleSelectDate("2026-12-17")
                galleryVm.uiState.first { it.selectedPhotoIds == setOf(p1Pin.id, p2Delete.id, p3Pending.id, p4Uploading.id) }
                galleryVm.deleteLocalSelected()
                galleryVm.uiState.first {
                    !it.isBusy && db.photoDao.getById(p2Delete.id)?.localState == LocalStorageState.THUMB_ONLY
                }

                // P2 full JPG deleted on disk, converted to THUMB_ONLY, thumbPath + driveFileUrl preserved
                val p2After = requireNotNull(db.photoDao.getById(p2Delete.id))
                assertEquals(LocalStorageState.THUMB_ONLY, p2After.localState)
                assertNull(p2After.localFullPath)
                assertEquals(0L, p2After.fullFileSizeBytes)
                assertNotNull(p2After.thumbPath)
                assertTrue(File(p2After.thumbPath!!).exists())
                assertEquals("https://drive.google.com/file/d/drv_p2/view", p2After.driveFileUrl)
                assertFalse(File(p2Delete.localFullPath!!).exists(), "P2 full JPG must be removed from disk")

                // Live LocalDisplayServer MUST still serve /api/photo/{p2} (via thumb fallback) & /api/qr/{p2}
                val baseUrl = requireNotNull(startedServer.url)
                okHttpClient.newCall(Request.Builder().url("$baseUrl/api/photo/${p2Delete.id}").get().build())
                    .execute().use { resp ->
                        assertEquals(200, resp.code)
                        assertArrayEquals(File(p2After.thumbPath!!).readBytes(), resp.body?.bytes())
                    }
                okHttpClient.newCall(Request.Builder().url("$baseUrl/api/qr/${p2Delete.id}").get().build())
                    .execute().use { resp ->
                        assertEquals(200, resp.code)
                        assertTrue(resp.body?.string().orEmpty().contains("""fill="#FFFFFF""""))
                    }

                // Safety Lock: P1 (KEPT_PINNED), P3 (PENDING), P4 (UPLOADING), P5 (other date) untouched
                assertEquals(LocalStorageState.KEPT_PINNED, db.photoDao.getById(p1Pin.id)!!.localState)
                assertTrue(File(p1Pin.localFullPath!!).exists())
                assertEquals(LocalStorageState.LOCAL_FULL, db.photoDao.getById(p3Pending.id)!!.localState)
                assertTrue(File(p3Pending.localFullPath!!).exists())
                assertEquals(LocalStorageState.LOCAL_FULL, db.photoDao.getById(p4Uploading.id)!!.localState)
                assertTrue(File(p4Uploading.localFullPath!!).exists())
                assertEquals(LocalStorageState.LOCAL_FULL, db.photoDao.getById(p5OtherDate.id)!!.localState)

                // 3. cleanUploadedToThumbOnly(keepLastN = 0) cleans P5 only; P1 (Pinned) & P6 (Locked Event) immune
                val cleanResult = storageManager.cleanUploadedToThumbOnly(keepLastN = 0)
                assertEquals(listOf(p5OtherDate.id), cleanResult.convertedToThumbOnlyIds)
                assertEquals(18_000L, cleanResult.freedBytes)
                assertEquals(LocalStorageState.KEPT_PINNED, db.photoDao.getById(p1Pin.id)!!.localState)
                assertEquals(LocalStorageState.LOCAL_FULL, db.photoDao.getById(p6LockedEvent.id)!!.localState)
                assertTrue(File(p6LockedEvent.localFullPath!!).exists())

                // 4. resetAndVacuumDb MUST refuse while P4 is UPLOADING in DB
                val refusedVacuum = storageManager.resetAndVacuumDb(activeUploadingCount = 0)
                assertTrue(refusedVacuum.isFailure, "resetAndVacuumDb must refuse while UPLOADING > 0 in DB")
                assertEquals(0, db.vacuumCount)

                // 5. Trash Lifecycle: moveToTrash -> restoreFromTrash -> purgeTrashOlderThan24h
                val p7Restore = insertCapturedPhoto(
                    eventId = unlockedEventId,
                    fileName = "P7_TRASH_RESTORE.JPG",
                    status = UploadStatus.UPLOADED,
                    captureDateKey = "2026-12-17",
                    sizeBytes = 6_000,
                    driveFileUrl = "https://drive.google.com/file/d/drv_p7/view",
                )
                val p8ExpireLocal = insertCapturedPhoto(
                    eventId = unlockedEventId,
                    fileName = "P8_TRASH_EXPIRE_LOCAL.JPG",
                    status = UploadStatus.UNREVIEWED,
                    captureDateKey = "2026-12-17",
                    sizeBytes = 7_000,
                )
                val p9ExpireUploaded = insertCapturedPhoto(
                    eventId = unlockedEventId,
                    fileName = "P9_TRASH_EXPIRE_UP.JPG",
                    status = UploadStatus.UPLOADED,
                    captureDateKey = "2026-12-17",
                    sizeBytes = 8_000,
                    driveFileUrl = "https://drive.google.com/file/d/drv_p9/view",
                )

                galleryVm.uiState.first { state ->
                    val allIds = state.dateGroups.flatMap { it.photos }.map { it.id }
                    p7Restore.id in allIds && p8ExpireLocal.id in allIds && p9ExpireUploaded.id in allIds
                }
                galleryVm.enterSelectionMode(p7Restore.id)
                galleryVm.togglePhotoSelection(p8ExpireLocal.id)
                galleryVm.togglePhotoSelection(p9ExpireUploaded.id)
                galleryVm.uiState.first {
                    it.selectedPhotoIds == setOf(p7Restore.id, p8ExpireLocal.id, p9ExpireUploaded.id)
                }
                galleryVm.moveSelectedToTrash()
                galleryVm.uiState.first { state ->
                    !state.isBusy && state.trashItems.size == 3 && state.storageBreakdown.trashBytes == 21_000L
                }

                // Restore P7 via GalleryViewModel
                galleryVm.restoreTrashItem(p7Restore.id)
                galleryVm.uiState.first { state ->
                    !state.isBusy && state.trashItems.size == 2 &&
                        db.photoDao.getById(p7Restore.id)?.localState == LocalStorageState.LOCAL_FULL
                }
                assertNull(db.photoDao.getById(p7Restore.id)!!.trashedAtMillis)
                assertTrue(File(p7Restore.localFullPath!!).exists())

                // Auto-purge Trash > 24h: P8 deleted from disk & DB; P9 converted to THUMB_ONLY keeping Drive link
                val after25Hours = clockMillis + EventStorageManager.TRASH_RETENTION_MILLIS + 3_600_000L
                val purgeResult = storageManager.purgeTrashOlderThan24h(nowMillis = after25Hours)
                assertEquals(listOf(p9ExpireUploaded.id), purgeResult.convertedToThumbOnlyIds)
                assertEquals(listOf(p8ExpireLocal.id), purgeResult.deletedRecordIds)
                assertNull(db.photoDao.getById(p8ExpireLocal.id))
                assertFalse(File(p8ExpireLocal.localFullPath!!).exists())
                val p9After = requireNotNull(db.photoDao.getById(p9ExpireUploaded.id))
                assertEquals(LocalStorageState.THUMB_ONLY, p9After.localState)
                assertEquals("https://drive.google.com/file/d/drv_p9/view", p9After.driveFileUrl)
                assertTrue(File(p9After.thumbPath!!).exists())

                // Verify ZERO Drive DELETE calls ever occurred
                assertTrue(
                    recordedRequests.none { it.method == "DELETE" },
                    "Local delete/trash/purge MUST NEVER call Google Drive DELETE",
                )

                // Finish P4 upload state -> resetAndVacuumDb now succeeds
                db.photoDao.markUploaded(
                    photoId = p4Uploading.id,
                    driveFileId = "drv_p4",
                    driveFileUrl = "https://drive.google.com/file/d/drv_p4/view",
                    uploadedBytes = 12_000L,
                )
                val vacuumOk = storageManager.resetAndVacuumDb(activeUploadingCount = 0)
                assertTrue(vacuumOk.isSuccess)
                assertEquals(1, db.vacuumCount)
            }
        }

    // -------------------------------------------------------------------------
    // Scenario 9: F6 — Non-Destructive Quick Edit & Resilience
    // -------------------------------------------------------------------------
    @Test
    fun `9 F6 copy-paste XMP plus 17-cube LUT plus 4-5 crop preserves source JPG hashes byte-for-byte and rejects corrupt presets safely`() =
        runBlocking {
            val eventId = db.eventDao.insert(EventFolderEntity(name = "F6_QuickEdit", createdAtMillis = clockMillis))
            settingsDataStore.setActiveEventId(eventId)

            val coordinator = createCoordinator()
            val previewVm = createLivePreviewViewModel(coordinator)
            val galleryVm = createGalleryViewModel(coordinator)

            withTimeout(TIMEOUT_MS) {
                val photoA = insertCapturedPhoto(eventId, "EDIT_A.JPG", UploadStatus.UNREVIEWED, sizeBytes = 4096)
                val photoB = insertCapturedPhoto(eventId, "EDIT_B.JPG", UploadStatus.UNREVIEWED, sizeBytes = 4096)
                val photoC = insertCapturedPhoto(eventId, "EDIT_C.JPG", UploadStatus.UNREVIEWED, sizeBytes = 4096)

                val fileA = File(photoA.localFullPath!!)
                val fileB = File(photoB.localFullPath!!)
                val fileC = File(photoC.localFullPath!!)

                val initialHashes = mapOf(
                    fileA to (FastExportPipeline.computeMd5Hex(fileA) to computeSha256Hex(fileA)),
                    fileB to (FastExportPipeline.computeMd5Hex(fileB) to computeSha256Hex(fileB)),
                    fileC to (FastExportPipeline.computeMd5Hex(fileC) to computeSha256Hex(fileC)),
                )

                // Import valid .xmp + valid 17^3 .cube LUT
                val xmpSource = File(tempDir, "studio_warm.xmp").apply {
                    writeText(
                        """
                        <x:xmpmeta xmlns:x="adobe:ns:meta/">
                          <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                            <rdf:Description
                              xmlns:crs="http://ns.adobe.com/camera-raw-settings/1.0/"
                              crs:Exposure2012="+0.45"
                              crs:Contrast2012="+15"
                              crs:Highlights2012="-20"
                              crs:Shadows2012="+18"
                              crs:Temperature="6100"
                              crs:Vibrance="+12" />
                          </rdf:RDF>
                        </x:xmpmeta>
                        """.trimIndent(),
                        Charsets.UTF_8,
                    )
                }
                val cubeSource = File(tempDir, "film_warm_17.cube").apply {
                    writeText(
                        buildWarm17CubeLut(),
                        Charsets.UTF_8,
                    )
                }

                val xmpPreset = editPresetManager.importXmpPreset("Studio Warm", xmpSource).getOrThrow()
                val cubePreset = editPresetManager.importCubeLutPreset("Film Warm 17", cubeSource).getOrThrow()
                assertEquals(PresetType.XMP_BASIC, xmpPreset.type)
                assertEquals(PresetType.CUBE_LUT, cubePreset.type)

                // Apply XMP + 17^3 LUT + 4:5 Crop on Photo A via LivePreviewViewModel, save & copy
                previewVm.uiState.first { state ->
                    state.filmstripPhotos.size == 3 && state.presets.size == 2
                }
                previewVm.selectPhoto(photoA.id)
                previewVm.uiState.first { it.selectedPhoto?.id == photoA.id }

                previewVm.applyXmpPreset(xmpPreset)
                previewVm.selectCubeLut(cubePreset.id)
                previewVm.updateLutIntensity(0.85f)
                previewVm.selectCropRatio(CropAspectRatio.RATIO_4_5)
                previewVm.uiState.first { state ->
                    state.selectedPhoto?.id == photoA.id &&
                        state.draftRecipe.cropRatio == CropAspectRatio.RATIO_4_5 &&
                        state.draftRecipe.lutPresetId == cubePreset.id &&
                        state.hasUnsavedEdit
                }
                previewVm.saveDraftEdit()

                previewVm.uiState.first { state ->
                    state.selectedPhoto?.id == photoA.id &&
                        !state.hasUnsavedEdit &&
                        state.selectedPhoto?.editRecipeJson != null
                }
                previewVm.copyEdit()
                assertNotNull(editRecipeClipboard.copiedRecipe.value)
                assertEquals(CropAspectRatio.RATIO_4_5, editRecipeClipboard.copiedRecipe.value!!.cropRatio)

                // Batch-paste recipe to Photo B and Photo C via GalleryViewModel
                galleryVm.uiState.first { state ->
                    state.hasCopiedRecipe && state.dateGroups.flatMap { it.photos }.size == 3
                }
                galleryVm.enterSelectionMode(photoB.id)
                galleryVm.togglePhotoSelection(photoC.id)
                galleryVm.uiState.first { it.selectedPhotoIds == setOf(photoB.id, photoC.id) }
                galleryVm.pasteEditToSelected()
                galleryVm.uiState.first {
                    !it.isBusy &&
                        db.photoDao.getById(photoB.id)?.editRecipeJson != null &&
                        db.photoDao.getById(photoC.id)?.editRecipeJson != null
                }

                val recipeJsonA = requireNotNull(db.photoDao.getById(photoA.id)!!.editRecipeJson)
                val recipeJsonB = requireNotNull(db.photoDao.getById(photoB.id)!!.editRecipeJson)
                val recipeJsonC = requireNotNull(db.photoDao.getById(photoC.id)!!.editRecipeJson)
                assertEquals(recipeJsonA, recipeJsonB)
                assertEquals(recipeJsonA, recipeJsonC)

                // Run real QuickEditProcessor pixel pipeline (Crop 4:5 -> XMP Tone + 17^3 3D LUT)
                val decodedRecipe = EditRecipeCodec.decode(recipeJsonB).getOrThrow()
                val srcWidth = 120
                val srcHeight = 80
                val inputPixels = IntArray(srcWidth * srcHeight) { idx ->
                    val r = 90 + (idx % 50)
                    val g = 100 + ((idx / srcWidth) % 40)
                    val b = 110
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
                val originalPixelsCopy = inputPixels.copyOf()

                val edited = quickEditProcessor.processPixelBuffer(
                    pixels = inputPixels,
                    width = srcWidth,
                    height = srcHeight,
                    recipe = decodedRecipe,
                )
                assertEquals(64, edited.width, "120x80 cropped to 4:5 must yield width 64")
                assertEquals(80, edited.height, "120x80 cropped to 4:5 must preserve height 80")
                assertArrayEquals(originalPixelsCopy, inputPixels, "Input pixel buffer must NEVER be mutated")
                assertNotEquals(
                    originalPixelsCopy[40 * srcWidth + 60],
                    edited.pixels[40 * edited.width + 32],
                    "XMP tone + 17^3 LUT must transform center pixel deterministically",
                )

                // Verify source camera JPG files on disk are 100% byte-for-byte unchanged (MD5 + SHA-256)
                for ((file, expectedHashes) in initialHashes) {
                    val actualMd5 = FastExportPipeline.computeMd5Hex(file)
                    val actualSha256 = computeSha256Hex(file)
                    assertEquals(expectedHashes.first, actualMd5, "MD5 changed for ${file.name}")
                    assertEquals(expectedHashes.second, actualSha256, "SHA-256 changed for ${file.name}")
                }

                // Resilience: corrupt XML, XXE payload, and truncated .cube return controlled Result.failure
                val presetsBeforeBadImports = db.presetDao.getAll().size
                val presetFilesBeforeBadImports = presetsDir.listFiles().orEmpty().size

                val corruptXmp = File(tempDir, "corrupt.xmp").apply { writeText("<<<NOT_XML>>>", Charsets.UTF_8) }
                val xxeXmp = File(tempDir, "xxe.xmp").apply {
                    writeText(
                        """<!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><x:xmpmeta/>""",
                        Charsets.UTF_8,
                    )
                }
                val truncatedCube = File(tempDir, "truncated.cube").apply {
                    writeText(
                        """
                        TITLE "Broken 17"
                        LUT_3D_SIZE 17
                        0.0 0.0 0.0
                        0.5 0.5 0.5
                        """.trimIndent(),
                        Charsets.UTF_8,
                    )
                }

                assertTrue(XmpBasicParser.parseFile(corruptXmp).isFailure)
                assertTrue(editPresetManager.importXmpPreset("Corrupt XMP", corruptXmp).isFailure)
                assertTrue(editPresetManager.importXmpPreset("XXE XMP", xxeXmp).isFailure)
                assertTrue(CubeLutParser.parseFile(truncatedCube).isFailure)
                assertTrue(editPresetManager.importCubeLutPreset("Truncated LUT", truncatedCube).isFailure)

                assertEquals(presetsBeforeBadImports, db.presetDao.getAll().size)
                assertEquals(presetFilesBeforeBadImports, presetsDir.listFiles().orEmpty().size)
            }
        }

    // =========================================================================
    // Test Harness Helpers
    // =========================================================================

    private fun createCoordinator(
        delayFn: suspend (Long) -> Unit = { },
        onScheduleWorkFallback: () -> Unit = { },
    ): FifoUploadCoordinator {
        activeCoordinator?.stop()
        return FifoUploadCoordinator(
            photoDao = db.photoDao,
            eventDao = db.eventDao,
            tokenProvider = tokenProvider,
            uploader = resumableUploader,
            scope = e2eScope,
            exportForUpload = { photo ->
                val src = File(requireNotNull(photo.localFullPath))
                val tempExport = File(exportsDir, "exp_${photo.id}_${System.nanoTime()}.jpg")
                src.copyTo(tempExport, overwrite = true)
                ExportResult(
                    exportFile = tempExport,
                    width = 2048,
                    height = 1365,
                    sizeBytes = tempExport.length(),
                    md5Hex = FastExportPipeline.computeMd5Hex(tempExport),
                )
            },
            driveApiClient = driveApiClient,
            delayFn = delayFn,
            nowMillis = { clockMillis },
            onScheduleWorkFallback = onScheduleWorkFallback,
            onPhotoUploaded = { uploaded -> displayBroadcaster.onPhotoUploaded(uploaded) },
        ).also { activeCoordinator = it }
    }

    private fun <T : ViewModel> registerTestViewModel(vm: T): T {
        viewModelStore.put("e2e_vm_${viewModelSeq.incrementAndGet()}", vm)
        return vm
    }

    private fun createLivePreviewViewModel(coordinator: FifoUploadCoordinator): LivePreviewViewModel =
        registerTestViewModel(
            LivePreviewViewModel(
                settingsDataStore = settingsDataStore,
                eventDao = db.eventDao,
                photoDao = db.photoDao,
                editPresetManager = editPresetManager,
                quickEditProcessor = quickEditProcessor,
                editRecipeClipboard = editRecipeClipboard,
                displayBroadcaster = displayBroadcaster,
                uploadCoordinator = coordinator,
                driveAuthManager = driveAuthManager,
                deviceTelemetryMonitor = deviceTelemetryMonitor,
                ioDispatcher = Dispatchers.IO,
                nowMillis = { clockMillis },
            ),
        )

    private fun createGalleryViewModel(coordinator: FifoUploadCoordinator): GalleryViewModel =
        registerTestViewModel(
            GalleryViewModel(
                settingsDataStore = settingsDataStore,
                eventDao = db.eventDao,
                photoDao = db.photoDao,
                storageManager = storageManager,
                editPresetManager = editPresetManager,
                editRecipeClipboard = editRecipeClipboard,
                displayBroadcaster = displayBroadcaster,
                uploadCoordinator = coordinator,
                deviceTelemetryMonitor = deviceTelemetryMonitor,
                ioDispatcher = Dispatchers.IO,
                nowMillis = { clockMillis },
            ),
        )

    private suspend fun insertCapturedPhoto(
        eventId: Long,
        fileName: String,
        status: UploadStatus,
        captureDateKey: String = "2026-12-17",
        sizeBytes: Int = 2048,
        isStarred: Boolean = false,
        driveFileUrl: String? = null,
    ): PhotoItemEntity {
        val fullFile = File(originalsDir, fileName).apply {
            writeBytes(syntheticJpegBytes(seed = fileName.hashCode(), sizeBytes = sizeBytes))
        }
        val thumbFile = writeSyntheticThumb(fullFile, thumbsDir)
        clockMillis += 50L
        val entity = PhotoItemEntity(
            eventId = eventId,
            fileName = fileName,
            captureDateKey = captureDateKey,
            localFullPath = fullFile.absolutePath,
            thumbPath = thumbFile.absolutePath,
            fullFileSizeBytes = fullFile.length(),
            thumbFileSizeBytes = thumbFile.length(),
            exifJson = fixedExifExtractor("2026:12:17 19:45:10")(fullFile, clockMillis).toJson(),
            uploadStatus = status,
            localState = LocalStorageState.LOCAL_FULL,
            isStarred = isStarred,
            driveFileId = if (driveFileUrl != null) "drv_${fileName.substringBefore('.')}" else null,
            driveFileUrl = driveFileUrl,
            createdAtMillis = clockMillis,
        )
        val id = db.photoDao.insert(entity)
        return requireNotNull(db.photoDao.getById(id))
    }

    private fun writeSyntheticThumb(sourceFile: File, targetThumbsDir: File): File {
        if (!targetThumbsDir.exists()) targetThumbsDir.mkdirs()
        return File(targetThumbsDir, "${sourceFile.nameWithoutExtension}_thumb.jpg").apply {
            writeBytes(syntheticJpegBytes(seed = sourceFile.name.hashCode() xor 0x5A, sizeBytes = 512))
        }
    }

    private fun fixedExifExtractor(dateTimeOriginal: String): (File, Long) -> ExtractedExif = { _, ts ->
        ExtractedExif(
            captureDateKey = ExifDateExtractor.parseExifDateToKey(dateTimeOriginal, ts, ZoneOffset.UTC),
            dateTimeOriginal = dateTimeOriginal,
            shutterSpeed = "1/500s",
            aperture = "f/2.8",
            iso = "400",
            focalLength = "50mm",
            cameraModel = "ILCE-7M4",
        )
    }

    private fun syntheticJpegBytes(seed: Int, sizeBytes: Int): ByteArray {
        val bytes = ByteArray(sizeBytes.coerceAtLeast(16)) { i ->
            ((i * 31 + seed * 17 + 7) and 0xFF).toByte()
        }
        // Standard SOI + APP0 header markers and trailing EOI marker
        bytes[0] = 0xFF.toByte()
        bytes[1] = 0xD8.toByte()
        bytes[2] = 0xFF.toByte()
        bytes[3] = 0xE0.toByte()
        bytes[bytes.lastIndex - 1] = 0xFF.toByte()
        bytes[bytes.lastIndex] = 0xD9.toByte()
        return bytes
    }

    private fun computeSha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(file.readBytes())
        return digest.digest().joinToString("") { byte ->
            String.format(Locale.ROOT, "%02x", byte.toInt() and 0xFF)
        }
    }

    private fun buildWarm17CubeLut(): String = buildString(17 * 17 * 17 * 24) {
        appendLine("""TITLE "Film Warm 17"""")
        appendLine("LUT_3D_SIZE 17")
        val maxIdx = 16f
        for (b in 0..16) {
            val fb = b / maxIdx
            for (g in 0..16) {
                val fg = g / maxIdx
                for (r in 0..16) {
                    val fr = r / maxIdx
                    val outR = (fr * 1.12f).coerceIn(0f, 1f)
                    val outG = (fg * 1.02f).coerceIn(0f, 1f)
                    val outB = (fb * 0.88f).coerceIn(0f, 1f)
                    append(String.format(Locale.ROOT, "%.5f %.5f %.5f\n", outR, outG, outB))
                }
            }
        }
    }

    private fun createDriveDispatcher(): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val bodyBytes = request.body.readByteArray()
            val bodyText = if (bodyBytes.size <= 16_384) String(bodyBytes, Charsets.UTF_8) else ""
            val captured = CapturedHttpRequest(
                method = request.method.orEmpty(),
                path = request.path.orEmpty(),
                authorization = request.getHeader("Authorization"),
                contentRange = request.getHeader("Content-Range"),
                uploadContentLength = request.getHeader("X-Upload-Content-Length")?.toLongOrNull(),
                bodySize = bodyBytes.size.toLong(),
                bodyText = bodyText,
            )
            recordedRequests.add(captured)

            requestInterceptor.get()?.invoke(captured)?.let { intercepted ->
                return intercepted
            }

            return when {
                captured.method == "POST" && captured.path.startsWith("/drive/v3/files?fields=") -> {
                    val fid = "drv_folder_${folderSeq.incrementAndGet()}"
                    MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"id":"$fid","webViewLink":"https://drive.google.com/drive/folders/$fid"}""")
                }

                captured.method == "POST" && captured.path.endsWith("/permissions") -> {
                    MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"id":"anyoneWithLink"}""")
                }

                captured.method == "POST" && captured.path.startsWith("/upload/drive/v3/files") -> {
                    val sid = "sess_${sessionSeq.incrementAndGet()}"
                    val fileName = DriveJsonCodec.extractStringField(captured.bodyText, "name") ?: "$sid.jpg"
                    val total = captured.uploadContentLength ?: 0L
                    uploadSessions[sid] = DriveUploadSession(
                        sessionId = sid,
                        fileName = fileName,
                        totalBytes = total,
                    )
                    MockResponse()
                        .setResponseCode(200)
                        .addHeader("Location", "$driveBaseUrl/upload/session/$sid")
                }

                captured.method == "PUT" && captured.path.startsWith("/upload/session/") -> {
                    val sid = captured.path.substringAfterLast('/')
                    val session = uploadSessions[sid]
                        ?: return MockResponse().setResponseCode(404).setBody("""{"error":{"message":"Unknown session"}}""")
                    val range = captured.contentRange.orEmpty()
                    synchronized(session) {
                        if (range.startsWith("bytes */")) {
                            val resp = MockResponse().setResponseCode(308)
                            if (session.receivedBytes > 0L) {
                                resp.addHeader("Range", "bytes=0-${session.receivedBytes - 1L}")
                            }
                            resp
                        } else {
                            val match = CONTENT_RANGE_REGEX.matchEntire(range)
                                ?: return MockResponse().setResponseCode(400)
                            val start = match.groupValues[1].toLong()
                            val end = match.groupValues[2].toLong()
                            val total = match.groupValues[3].toLong()
                            if (start == session.receivedBytes) {
                                session.buffer.write(bodyBytes)
                            }
                            val nextEnd = end + 1L
                            if (nextEnd < total) {
                                MockResponse()
                                    .setResponseCode(308)
                                    .addHeader("Range", "bytes=0-$end")
                            } else {
                                val md5 = computeMd5Hex(session.buffer.toByteArray())
                                val fileId = "drv_file_$sid"
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody(
                                        """{"id":"$fileId","webViewLink":"https://drive.google.com/file/d/$fileId/view","md5Checksum":"$md5"}""",
                                    )
                            }
                        }
                    }
                }

                else -> MockResponse().setResponseCode(404).setBody("""{"error":{"message":"Unhandled ${captured.method} ${captured.path}"}}""")
            }
        }
    }

    private fun computeMd5Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("MD5")
        digest.update(bytes)
        return digest.digest().joinToString("") { b ->
            String.format(Locale.ROOT, "%02x", b.toInt() and 0xFF)
        }
    }

    private fun openWsClient(port: Int): TestWsClient {
        val messages = Channel<String>(capacity = Channel.UNLIMITED)
        val opened = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()
        val request = Request.Builder().url("ws://127.0.0.1:$port/ws").build()
        val ws = okHttpClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    opened.complete(Unit)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    messages.trySend(text)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    closed.complete(Unit)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!opened.isCompleted) opened.completeExceptionally(t)
                    if (!closed.isCompleted) closed.complete(Unit)
                }
            },
        )
        openWebSockets.add(ws)
        return TestWsClient(ws, messages, opened, closed)
    }

    private suspend fun awaitWsMessage(
        channel: Channel<String>,
        predicate: (String) -> Boolean,
    ): String {
        while (true) {
            val msg = channel.receive()
            if (predicate(msg)) return msg
        }
    }

    private fun buildObjectAddedEvent(handle: Int): ByteArray =
        ByteBuffer.allocate(PtpConstants.HEADER_SIZE + 4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(PtpConstants.HEADER_SIZE + 4)
            .putShort(PtpConstants.TYPE_EVENT.toShort())
            .putShort(PtpConstants.EVENT_OBJECT_ADDED.toShort())
            .putInt(-1)
            .putInt(handle)
            .array()

    private fun buildResponseContainer(code: Int, transactionId: Int): ByteArray =
        ByteBuffer.allocate(PtpConstants.HEADER_SIZE)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(PtpConstants.HEADER_SIZE)
            .putShort(PtpConstants.TYPE_RESPONSE.toShort())
            .putShort(code.toShort())
            .putInt(transactionId)
            .array()

    private fun buildObjectInfoDataContainer(
        objectFormat: Int,
        compressedSize: Long,
        fileName: String,
    ): ByteArray {
        val nameWithNull = if (fileName.isEmpty()) "" else "$fileName\u0000"
        val numChars = nameWithNull.length
        val nameBytes = nameWithNull.toByteArray(Charsets.UTF_16LE)
        val payloadSize = 52 + 1 + nameBytes.size
        val totalSize = PtpConstants.HEADER_SIZE + payloadSize

        val buffer = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(totalSize)
        buffer.putShort(PtpConstants.TYPE_DATA.toShort())
        buffer.putShort(PtpConstants.OP_GET_OBJECT_INFO.toShort())
        buffer.putInt(1)
        buffer.putInt(0x0001_0001) // StorageID
        buffer.putShort(objectFormat.toShort()) // ObjectFormat
        buffer.putShort(0) // ProtectionStatus
        buffer.putInt(compressedSize.toInt()) // ObjectCompressedSize
        buffer.put(ByteArray(40)) // Remaining fixed ObjectInfo fields
        buffer.put(numChars.toByte())
        buffer.put(nameBytes)
        return buffer.array()
    }

    private inner class MockPtpTransport : PtpTransport {
        private val infoContainers = ConcurrentHashMap<Int, ByteArray>()
        private val objectPayloads = ConcurrentHashMap<Int, ByteArray>()
        private val eventQueue = LinkedBlockingQueue<() -> ByteArray?>()
        val getObjectInfoCalls: MutableList<Int> = Collections.synchronizedList(mutableListOf())
        val getObjectBytesCalls: MutableList<Int> = Collections.synchronizedList(mutableListOf())

        @Volatile
        private var closed: Boolean = false

        fun registerObject(
            handle: Int,
            fileName: String,
            objectFormat: Int,
            bytes: ByteArray,
        ): MockPtpTransport {
            infoContainers[handle] = buildObjectInfoDataContainer(
                objectFormat = objectFormat,
                compressedSize = bytes.size.toLong(),
                fileName = fileName,
            )
            objectPayloads[handle] = bytes
            return this
        }

        fun enqueueEvent(producer: () -> ByteArray?): MockPtpTransport {
            eventQueue.offer(producer)
            return this
        }

        override fun openSession(sessionId: Int): Boolean = !closed

        override fun readNextEvent(timeoutMs: Int): ByteArray? {
            if (closed) return null
            val producer = eventQueue.poll(timeoutMs.toLong().coerceAtLeast(1L), TimeUnit.MILLISECONDS)
                ?: return null
            return producer.invoke()
        }

        override fun getObjectInfo(handle: Int): ByteArray? {
            if (closed) return null
            getObjectInfoCalls.add(handle)
            return infoContainers[handle]
        }

        override fun getObjectBytes(handle: Int): ByteArray? {
            if (closed) return null
            getObjectBytesCalls.add(handle)
            return objectPayloads[handle]
        }

        override fun close() {
            closed = true
        }
    }

    private class FakeDriveTokenProvider(
        @Volatile var currentToken: String? = "valid-access-token",
        @Volatile var refreshResult: String? = null,
    ) : DriveTokenProvider {
        override suspend fun getAccessToken(): String? = currentToken

        override suspend fun refreshAccessToken(): String? {
            val next = refreshResult
            if (!next.isNullOrBlank()) {
                currentToken = next
            }
            return next
        }

        override suspend fun isSignedIn(): Boolean = !currentToken.isNullOrBlank()

        override suspend fun signOut() {
            currentToken = null
            refreshResult = null
        }
    }

    private class InMemoryPreferencesDataStore : DataStore<Preferences> {
        private val mutex = Mutex()
        private val _data = MutableStateFlow<Preferences>(emptyPreferences())
        override val data: Flow<Preferences> = _data

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            mutex.withLock {
                val updated = transform(_data.value)
                _data.value = updated
                updated
            }
    }

    private data class CapturedHttpRequest(
        val method: String,
        val path: String,
        val authorization: String?,
        val contentRange: String?,
        val uploadContentLength: Long?,
        val bodySize: Long,
        val bodyText: String,
    )

    private class DriveUploadSession(
        val sessionId: String,
        val fileName: String,
        val totalBytes: Long,
        val buffer: ByteArrayOutputStream = ByteArrayOutputStream(),
    ) {
        val receivedBytes: Long
            get() = buffer.size().toLong()
    }

    private data class TestWsClient(
        val webSocket: WebSocket,
        val messages: Channel<String>,
        val opened: CompletableDeferred<Unit>,
        val closed: CompletableDeferred<Unit>,
    )

    companion object {
        private const val BASE_TIME_MILLIS: Long = 1_797_500_000_000L // 2026-12-17 UTC
        private const val TIMEOUT_MS: Long = 10_000L
        private val CONTENT_RANGE_REGEX = Regex("""bytes (\d+)-(\d+)/(\d+)""")
    }
}
