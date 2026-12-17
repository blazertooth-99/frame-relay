package com.camflow.feature.dashboard

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.camflow.core.data.db.EventDao
import com.camflow.core.data.db.EventFolderEntity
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
import com.camflow.core.hardware.DeviceTelemetry
import com.camflow.core.hardware.DeviceTelemetryMonitor
import com.camflow.core.hardware.UsbDeviceMonitor
import com.camflow.core.upload.DriveApiClient
import com.camflow.core.upload.DriveAuthManager
import com.camflow.core.upload.DriveAuthState
import com.camflow.core.upload.FifoUploadCoordinator
import com.camflow.core.upload.MAX_CONCURRENT_UPLOADS
import com.camflow.core.upload.UploadPoolError
import com.camflow.core.upload.UploadPoolState
import com.camflow.ui.components.QueueItemUi
import com.camflow.ui.components.RecoveryBannerModel
import com.camflow.ui.components.RecoveryBannerType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class DashboardUploadMode {
    AUTO_ALL,
    STARRED_ONLY,
    PAUSED_MANUAL,
}

@Immutable
data class DashboardUiState(
    val telemetry: DeviceTelemetry = DeviceTelemetry(),
    val cameraState: CameraConnectionState = CameraConnectionState.Disconnected,
    val authState: DriveAuthState = DriveAuthState.SignedOut,
    val settings: AppSettings = AppSettings(),
    val activeEvent: EventFolderEntity? = null,
    val events: List<EventFolderEntity> = emptyList(),
    val uploadSwitchMode: DashboardUploadMode = DashboardUploadMode.AUTO_ALL,
    val storageBreakdown: StorageBreakdown = StorageBreakdown(),
    val displayServerState: DisplayServerState = DisplayServerState(),
    val hdmiState: HdmiDisplayState = HdmiDisplayState(),
    val activeSlots: List<QueueItemUi> = emptyList(),
    val pendingQueue: List<QueueItemUi> = emptyList(),
    val recoveryBanners: List<RecoveryBannerModel> = emptyList(),
    val isCreatingEvent: Boolean = false,
    val eventError: String? = null,
    val showFolderModal: Boolean = false,
    val showSessionQrModal: Boolean = false,
)

private data class DeviceAuthSnapshot(
    val telemetry: DeviceTelemetry,
    val cameraState: CameraConnectionState,
    val authState: DriveAuthState,
    val settings: AppSettings,
)

private data class DataQueueSnapshot(
    val events: List<EventFolderEntity>,
    val queuePhotos: List<PhotoItemEntity>,
    val storageBreakdown: StorageBreakdown,
    val poolState: UploadPoolState,
)

private data class DisplayModalSnapshot(
    val serverState: DisplayServerState,
    val hdmiState: HdmiDisplayState,
    val modalState: DashboardModalState,
)

private data class DashboardModalState(
    val isCreatingEvent: Boolean = false,
    val eventError: String? = null,
    val showFolderModal: Boolean = false,
    val showSessionQrModal: Boolean = false,
)

