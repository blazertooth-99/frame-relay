package com.camflow.feature.preview

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.compose.runtime.Immutable
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.camflow.core.data.db.EventDao
import com.camflow.core.data.db.EventFolderEntity
import com.camflow.core.data.db.LocalStorageState
import com.camflow.core.data.db.PhotoDao
import com.camflow.core.data.db.PhotoItemEntity
import com.camflow.core.data.db.PresetEntity
import com.camflow.core.data.db.PresetType
import com.camflow.core.data.db.UploadStatus
import com.camflow.core.data.prefs.AppSettings
import com.camflow.core.data.prefs.SettingsDataStore
import com.camflow.core.data.prefs.UploadMode
import com.camflow.core.display.DisplayStateBroadcaster
import com.camflow.core.edit.CropAspectRatio
import com.camflow.core.edit.EditPresetManager
import com.camflow.core.edit.EditRecipe
import com.camflow.core.edit.EditRecipeClipboard
import com.camflow.core.edit.EditRecipeCodec
import com.camflow.core.edit.QuickEditProcessor
import com.camflow.core.edit.XmpToneParams
import com.camflow.core.hardware.DeviceTelemetryMonitor
import com.camflow.core.upload.DriveAuthManager
import com.camflow.core.upload.DriveAuthState
import com.camflow.core.upload.FifoUploadCoordinator
import com.camflow.core.upload.UploadPoolError
import com.camflow.core.upload.UploadPoolState
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
sealed interface PreviewQrState {
    @Immutable
    data object HiddenOffline : PreviewQrState

    @Immutable
    data object Preparing : PreviewQrState

    @Immutable
    data class Ready(
        val url: String,
        val fileName: String,
    ) : PreviewQrState

    @Immutable
    data object None : PreviewQrState
}

@Immutable
data class LivePreviewUiState(
    val activeEvent: EventFolderEntity? = null,
    val selectedPhoto: PhotoItemEntity? = null,
    val filmstripPhotos: List<PhotoItemEntity> = emptyList(),
    val unreviewedCount: Int = 0,
    val autoAdvance: Boolean = true,
    val isOfflineMode: Boolean = false,
    val uploadMode: UploadMode = UploadMode.AUTO_SOOC,
    val presets: List<PresetEntity> = emptyList(),
    val draftRecipe: EditRecipe = EditRecipe(),
    val hasUnsavedEdit: Boolean = false,
    val hasCopiedRecipe: Boolean = false,
    val isEditorOpen: Boolean = false,
    val exifSummary: String = DEFAULT_EXIF_SUMMARY,
    val qrDisplayState: PreviewQrState = PreviewQrState.None,
    val snackbarMessage: String? = null,
)

private data class PreviewInteractionState(
    val selectedPhotoId: Long? = null,
    val autoAdvance: Boolean = true,
    val isEditorOpen: Boolean = false,
    val draftPhotoId: Long? = null,
    val draftRecipe: EditRecipe = EditRecipe(),
    val hasUnsavedEdit: Boolean = false,
    val snackbarMessage: String? = null,
)

private data class PreviewConfigSnapshot(
    val settings: AppSettings,
    val authState: DriveAuthState,
    val presets: List<PresetEntity>,
    val hasCopiedRecipe: Boolean,
)

private data class PreviewEventPhotosSnapshot(
    val event: EventFolderEntity?,
    val photos: List<PhotoItemEntity>,
)

internal const val DEFAULT_EXIF_SUMMARY: String = "EXIF tidak tersedia"

/**
 * Pure-JVM EXIF JSON summary parser (zero `org.json` dependency).
 * Extracts `shutterSpeed`, `aperture`, `iso`, and `focalLength` into a concise monospace readout.
 */