class DashboardViewModel(
    private val settingsDataStore: SettingsDataStore,
    private val eventDao: EventDao,
    private val photoDao: PhotoDao,
    private val usbDeviceMonitor: UsbDeviceMonitor,
    private val driveAuthManager: DriveAuthManager,
    private val driveApiClient: DriveApiClient,
    private val uploadCoordinator: FifoUploadCoordinator,
    private val displayBroadcaster: DisplayStateBroadcaster,
    private val localDisplayServer: LocalDisplayServer,
    private val hdmiPresentationManager: HdmiPresentationManager,
    private val deviceTelemetryMonitor: DeviceTelemetryMonitor,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _modalState = MutableStateFlow(DashboardModalState())

    private val deviceAndAuthFlow = combine(
        deviceTelemetryMonitor.telemetry,
        usbDeviceMonitor.state,
        driveAuthManager.authState,
        settingsDataStore.settingsFlow,
    ) { telemetry, cameraState, authState, settings ->
        DeviceAuthSnapshot(
            telemetry = telemetry,
            cameraState = cameraState,
            authState = authState,
            settings = settings,
        )
    }

    private val dataAndQueueFlow = combine(
        eventDao.observeAll(),
        photoDao.observeQueuePhotos(),
        photoDao.observeStorageBreakdown(null),
        uploadCoordinator.poolState,
    ) { events, queuePhotos, storageBreakdown, poolState ->
        DataQueueSnapshot(
            events = events,
            queuePhotos = queuePhotos,
            storageBreakdown = storageBreakdown,
            poolState = poolState,
        )
    }

    private val displayAndModalFlow = combine(
        localDisplayServer.serverState,
        hdmiPresentationManager.hdmiState,
        _modalState,
    ) { serverState, hdmiState, modalState ->
        DisplayModalSnapshot(
            serverState = serverState,
            hdmiState = hdmiState,
            modalState = modalState,
        )
    }

    val uiState: StateFlow<DashboardUiState> = combine(
        deviceAndAuthFlow,
        dataAndQueueFlow,
        displayAndModalFlow,
    ) { deviceAuth, dataQueue, displayModal ->
        val activeEvent = dataQueue.events.firstOrNull { it.id == deviceAuth.settings.activeEventId }
            ?: dataQueue.events.firstOrNull()

        val activeProgress = dataQueue.poolState.activeUploads
        val activeSlots = dataQueue.queuePhotos
            .asSequence()
            .filter { it.uploadStatus == UploadStatus.UPLOADING }
            .take(MAX_CONCURRENT_UPLOADS)
            .map { photo ->
                val live = activeProgress[photo.id]
                QueueItemUi(
                    photoId = photo.id,
                    fileName = photo.fileName,
                    uploadStatus = photo.uploadStatus,
                    uploadedBytes = live?.uploadedBytes ?: photo.uploadedBytes,
                    totalBytes = live?.totalBytes?.takeIf { it > 0L } ?: photo.fullFileSizeBytes,
                    bytesPerSec = live?.bytesPerSec ?: 0L,
                    retryCount = photo.retryCount,
                    lastError = photo.lastError,
                )
            }
            .toList()

        val pendingQueue = dataQueue.queuePhotos
            .asSequence()
            .filter { it.uploadStatus == UploadStatus.PENDING || it.uploadStatus == UploadStatus.FAILED }
            .map { photo ->
                QueueItemUi(
                    photoId = photo.id,
                    fileName = photo.fileName,
                    uploadStatus = photo.uploadStatus,
                    uploadedBytes = photo.uploadedBytes,
                    totalBytes = photo.fullFileSizeBytes,
                    bytesPerSec = 0L,
                    retryCount = photo.retryCount,
                    lastError = photo.lastError,
                )
            }
            .toList()

        val uploadSwitchMode = resolveUploadSwitchMode(
            settings = deviceAuth.settings,
            isPaused = dataQueue.poolState.isPaused,
        )

        val banners = buildRecoveryBanners(
            cameraState = deviceAuth.cameraState,
            poolError = dataQueue.poolState.poolError,
        )

        DashboardUiState(
            telemetry = deviceAuth.telemetry,
            cameraState = deviceAuth.cameraState,
            authState = deviceAuth.authState,
            settings = deviceAuth.settings,
            activeEvent = activeEvent,
            events = dataQueue.events,
            uploadSwitchMode = uploadSwitchMode,
            storageBreakdown = dataQueue.storageBreakdown,
            displayServerState = displayModal.serverState,
            hdmiState = displayModal.hdmiState,
            activeSlots = activeSlots,
            pendingQueue = pendingQueue,
            recoveryBanners = banners,
            isCreatingEvent = displayModal.modalState.isCreatingEvent,
            eventError = displayModal.modalState.eventError,
            showFolderModal = displayModal.modalState.showFolderModal,
            showSessionQrModal = displayModal.modalState.showSessionQrModal,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = DashboardUiState(
            telemetry = deviceTelemetryMonitor.telemetry.value,
            cameraState = usbDeviceMonitor.state.value,
            authState = driveAuthManager.authState.value,
            displayServerState = localDisplayServer.serverState.value,
            hdmiState = hdmiPresentationManager.hdmiState.value,
        ),
    )

    fun setUploadSwitchMode(mode: DashboardUploadMode) {
        viewModelScope.launch {
            val currentSettings = withContext(ioDispatcher) {
                settingsDataStore.settingsFlow.first()
            }
            val preservedAutoUploadMode = if (currentSettings.uploadMode == UploadMode.AUTO_PRESET) {
                UploadMode.AUTO_PRESET
            } else {
                UploadMode.AUTO_SOOC
            }
            when (mode) {
                DashboardUploadMode.AUTO_ALL -> {
                    withContext(ioDispatcher) {
                        if (currentSettings.uploadMode != preservedAutoUploadMode) {
                            settingsDataStore.setUploadMode(preservedAutoUploadMode)
                        }
                        settingsDataStore.setDisplaySyncMode(DisplaySyncMode.AUTO_ALL)
                    }
                    displayBroadcaster.setSyncMode(DisplaySyncMode.AUTO_ALL)
                    uploadCoordinator.resume()
                }

                DashboardUploadMode.STARRED_ONLY -> {
                    withContext(ioDispatcher) {
                        if (currentSettings.uploadMode != preservedAutoUploadMode) {
                            settingsDataStore.setUploadMode(preservedAutoUploadMode)
                        }
                        settingsDataStore.setDisplaySyncMode(DisplaySyncMode.STARRED_ONLY)
                    }
                    displayBroadcaster.setSyncMode(DisplaySyncMode.STARRED_ONLY)
                    uploadCoordinator.resume()
                }

                DashboardUploadMode.PAUSED_MANUAL -> {
                    withContext(ioDispatcher) {
                        settingsDataStore.setUploadMode(UploadMode.MANUAL_QUICK_EDIT)
                        settingsDataStore.setDisplaySyncMode(DisplaySyncMode.MANUAL_ONLY)
                    }
                    displayBroadcaster.setSyncMode(DisplaySyncMode.MANUAL_ONLY)
                    uploadCoordinator.pause()
                }
            }
        }
    }

    fun openFolderModal() {
        _modalState.update { it.copy(showFolderModal = true, eventError = null) }
    }

    fun dismissFolderModal() {
        _modalState.update { it.copy(showFolderModal = false, eventError = null) }
    }

    fun openSessionQrModal() {
        _modalState.update { it.copy(showSessionQrModal = true) }
    }

    fun dismissSessionQrModal() {
        _modalState.update { it.copy(showSessionQrModal = false) }
    }

    fun clearEventError() {
        _modalState.update { it.copy(eventError = null) }
    }

    fun selectExistingEvent(eventId: Long) {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                settingsDataStore.setActiveEventId(eventId)
            }
            _modalState.update { it.copy(showFolderModal = false, eventError = null) }
        }
    }

    fun createOrSelectEventFolder(
        name: String,
        driveFolderUrlOrId: String? = null,
        enablePublicFolderAccess: Boolean = true,
    ) {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) {
            _modalState.update { it.copy(eventError = "Nama folder event wajib diisi.") }
            return
        }
        if (_modalState.value.isCreatingEvent) return

        viewModelScope.launch {
            _modalState.update { it.copy(isCreatingEvent = true, eventError = null) }
            try {
                val parsedManual = parseDriveFolderInput(driveFolderUrlOrId)
                if (!driveFolderUrlOrId.isNullOrBlank() && parsedManual == null) {
                    _modalState.update {
                        it.copy(eventError = "Format URL atau ID folder Google Drive tidak valid.")
                    }
                    return@launch
                }

                var driveFolderId = parsedManual?.first
                var driveFolderUrl = parsedManual?.second

                val currentSettings = withContext(ioDispatcher) {
                    settingsDataStore.settingsFlow.first()
                }
                val isSignedIn = driveAuthManager.authState.value is DriveAuthState.SignedIn
                if (
                    driveFolderId == null &&
                    enablePublicFolderAccess &&
                    !currentSettings.offlineTetherMode &&
                    isSignedIn
                ) {
                    val token = withContext(ioDispatcher) { driveAuthManager.getAccessToken() }
                    if (token.isNullOrBlank()) {
                        _modalState.update {
                            it.copy(
                                eventError = "Token Google Drive belum tersedia. Login ulang atau masukkan link folder manual.",
                            )
                        }
                        return@launch
                    }
                    val created = driveApiClient.createPublicEventFolder(
                        folderName = trimmedName,
                        accessToken = token,
                    )
                    driveFolderId = created.folderId
                    driveFolderUrl = created.webViewLink
                }

                withContext(ioDispatcher) {
                    val insertedId = eventDao.insert(
                        EventFolderEntity(
                            name = trimmedName,
                            driveFolderId = driveFolderId,
                            driveFolderUrl = driveFolderUrl,
                        ),
                    )
                    settingsDataStore.setActiveEventId(insertedId)
                }
                _modalState.update {
                    it.copy(
                        showFolderModal = false,
                        eventError = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _modalState.update {
                    it.copy(eventError = t.message ?: "Gagal membuat folder event.")
                }
            } finally {
                _modalState.update { it.copy(isCreatingEvent = false) }
            }
        }
    }

    fun toggleDisplayServer() {
        viewModelScope.launch {
            val currentSettings = withContext(ioDispatcher) {
                settingsDataStore.settingsFlow.first()
            }
            val isRunning = localDisplayServer.serverState.value.isRunning
            if (isRunning) {
                withContext(ioDispatcher) {
                    localDisplayServer.stop()
                }
                // Always stop HDMI presentation (safe no-op if idle) in case displayMode changed in Settings
                hdmiPresentationManager.stop()
            } else {
                val started = withContext(ioDispatcher) {
                    localDisplayServer.start(port = currentSettings.displayPort)
                }
                if (started.isRunning && currentSettings.displayMode == DisplayMode.HDMI_PRESENTATION) {
                    hdmiPresentationManager.start()
                }
            }
        }
    }

    fun retryFailedUploads() {
        viewModelScope.launch {
            val poolState = uploadCoordinator.poolState.value
            withContext(ioDispatcher) {
                uploadCoordinator.retryFailed()
            }
            if (poolState.poolError is UploadPoolError.NetworkOffline || poolState.isPaused) {
                uploadCoordinator.resume()
            }
        }
    }

    fun retrySinglePhoto(photoId: Long) {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                photoDao.requeueFailedToPending(photoId)
            }
            uploadCoordinator.kick()
        }
    }

    fun rescanUsb() {
        usbDeviceMonitor.scanConnectedDevices(autoRequestPermission = false)
    }

    fun requestUsbPermission() {
        val device = usbDeviceMonitor.currentDevice
        if (device != null) {
            usbDeviceMonitor.requestPermission(device)
        } else {
            usbDeviceMonitor.scanConnectedDevices(autoRequestPermission = true)
        }
    }

    fun resumeUploads() {
        uploadCoordinator.resume()
    }

    companion object {
        private val DRIVE_FOLDER_URL_REGEX = Regex("""/folders/([a-zA-Z0-9_-]+)""")
        private val RAW_DRIVE_ID_REGEX = Regex("""^[a-zA-Z0-9_-]{8,}$""")

        internal fun resolveUploadSwitchMode(
            settings: AppSettings,
            isPaused: Boolean,
        ): DashboardUploadMode = when {
            isPaused || settings.uploadMode == UploadMode.MANUAL_QUICK_EDIT ->
                DashboardUploadMode.PAUSED_MANUAL

            settings.displaySyncMode == DisplaySyncMode.STARRED_ONLY ->
                DashboardUploadMode.STARRED_ONLY

            else -> DashboardUploadMode.AUTO_ALL
        }

        internal fun buildRecoveryBanners(
            cameraState: CameraConnectionState,
            poolError: UploadPoolError,
        ): List<RecoveryBannerModel> {
            val banners = mutableListOf<RecoveryBannerModel>()

            when (cameraState) {
                is CameraConnectionState.WrongUsbMode -> {
                    banners += RecoveryBannerModel(
                        type = RecoveryBannerType.USB_WRONG_MODE,
                        title = "Mode USB Kamera Salah (MSC)",
                        detail = "${cameraState.vendor.name}: ${cameraState.hint}",
                        actionLabel = "Pindai Ulang USB",
                    )
                }

                is CameraConnectionState.PermissionRequired -> {
                    banners += RecoveryBannerModel(
                        type = RecoveryBannerType.USB_DISCONNECTED,
                        title = "Izin USB OTG Diperlukan",
                        detail = "Berikan izin USB untuk mengaktifkan PTP capture pada ${cameraState.deviceName}.",
                        actionLabel = "Berikan Izin",
                    )
                }

                CameraConnectionState.Disconnected,
                is CameraConnectionState.Connected,
                -> Unit
            }

            when (poolError) {
                UploadPoolError.AuthExpired -> {
                    banners += RecoveryBannerModel(
                        type = RecoveryBannerType.AUTH_EXPIRED,
                        title = "Sesi Google Drive Kedaluwarsa",
                        detail = "Upload dijeda otomatis. Login ulang untuk melanjutkan antrean tanpa kehilangan foto.",
                        actionLabel = "Login Ulang",
                    )
                }

                UploadPoolError.DriveQuotaFull -> {
                    banners += RecoveryBannerModel(
                        type = RecoveryBannerType.DRIVE_QUOTA_FULL,
                        title = "Kuota Google Drive Penuh",
                        detail = "Upload dijeda dan auto-cleanup lokal dikunci agar file asli tetap aman di perangkat.",
                        actionLabel = "Lanjutkan Upload",
                    )
                }

                is UploadPoolError.NetworkOffline -> {
                    banners += RecoveryBannerModel(
                        type = RecoveryBannerType.OFFLINE_SIGNAL,
                        title = "Sinyal Terputus (${poolError.pendingCount} Antrean)",
                        detail = "Capture USB tetap berjalan lokal. Upload dilanjutkan otomatis saat sinyal kembali.",
                        actionLabel = "Coba Upload Sekarang",
                    )
                }

                UploadPoolError.None -> Unit
            }

            return banners
        }

        internal fun parseDriveFolderInput(rawInput: String?): Pair<String, String>? {
            val trimmed = rawInput?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            val urlMatch = DRIVE_FOLDER_URL_REGEX.find(trimmed)
            val folderId = urlMatch?.groupValues?.getOrNull(1)
                ?: trimmed.takeIf { RAW_DRIVE_ID_REGEX.matches(it) }
                ?: return null
            val url = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                trimmed
            } else {
                "https://drive.google.com/drive/folders/$folderId"
            }
            return folderId to url
        }

        fun factory(
            settingsDataStore: SettingsDataStore,
            eventDao: EventDao,
            photoDao: PhotoDao,
            usbDeviceMonitor: UsbDeviceMonitor,
            driveAuthManager: DriveAuthManager,
            driveApiClient: DriveApiClient,
            uploadCoordinator: FifoUploadCoordinator,
            displayBroadcaster: DisplayStateBroadcaster,
            localDisplayServer: LocalDisplayServer,
            hdmiPresentationManager: HdmiPresentationManager,
            deviceTelemetryMonitor: DeviceTelemetryMonitor,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return DashboardViewModel(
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
                ) as T
            }
        }
    }
}