fun parseExifSummary(exifJson: String?): String {
    val raw = exifJson?.trim()
    if (raw.isNullOrEmpty() || !raw.startsWith("{") || !raw.endsWith("}")) {
        return DEFAULT_EXIF_SUMMARY
    }

    val fields = parseFlatJsonStringValues(raw) ?: return DEFAULT_EXIF_SUMMARY
    val shutter = fields["shutterSpeed"]?.trim()?.takeIf { it.isNotEmpty() }
    val aperture = fields["aperture"]?.trim()?.takeIf { it.isNotEmpty() }
    val rawIso = fields["iso"]?.trim()?.takeIf { it.isNotEmpty() }
    val iso = rawIso?.let { value ->
        if (value.startsWith("ISO", ignoreCase = true)) value else "ISO $value"
    }
    val focalLength = fields["focalLength"]?.trim()?.takeIf { it.isNotEmpty() }

    val parts = listOfNotNull(shutter, aperture, iso, focalLength)
    return if (parts.isEmpty()) DEFAULT_EXIF_SUMMARY else parts.joinToString(separator = " · ")
}

private fun parseFlatJsonStringValues(json: String): Map<String, String?>? {
    val result = LinkedHashMap<String, String?>()
    var pos = 0

    fun skipWs() {
        while (pos < json.length && (json[pos] == ' ' || json[pos] == '\t' || json[pos] == '\n' || json[pos] == '\r')) {
            pos++
        }
    }

    fun readString(): String? {
        if (pos >= json.length || json[pos] != '"') return null
        pos++
        val sb = StringBuilder()
        while (pos < json.length) {
            val ch = json[pos++]
            when (ch) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (pos >= json.length) return null
                    when (val esc = json[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > json.length) return null
                            val hex = json.substring(pos, pos + 4)
                            val code = hex.toIntOrNull(16) ?: return null
                            sb.append(code.toChar())
                            pos += 4
                        }
                        else -> return null
                    }
                }
                else -> sb.append(ch)
            }
        }
        return null
    }

    fun skipComposite(openChar: Char, closeChar: Char): Boolean {
        if (pos >= json.length || json[pos] != openChar) return false
        var depth = 0
        while (pos < json.length) {
            when (json[pos]) {
                '"' -> if (readString() == null) return false
                openChar -> {
                    depth++
                    pos++
                }
                closeChar -> {
                    depth--
                    pos++
                    if (depth == 0) return true
                }
                else -> pos++
            }
        }
        return false
    }

    skipWs()
    if (pos >= json.length || json[pos] != '{') return null
    pos++
    skipWs()
    if (pos < json.length && json[pos] == '}') {
        pos++
        return result
    }

    while (pos < json.length) {
        skipWs()
        val key = readString() ?: return null
        skipWs()
        if (pos >= json.length || json[pos] != ':') return null
        pos++
        skipWs()
        if (pos >= json.length) return null

        val value: String? = when (json[pos]) {
            '"' -> readString() ?: return null
            '{' -> {
                if (!skipComposite('{', '}')) return null
                null
            }
            '[' -> {
                if (!skipComposite('[', ']')) return null
                null
            }
            else -> {
                val start = pos
                while (pos < json.length && json[pos] != ',' && json[pos] != '}' &&
                    json[pos] != ' ' && json[pos] != '\t' && json[pos] != '\n' && json[pos] != '\r'
                ) {
                    pos++
                }
                val token = json.substring(start, pos)
                if (token == "null" || token == "true" || token == "false") null else token
            }
        }
        result[key] = value
        skipWs()
        if (pos >= json.length) return null
        when (json[pos]) {
            ',' -> pos++
            '}' -> {
                pos++
                skipWs()
                return if (pos == json.length) result else null
            }
            else -> return null
        }
    }
    return null
}

@OptIn(ExperimentalCoroutinesApi::class)
class LivePreviewViewModel(
    private val settingsDataStore: SettingsDataStore,
    private val eventDao: EventDao,
    private val photoDao: PhotoDao,
    private val editPresetManager: EditPresetManager,
    private val quickEditProcessor: QuickEditProcessor,
    private val editRecipeClipboard: EditRecipeClipboard,
    private val displayBroadcaster: DisplayStateBroadcaster,
    private val uploadCoordinator: FifoUploadCoordinator,
    private val driveAuthManager: DriveAuthManager,
    private val deviceTelemetryMonitor: DeviceTelemetryMonitor,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {

    private val _interaction = MutableStateFlow(PreviewInteractionState())

    private var trackedEventId: Long? = null
    private val seenPhotoIds = LinkedHashSet<Long>()
    private var latestPhotos: List<PhotoItemEntity> = emptyList()

    private val activeEventFlow = combine(
        settingsDataStore.settingsFlow,
        eventDao.observeAll(),
    ) { settings, events ->
        events.firstOrNull { it.id == settings.activeEventId } ?: events.firstOrNull()
    }.shareIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        replay = 1,
    )

    private val eventWithPhotosFlow = activeEventFlow
        .distinctUntilChangedBy { it?.id }
        .flatMapLatest { initialEvent ->
            if (initialEvent == null) {
                flowOf(PreviewEventPhotosSnapshot(event = null, photos = emptyList()))
            } else {
                combine(
                    activeEventFlow.map { current ->
                        if (current?.id == initialEvent.id) current else initialEvent
                    },
                    photoDao.observeByEventNewestFirst(initialEvent.id),
                ) { event, photos ->
                    PreviewEventPhotosSnapshot(event = event, photos = photos)
                }
            }
        }
        .onEach { snapshot ->
            reconcileFilmstripSelection(eventId = snapshot.event?.id, photos = snapshot.photos)
        }
        .shareIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            replay = 1,
        )

    private val configFlow = combine(
        settingsDataStore.settingsFlow,
        driveAuthManager.authState,
        editPresetManager.observePresets(),
        editRecipeClipboard.copiedRecipe,
    ) { settings, authState, presets, copied ->
        PreviewConfigSnapshot(
            settings = settings,
            authState = authState,
            presets = presets,
            hasCopiedRecipe = copied != null,
        )
    }

    val uiState: StateFlow<LivePreviewUiState> = combine(
        eventWithPhotosFlow,
        configFlow,
        _interaction,
    ) { eventSnapshot, config, interaction ->
        val activeEvent = eventSnapshot.event
        val photos = eventSnapshot.photos
        val selectedPhoto = photos.firstOrNull { it.id == interaction.selectedPhotoId }
            ?: photos.firstOrNull()
        val persistedRecipe = selectedPhoto?.let {
            EditRecipeCodec.decode(it.editRecipeJson).getOrDefault(EditRecipe())
        } ?: EditRecipe()

        val draftRecipe = if (selectedPhoto != null && interaction.draftPhotoId == selectedPhoto.id) {
            interaction.draftRecipe
        } else {
            persistedRecipe
        }
        val hasUnsavedEdit = selectedPhoto != null &&
            interaction.draftPhotoId == selectedPhoto.id &&
            interaction.hasUnsavedEdit

        val isOfflineMode = config.settings.offlineTetherMode ||
            config.authState is DriveAuthState.OfflineMode

        val qrDisplayState = computePreviewQrState(
            photo = selectedPhoto,
            isOfflineMode = isOfflineMode,
        )

        LivePreviewUiState(
            activeEvent = activeEvent,
            selectedPhoto = selectedPhoto,
            filmstripPhotos = photos,
            unreviewedCount = photos.count { it.uploadStatus == UploadStatus.UNREVIEWED },
            autoAdvance = interaction.autoAdvance,
            isOfflineMode = isOfflineMode,
            uploadMode = config.settings.uploadMode,
            presets = config.presets,
            draftRecipe = draftRecipe,
            hasUnsavedEdit = hasUnsavedEdit,
            hasCopiedRecipe = config.hasCopiedRecipe,
            isEditorOpen = interaction.isEditorOpen,
            exifSummary = parseExifSummary(selectedPhoto?.exifJson),
            qrDisplayState = qrDisplayState,
            snackbarMessage = interaction.snackbarMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = LivePreviewUiState(
            hasCopiedRecipe = editRecipeClipboard.copiedRecipe.value != null,
        ),
    )

    fun selectPhoto(photoId: Long) {
        val target = latestPhotos.firstOrNull { it.id == photoId }
        val decoded = target?.let {
            EditRecipeCodec.decode(it.editRecipeJson).getOrDefault(EditRecipe())
        }
        _interaction.update { current ->
            current.copy(
                selectedPhotoId = photoId,
                draftPhotoId = if (target != null) photoId else current.draftPhotoId,
                draftRecipe = decoded ?: current.draftRecipe,
                hasUnsavedEdit = if (target != null) false else current.hasUnsavedEdit,
            )
        }
    }

    fun setAutoAdvance(enabled: Boolean) {
        _interaction.update { it.copy(autoAdvance = enabled) }
    }

    fun openEditor() {
        val selected = uiState.value.selectedPhoto ?: return
        val persisted = EditRecipeCodec.decode(selected.editRecipeJson).getOrDefault(EditRecipe())
        _interaction.update { current ->
            val keepDraft = current.draftPhotoId == selected.id
            current.copy(
                isEditorOpen = true,
                draftPhotoId = selected.id,
                draftRecipe = if (keepDraft) current.draftRecipe else persisted,
                hasUnsavedEdit = if (keepDraft) current.hasUnsavedEdit else false,
            )
        }
    }

    fun closeEditor() {
        _interaction.update { it.copy(isEditorOpen = false) }
    }

    fun toggleStar(photoId: Long) {
        viewModelScope.launch {
            try {
                val photo = withContext(ioDispatcher) { photoDao.getById(photoId) }
                    ?: latestPhotos.firstOrNull { it.id == photoId }
                    ?: return@launch
                val nextStarred = !photo.isStarred
                withContext(ioDispatcher) {
                    photoDao.updateStarred(photoId = photoId, isStarred = nextStarred)
                }
                val updated = photo.copy(isStarred = nextStarred)
                if (nextStarred) {
                    displayBroadcaster.onPhotoStarred(updated)
                } else {
                    displayBroadcaster.onPhotoUpdated(updated)
                }
                _interaction.update {
                    it.copy(
                        snackbarMessage = if (nextStarred) {
                            "${photo.fileName} ditandai Star."
                        } else {
                            "Tanda Star dihapus dari ${photo.fileName}."
                        },
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _interaction.update {
                    it.copy(snackbarMessage = t.message ?: "Gagal memperbarui tanda Star.")
                }
            }
        }
    }

    fun rejectAndCancelQueue(photoId: Long) {
        viewModelScope.launch {
            try {
                val photo = withContext(ioDispatcher) { photoDao.getById(photoId) }
                    ?: latestPhotos.firstOrNull { it.id == photoId }
                    ?: return@launch

                val event = withContext(ioDispatcher) { eventDao.getById(photo.eventId) }
                if (event?.isLocked == true) {
                    _interaction.update {
                        it.copy(snackbarMessage = "Event '${event.name}' terkunci. Foto dilindungi dari pembuangan.")
                    }
                    return@launch
                }
                if (photo.uploadStatus == UploadStatus.UPLOADING) {
                    _interaction.update {
                        it.copy(snackbarMessage = "Foto sedang diunggah. Tunggu hingga selesai sebelum membuang.")
                    }
                    return@launch
                }
                if (photo.localState == LocalStorageState.KEPT_PINNED) {
                    _interaction.update {
                        it.copy(snackbarMessage = "Foto berstatus Keep/Pin dilindungi. Lepas pin di Galeri terlebih dahulu.")
                    }
                    return@launch
                }
                if (photo.localState == LocalStorageState.THUMB_ONLY) {
                    _interaction.update {
                        it.copy(snackbarMessage = "Foto berstatus Thumb-Only tidak memiliki file JPG lokal penuh untuk dibuang.")
                    }
                    return@launch
                }
                if (photo.localState == LocalStorageState.LOCAL_TRASH) {
                    return@launch
                }

                val beforeReject = latestPhotos
                val trashedAt = nowMillis()
                val updatedRows = withContext(ioDispatcher) {
                    photoDao.rejectAndMoveToTrash(photoId = photoId, trashedAtMillis = trashedAt)
                }
                if (updatedRows <= 0) {
                    _interaction.update {
                        it.copy(snackbarMessage = "Foto tidak dapat dipindah ke Sampah saat ini.")
                    }
                    return@launch
                }

                val preservedUploadStatus = if (photo.uploadStatus == UploadStatus.UPLOADED) {
                    UploadStatus.UPLOADED
                } else {
                    UploadStatus.REJECTED
                }
                val trashedPhoto = photo.copy(
                    uploadStatus = preservedUploadStatus,
                    localState = LocalStorageState.LOCAL_TRASH,
                    trashedAtMillis = trashedAt,
                )
                displayBroadcaster.onPhotoUpdated(trashedPhoto)

                val remaining = beforeReject.filterNot { it.id == photoId }
                val currentIndex = beforeReject.indexOfFirst { it.id == photoId }
                val nextPhoto = when {
                    remaining.isEmpty() -> null
                    currentIndex in remaining.indices -> remaining[currentIndex]
                    else -> remaining.lastOrNull()
                }
                val nextRecipe = nextPhoto?.let {
                    EditRecipeCodec.decode(it.editRecipeJson).getOrDefault(EditRecipe())
                } ?: EditRecipe()

                _interaction.update { current ->
                    current.copy(
                        selectedPhotoId = nextPhoto?.id,
                        draftPhotoId = nextPhoto?.id,
                        draftRecipe = nextRecipe,
                        hasUnsavedEdit = false,
                        isEditorOpen = if (nextPhoto == null) false else current.isEditorOpen,
                        snackbarMessage = "${photo.fileName} dibatalkan & dipindah ke Sampah (auto-hapus 24 jam). File Drive tetap aman.",
                    )
                }
                deviceTelemetryMonitor.refreshStorage()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _interaction.update {
                    it.copy(snackbarMessage = t.message ?: "Gagal menolak dan memindah foto ke Sampah.")
                }
            }
        }
    }

    fun pushToTv(photoId: Long) {
        viewModelScope.launch {
            try {
                val photo = withContext(ioDispatcher) { photoDao.getById(photoId) }
                    ?: latestPhotos.firstOrNull { it.id == photoId }
                    ?: return@launch
                displayBroadcaster.pushPhotoToDisplay(photo)
                _interaction.update {
                    it.copy(snackbarMessage = "${photo.fileName} dikirim ke External Display.")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _interaction.update {
                    it.copy(snackbarMessage = t.message ?: "Gagal mengirim foto ke External Display.")
                }
            }
        }
    }

    fun uploadNow(photoId: Long) {
        viewModelScope.launch {
            try {
                val settings = withContext(ioDispatcher) {
                    settingsDataStore.settingsFlow.first()
                }
                val isOffline = settings.offlineTetherMode ||
                    driveAuthManager.authState.value is DriveAuthState.OfflineMode
                if (isOffline) {
                    _interaction.update {
                        it.copy(snackbarMessage = "Mode Offline aktif. Hubungkan akun Google Drive untuk mengunggah.")
                    }
                    return@launch
                }

                val photo = withContext(ioDispatcher) { photoDao.getById(photoId) }
                    ?: latestPhotos.firstOrNull { it.id == photoId }
                    ?: return@launch

                if (photo.localState == LocalStorageState.THUMB_ONLY ||
                    photo.localState == LocalStorageState.LOCAL_TRASH
                ) {
                    _interaction.update {
                        it.copy(snackbarMessage = "File JPG lokal tidak tersedia untuk diunggah.")
                    }
                    return@launch
                }
                if (photo.uploadStatus == UploadStatus.UPLOADED) {
                    _interaction.update {
                        it.copy(snackbarMessage = "${photo.fileName} sudah terunggah di Google Drive.")
                    }
                    return@launch
                }
                val poolState = uploadCoordinator.poolState.value
                if (photo.uploadStatus == UploadStatus.PENDING || photo.uploadStatus == UploadStatus.UPLOADING) {
                    val message = dispatchCoordinatorOrReportBlocked(
                        fileName = photo.fileName,
                        poolState = poolState,
                        alreadyQueued = true,
                    )
                    _interaction.update { it.copy(snackbarMessage = message) }
                    return@launch
                }

                val enqueued = withContext(ioDispatcher) {
                    photoDao.enqueueForUpload(photoId)
                }
                if (enqueued > 0) {
                    val updated = photo.copy(uploadStatus = UploadStatus.PENDING, lastError = null)
                    displayBroadcaster.onPhotoApprovedForUpload(updated)
                    val message = dispatchCoordinatorOrReportBlocked(
                        fileName = photo.fileName,
                        poolState = poolState,
                        alreadyQueued = false,
                    )
                    _interaction.update { it.copy(snackbarMessage = message) }
                } else {
                    _interaction.update {
                        it.copy(snackbarMessage = "Status foto tidak memenuhi syarat antrean upload.")
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _interaction.update {
                    it.copy(snackbarMessage = t.message ?: "Gagal menambahkan foto ke antrean upload.")
                }
            }
        }
    }

    fun applyXmpPreset(preset: PresetEntity) {
        if (preset.type != PresetType.XMP_BASIC) return
        val parsedTone = EditRecipeCodec.decodeToneParams(preset.parsedParamsJson)
            .getOrDefault(XmpToneParams())
        mutateDraft { current ->
            current.copy(
                xmpPresetId = preset.id,
                tone = parsedTone,
            )
        }
    }

    fun selectCubeLut(presetId: Long?) {
        mutateDraft { current ->
            val nextIntensity = when {
                presetId == null -> 1.0f
                current.lutIntensity <= EditRecipe.EPSILON -> 1.0f
                else -> current.lutIntensity
            }
            current.copy(
                lutPresetId = presetId,
                lutIntensity = nextIntensity,
            )
        }
    }

    fun updateLutIntensity(intensity: Float) {
        mutateDraft { current ->
            current.copy(lutIntensity = intensity.coerceIn(0f, 1f))
        }
    }

    fun updateTone(transform: (XmpToneParams) -> XmpToneParams) {
        mutateDraft { current ->
            current.copy(tone = transform(current.tone).clamped())
        }
    }

    fun selectCropRatio(ratio: CropAspectRatio) {
        mutateDraft { current ->
            current.copy(
                cropRatio = ratio,
                cropRect = null,
            )
        }
    }

    fun saveDraftEdit() {
        val selected = resolveSelectedPhoto() ?: return
        val recipeToSave = resolveCurrentDraftRecipe(selected).normalized()
        viewModelScope.launch {
            try {
                val saved = withContext(ioDispatcher) {
                    editPresetManager.applyRecipeToPhoto(
                        photoId = selected.id,
                        recipe = recipeToSave,
                    )
                }
                _interaction.update { current ->
                    if (saved) {
                        current.copy(
                            draftPhotoId = selected.id,
                            draftRecipe = recipeToSave,
                            hasUnsavedEdit = false,
                            snackbarMessage = "Edit non-destructive disimpan.",
                        )
                    } else {
                        current.copy(snackbarMessage = "Gagal menyimpan resep edit.")
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _interaction.update {
                    it.copy(snackbarMessage = t.message ?: "Gagal menyimpan resep edit.")
                }
            }
        }
    }

    fun copyEdit() {
        val selected = resolveSelectedPhoto()
        val recipe = if (selected != null) {
            resolveCurrentDraftRecipe(selected).normalized()
        } else {
            uiState.value.draftRecipe.normalized()
        }
        editRecipeClipboard.copy(recipe)
        _interaction.update {
            it.copy(snackbarMessage = "Resep edit disalin. Siap ditempel ke foto lain.")
        }
    }

    fun pasteEdit() {
        val copied = editRecipeClipboard.copiedRecipe.value
        if (copied == null) {
            _interaction.update {
                it.copy(snackbarMessage = "Belum ada resep edit yang disalin.")
            }
            return
        }
        val selected = uiState.value.selectedPhoto ?: return
        viewModelScope.launch {
            try {
                val updated = withContext(ioDispatcher) {
                    editPresetManager.pasteEditRecipe(
                        recipe = copied,
                        targetPhotoIds = listOf(selected.id),
                    )
                }
                _interaction.update { current ->
                    current.copy(
                        draftPhotoId = selected.id,
                        draftRecipe = copied,
                        hasUnsavedEdit = false,
                        snackbarMessage = if (updated > 0) {
                            "Resep edit ditempel ke ${selected.fileName}."
                        } else {
                            "Resep edit diterapkan ke draf."
                        },
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _interaction.update {
                    it.copy(snackbarMessage = t.message ?: "Gagal menempel resep edit.")
                }
            }
        }
    }

    fun resetEdit() {
        val selected = uiState.value.selectedPhoto ?: return
        viewModelScope.launch {
            try {
                withContext(ioDispatcher) {
                    editPresetManager.resetEdit(listOf(selected.id))
                }
                _interaction.update { current ->
                    current.copy(
                        draftPhotoId = selected.id,
                        draftRecipe = EditRecipe(),
                        hasUnsavedEdit = false,
                        snackbarMessage = "Edit direset ke foto asli.",
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _interaction.update {
                    it.copy(snackbarMessage = t.message ?: "Gagal mereset edit.")
                }
            }
        }
    }

    fun clearSnackbar() {
        _interaction.update { it.copy(snackbarMessage = null) }
    }

    /**
     * Renders a non-destructive background preview bitmap for non-identity recipes.
     * Returns null for identity recipes so Compose uses Coil 3 directly.
     * Caller converts returned Bitmap to ImageBitmap without manually calling recycle().
     */
    suspend fun renderEditedPreviewBitmap(
        sourcePath: String,
        recipe: EditRecipe,
        maxEdgePx: Int = PREVIEW_MAX_EDGE_PX,
    ): Bitmap? {
        val normalized = recipe.normalized()
        if (normalized.isIdentity) return null

        val decoded = withContext(ioDispatcher) {
            decodeOrientedPreviewBitmap(File(sourcePath), maxEdgePx = maxEdgePx)
        } ?: return null

        return try {
            val edited = quickEditProcessor.applyEditToBitmap(
                source = decoded,
                recipe = normalized,
            )
            if (edited !== decoded && !decoded.isRecycled) {
                decoded.recycle()
            }
            edited
        } catch (ce: CancellationException) {
            if (!decoded.isRecycled) decoded.recycle()
            throw ce
        } catch (t: Throwable) {
            if (!decoded.isRecycled) decoded.recycle()
            null
        }
    }

    private fun reconcileFilmstripSelection(
        eventId: Long?,
        photos: List<PhotoItemEntity>,
    ) {
        latestPhotos = photos
        val isNewEvent = eventId != trackedEventId
        val newlyArrived = if (isNewEvent) {
            trackedEventId = eventId
            seenPhotoIds.clear()
            seenPhotoIds.addAll(photos.map { it.id })
            emptyList()
        } else {
            val fresh = photos.filter { it.id !in seenPhotoIds }
            seenPhotoIds.addAll(photos.map { it.id })
            fresh
        }

        _interaction.update { current ->
            val currentStillExists = current.selectedPhotoId != null &&
                photos.any { it.id == current.selectedPhotoId }

            val targetSelectedId = when {
                photos.isEmpty() -> null
                isNewEvent -> if (currentStillExists) current.selectedPhotoId else photos.first().id
                newlyArrived.isNotEmpty() && current.autoAdvance && !current.isEditorOpen -> {
                    newlyArrived.first().id
                }
                currentStillExists -> current.selectedPhotoId
                else -> photos.first().id
            }

            val targetPhoto = photos.firstOrNull { it.id == targetSelectedId }
            if (targetPhoto == null) {
                current.copy(
                    selectedPhotoId = null,
                    draftPhotoId = null,
                    draftRecipe = EditRecipe(),
                    hasUnsavedEdit = false,
                    isEditorOpen = false,
                )
            } else {
                val persisted = EditRecipeCodec.decode(targetPhoto.editRecipeJson)
                    .getOrDefault(EditRecipe())
                val preserveUnsaved = !isNewEvent &&
                    current.draftPhotoId == targetPhoto.id &&
                    current.hasUnsavedEdit
                current.copy(
                    selectedPhotoId = targetPhoto.id,
                    draftPhotoId = targetPhoto.id,
                    draftRecipe = if (preserveUnsaved) current.draftRecipe else persisted,
                    hasUnsavedEdit = preserveUnsaved,
                    isEditorOpen = if (isNewEvent) false else current.isEditorOpen,
                )
            }
        }
    }

    private fun dispatchCoordinatorOrReportBlocked(
        fileName: String,
        poolState: UploadPoolState,
        alreadyQueued: Boolean,
    ): String {
        return when {
            poolState.poolError is UploadPoolError.AuthExpired -> {
                "$fileName masuk antrean, tetapi upload dijeda karena sesi Google Drive kedaluwarsa. Login ulang terlebih dahulu."
            }
            poolState.poolError is UploadPoolError.DriveQuotaFull -> {
                "$fileName masuk antrean, tetapi upload dijeda karena kuota Google Drive penuh."
            }
            poolState.isPaused && (
                poolState.poolError == UploadPoolError.None ||
                    poolState.poolError is UploadPoolError.NetworkOffline
                ) -> {
                uploadCoordinator.resume()
                if (alreadyQueued) {
                    "$fileName dilanjutkan ke antrean upload FIFO."
                } else {
                    "$fileName masuk antrean dan upload dilanjutkan."
                }
            }
            else -> {
                uploadCoordinator.kick()
                if (alreadyQueued) {
                    "$fileName sudah berada dalam antrean upload."
                } else {
                    "$fileName masuk antrean upload FIFO."
                }
            }
        }
    }

    private fun resolveSelectedPhoto(): PhotoItemEntity? {
        val currentId = _interaction.value.selectedPhotoId
        return latestPhotos.firstOrNull { it.id == currentId }
            ?: latestPhotos.firstOrNull()
            ?: uiState.value.selectedPhoto
    }

    private fun resolveCurrentDraftRecipe(selected: PhotoItemEntity): EditRecipe {
        val interaction = _interaction.value
        return if (interaction.draftPhotoId == selected.id) {
            interaction.draftRecipe
        } else {
            EditRecipeCodec.decode(selected.editRecipeJson).getOrDefault(EditRecipe())
        }
    }

    private fun mutateDraft(transform: (EditRecipe) -> EditRecipe) {
        val selected = resolveSelectedPhoto() ?: return
        val persisted = EditRecipeCodec.decode(selected.editRecipeJson).getOrDefault(EditRecipe())
        _interaction.update { current ->
            val base = if (current.draftPhotoId == selected.id) current.draftRecipe else persisted
            val next = transform(base).normalized()
            current.copy(
                draftPhotoId = selected.id,
                draftRecipe = next,
                hasUnsavedEdit = next != persisted,
            )
        }
    }

    private fun computePreviewQrState(
        photo: PhotoItemEntity?,
        isOfflineMode: Boolean,
    ): PreviewQrState {
        if (isOfflineMode) return PreviewQrState.HiddenOffline
        if (photo == null) return PreviewQrState.None
        val driveUrl = photo.driveFileUrl?.trim()
        return when {
            photo.uploadStatus == UploadStatus.UPLOADED && !driveUrl.isNullOrEmpty() -> {
                PreviewQrState.Ready(url = driveUrl, fileName = photo.fileName)
            }
            photo.uploadStatus == UploadStatus.PENDING || photo.uploadStatus == UploadStatus.UPLOADING -> {
                PreviewQrState.Preparing
            }
            else -> PreviewQrState.None
        }
    }

    private fun decodeOrientedPreviewBitmap(file: File, maxEdgePx: Int): Bitmap? {
        if (!file.exists() || !file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        val longest = maxOf(rawW, rawH)
        var sample = 1
        while (longest / (sample * 2) >= maxEdgePx) {
            sample *= 2
        }

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOptions) ?: return null

        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val matrix = orientationMatrix(orientation) ?: return decoded
        return try {
            val oriented = Bitmap.createBitmap(
                decoded,
                0,
                0,
                decoded.width,
                decoded.height,
                matrix,
                true,
            )
            if (oriented !== decoded && !decoded.isRecycled) {
                decoded.recycle()
            }
            oriented
        } catch (t: Throwable) {
            if (!decoded.isRecycled) decoded.recycle()
            throw t
        }
    }

    private fun orientationMatrix(orientation: Int): Matrix? {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return null
        }
        return matrix
    }

    companion object {
        const val PREVIEW_MAX_EDGE_PX: Int = 1080

        fun factory(
            settingsDataStore: SettingsDataStore,
            eventDao: EventDao,
            photoDao: PhotoDao,
            editPresetManager: EditPresetManager,
            quickEditProcessor: QuickEditProcessor,
            editRecipeClipboard: EditRecipeClipboard,
            displayBroadcaster: DisplayStateBroadcaster,
            uploadCoordinator: FifoUploadCoordinator,
            driveAuthManager: DriveAuthManager,
            deviceTelemetryMonitor: DeviceTelemetryMonitor,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return LivePreviewViewModel(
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
                ) as T
            }
        }
    }
}
