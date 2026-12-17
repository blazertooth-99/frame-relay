package com.camflow.feature.gallery

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.camflow.core.data.db.EventDao
import com.camflow.core.data.db.EventFolderEntity
import com.camflow.core.data.db.LocalStorageState
import com.camflow.core.data.db.PhotoDao
import com.camflow.core.data.db.PhotoItemEntity
import com.camflow.core.data.db.StorageBreakdown
import com.camflow.core.data.db.UploadStatus
import com.camflow.core.data.prefs.AppSettings
import com.camflow.core.data.prefs.SettingsDataStore
import com.camflow.core.data.storage.EventStorageManager
import com.camflow.core.display.DisplayStateBroadcaster
import com.camflow.core.edit.EditPresetManager
import com.camflow.core.edit.EditRecipeClipboard
import com.camflow.core.hardware.DeviceTelemetry
import com.camflow.core.hardware.DeviceTelemetryMonitor
import com.camflow.core.hardware.formatBytesCompact
import com.camflow.core.upload.FifoUploadCoordinator
import com.camflow.core.upload.UploadPoolError
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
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

enum class GalleryFilter {
    ALL,
    UPLOADED,
    PENDING,
    FAILED,
    KEPT,
}

enum class GallerySort {
    NEWEST,
    OLDEST,
    LARGEST,
    SMALLEST,
    UPLOAD_STATUS,
}

@Immutable
data class GalleryDateGroup(
    val dateKey: String,
    val formattedDate: String,
    val photoCount: Int,
    val totalBytes: Long,
    val photos: List<PhotoItemEntity>,
    val isAllSelected: Boolean,
)

@Immutable
data class GalleryUiState(
    val events: List<EventFolderEntity> = emptyList(),
    val activeEvent: EventFolderEntity? = null,
    val isActiveEventLocked: Boolean = false,
    val storageBreakdown: StorageBreakdown = StorageBreakdown(),
    val telemetry: DeviceTelemetry = DeviceTelemetry(),
    val trashItems: List<PhotoItemEntity> = emptyList(),
    val trashTotalBytes: Long = 0L,
    val isTrashSheetOpen: Boolean = false,
    val filter: GalleryFilter = GalleryFilter.ALL,
    val sort: GallerySort = GallerySort.NEWEST,
    val searchQuery: String = "",
    val failedCount: Int = 0,
    val dateGroups: List<GalleryDateGroup> = emptyList(),
    val selectedPhotoIds: Set<Long> = emptySet(),
    val isSelectionMode: Boolean = false,
    val selectedTotalBytes: Long = 0L,
    val anchorDateKey: String? = null,
    val hasCopiedRecipe: Boolean = false,
    val snackbarMessage: String? = null,
    val isBusy: Boolean = false,
)

private data class GalleryControlsState(
    val filter: GalleryFilter = GalleryFilter.ALL,
    val sort: GallerySort = GallerySort.NEWEST,
    val searchQuery: String = "",
    val selectedPhotoIds: Set<Long> = emptySet(),
    val anchorDateKey: String? = null,
    val isTrashSheetOpen: Boolean = false,
    val snackbarMessage: String? = null,
    val isBusy: Boolean = false,
)

private data class GalleryEventSnapshot(
    val settings: AppSettings,
    val events: List<EventFolderEntity>,
    val activeEvent: EventFolderEntity?,
)

private data class GalleryEventWithPhotosSnapshot(
    val eventSnapshot: GalleryEventSnapshot,
    val photos: List<PhotoItemEntity>,
)

private data class GalleryStorageSnapshot(
    val storageBreakdown: StorageBreakdown,
    val telemetry: DeviceTelemetry,
    val trashItems: List<PhotoItemEntity>,
    val hasCopiedRecipe: Boolean,
)

/**
 * Formats an ISO `YYYY-MM-DD` [dateKey] into a deterministic Indonesian date header
 * (e.g. `"2026-12-17"` -> `"Kamis, 17 Des 2026"`). Falls back to raw [dateKey] if invalid.
 */
fun formatCaptureDateHeader(dateKey: String): String {
    val trimmed = dateKey.trim()
    val parsed = runCatching { LocalDate.parse(trimmed) }.getOrNull() ?: return dateKey
    val dayName = when (parsed.dayOfWeek) {
        DayOfWeek.MONDAY -> "Senin"
        DayOfWeek.TUESDAY -> "Selasa"
        DayOfWeek.WEDNESDAY -> "Rabu"
        DayOfWeek.THURSDAY -> "Kamis"
        DayOfWeek.FRIDAY -> "Jumat"
        DayOfWeek.SATURDAY -> "Sabtu"
        DayOfWeek.SUNDAY -> "Minggu"
    }
    val monthName = when (parsed.month) {
        Month.JANUARY -> "Jan"
        Month.FEBRUARY -> "Feb"
        Month.MARCH -> "Mar"
        Month.APRIL -> "Apr"
        Month.MAY -> "Mei"
        Month.JUNE -> "Jun"
        Month.JULY -> "Jul"
        Month.AUGUST -> "Agu"
        Month.SEPTEMBER -> "Sep"
        Month.OCTOBER -> "Okt"
        Month.NOVEMBER -> "Nov"
        Month.DECEMBER -> "Des"
    }
    return "$dayName, ${parsed.dayOfMonth} $monthName ${parsed.year}"
}

/**
 * Formats remaining 24-hour trash retention window in Indonesian monospace form
 * (e.g. `"22j 15m tersisa"` or `"Siap dihapus otomatis"`).
 */
fun formatRemainingTrashTime(
    trashedAtMillis: Long?,
    nowMillis: Long,
): String {
    if (trashedAtMillis == null) return "Siap dihapus otomatis"
    val remainingMillis = (trashedAtMillis + EventStorageManager.TRASH_RETENTION_MILLIS) - nowMillis
    if (remainingMillis <= 0L) return "Siap dihapus otomatis"

    val totalMinutes = remainingMillis / 60_000L
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return when {
        hours > 0L -> "${hours}j ${minutes}m tersisa"
        minutes > 0L -> "${minutes}m tersisa"
        else -> "< 1m tersisa"
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class GalleryViewModel(
    private val settingsDataStore: SettingsDataStore,
    private val eventDao: EventDao,
    private val photoDao: PhotoDao,
    private val storageManager: EventStorageManager,
    private val editPresetManager: EditPresetManager,
    private val editRecipeClipboard: EditRecipeClipboard,
    private val displayBroadcaster: DisplayStateBroadcaster,
    private val uploadCoordinator: FifoUploadCoordinator,
    private val deviceTelemetryMonitor: DeviceTelemetryMonitor,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {

    private val _controls = MutableStateFlow(GalleryControlsState())

    @Volatile
    private var latestEventPhotos: List<PhotoItemEntity> = emptyList()

    private val eventSnapshotFlow = combine(
        settingsDataStore.settingsFlow,
        eventDao.observeAll(),
    ) { settings, events ->
        val active = events.firstOrNull { it.id == settings.activeEventId } ?: events.firstOrNull()
        GalleryEventSnapshot(
            settings = settings,
            events = events,
            activeEvent = active,
        )
    }.shareIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        replay = 1,
    )

    private val eventWithPhotosFlow = eventSnapshotFlow
        .distinctUntilChangedBy { it.activeEvent?.id }
        .flatMapLatest { initialSnapshot ->
            val eventId = initialSnapshot.activeEvent?.id
            if (eventId == null) {
                flowOf(
                    GalleryEventWithPhotosSnapshot(
                        eventSnapshot = initialSnapshot,
                        photos = emptyList(),
                    ),
                )
            } else {
                combine(
                    eventSnapshotFlow.map { current ->
                        if (current.activeEvent?.id == eventId) current else initialSnapshot
                    },
                    photoDao.observeByEventNewestFirst(eventId),
                ) { snapshot, photos ->
                    GalleryEventWithPhotosSnapshot(
                        eventSnapshot = snapshot,
                        photos = photos,
                    )
                }
            }
        }
        .onEach { latestEventPhotos = it.photos }
        .shareIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            replay = 1,
        )

    private val storageSnapshotFlow = combine(
        photoDao.observeStorageBreakdown(null),
        deviceTelemetryMonitor.telemetry,
        photoDao.observeTrashItems(),
        editRecipeClipboard.copiedRecipe,
    ) { breakdown, telemetry, trashItems, copied ->
        GalleryStorageSnapshot(
            storageBreakdown = breakdown,
            telemetry = telemetry,
            trashItems = trashItems,
            hasCopiedRecipe = copied != null,
        )
    }

    val uiState: StateFlow<GalleryUiState> = combine(
        eventWithPhotosFlow,
        storageSnapshotFlow,
        _controls,
    ) { eventWithPhotos, storageSnapshot, controls ->
        val eventSnapshot = eventWithPhotos.eventSnapshot
        val allEventPhotos = eventWithPhotos.photos
        val photoMap = allEventPhotos.associateBy { it.id }
        val validSelectedIds = controls.selectedPhotoIds.filterTo(LinkedHashSet()) { it in photoMap }
        val selectedTotalBytes = validSelectedIds.sumOf { id ->
            photoMap[id]?.fullFileSizeBytes ?: 0L
        }

        val filtered = applyFilterAndSearch(
            photos = allEventPhotos,
            filter = controls.filter,
            searchQuery = controls.searchQuery,
        )

        val dateGroups = buildDateGroups(
            photos = filtered,
            sort = controls.sort,
            selectedIds = validSelectedIds,
        )

        val trashTotalBytes = storageSnapshot.trashItems.sumOf { photo ->
            photo.fullFileSizeBytes.coerceAtLeast(0L)
        }

        GalleryUiState(
            events = eventSnapshot.events,
            activeEvent = eventSnapshot.activeEvent,
            isActiveEventLocked = eventSnapshot.activeEvent?.isLocked == true,
            storageBreakdown = storageSnapshot.storageBreakdown,
            telemetry = storageSnapshot.telemetry,
            trashItems = storageSnapshot.trashItems,
            trashTotalBytes = trashTotalBytes,
            isTrashSheetOpen = controls.isTrashSheetOpen,
            filter = controls.filter,
            sort = controls.sort,
            searchQuery = controls.searchQuery,
            failedCount = allEventPhotos.count { it.uploadStatus == UploadStatus.FAILED },
            dateGroups = dateGroups,
            selectedPhotoIds = validSelectedIds,
            isSelectionMode = validSelectedIds.isNotEmpty(),
            selectedTotalBytes = selectedTotalBytes,
            anchorDateKey = controls.anchorDateKey?.takeIf { validSelectedIds.isNotEmpty() },
            hasCopiedRecipe = storageSnapshot.hasCopiedRecipe,
            snackbarMessage = controls.snackbarMessage,
            isBusy = controls.isBusy,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = GalleryUiState(
            telemetry = deviceTelemetryMonitor.telemetry.value,
            hasCopiedRecipe = editRecipeClipboard.copiedRecipe.value != null,
        ),
    )

    fun currentNowMillis(): Long = nowMillis()

    fun selectEvent(eventId: Long) {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                settingsDataStore.setActiveEventId(eventId)
            }
            _controls.update {
                it.copy(
                    selectedPhotoIds = emptySet(),
                    anchorDateKey = null,
                )
            }
        }
    }

    fun toggleLockActiveEvent() {
        val active = uiState.value.activeEvent ?: return
        val nextLocked = !active.isLocked
        viewModelScope.launch {
            try {
                withContext(ioDispatcher) {
                    eventDao.setLocked(eventId = active.id, isLocked = nextLocked)
                }
                _controls.update {
                    it.copy(
                        snackbarMessage = if (nextLocked) {
                            "Event '${active.name}' dikunci. Hapus massal & auto-clean dinonaktifkan."
                        } else {
                            "Kunci event '${active.name}' dibuka."
                        },
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _controls.update {
                    it.copy(snackbarMessage = t.message ?: "Gagal mengubah status kunci event.")
                }
            }
        }
    }

    fun setFilter(filter: GalleryFilter) {
        _controls.update { it.copy(filter = filter) }
    }

    fun setSort(sort: GallerySort) {
        _controls.update { it.copy(sort = sort) }
    }

    fun setSearchQuery(query: String) {
        _controls.update { it.copy(searchQuery = query) }
    }

    fun retryAllFailed() {
        viewModelScope.launch {
            try {
                val settings = withContext(ioDispatcher) {
                    settingsDataStore.settingsFlow.first()
                }
                if (settings.offlineTetherMode) {
                    _controls.update {
                        it.copy(
                            snackbarMessage = "Mode Offline aktif. Hubungkan akun Google Drive untuk mengulang upload.",
                        )
                    }
                    return@launch
                }

                val poolState = uploadCoordinator.poolState.value
                when (poolState.poolError) {
                    UploadPoolError.AuthExpired -> {
                        _controls.update {
                            it.copy(
                                snackbarMessage = "Upload dijeda karena sesi Google Drive kedaluwarsa. Login ulang terlebih dahulu.",
                            )
                        }
                        return@launch
                    }

                    UploadPoolError.DriveQuotaFull -> {
                        _controls.update {
                            it.copy(
                                snackbarMessage = "Upload dijeda karena kuota Google Drive penuh. Kosongkan ruang Drive terlebih dahulu.",
                            )
                        }
                        return@launch
                    }

                    is UploadPoolError.NetworkOffline,
                    UploadPoolError.None,
                    -> Unit
                }

                val requeued = withContext(ioDispatcher) {
                    uploadCoordinator.retryFailed()
                }
                if (poolState.poolError is UploadPoolError.NetworkOffline ||
                    (poolState.isPaused && poolState.poolError == UploadPoolError.None)
                ) {
                    uploadCoordinator.resume()
                }
                _controls.update {
                    it.copy(
                        snackbarMessage = if (requeued > 0) {
                            "$requeued foto gagal dimasukkan kembali ke antrean upload."
                        } else {
                            "Tidak ada foto gagal yang memenuhi syarat retry."
                        },
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _controls.update {
                    it.copy(snackbarMessage = t.message ?: "Gagal mengulang upload.")
                }
            }
        }
    }

    fun enterSelectionMode(photoId: Long) {
        val photo = uiState.value.dateGroups
            .asSequence()
            .flatMap { it.photos.asSequence() }
            .firstOrNull { it.id == photoId }
        _controls.update { current ->
            current.copy(
                selectedPhotoIds = current.selectedPhotoIds + photoId,
                anchorDateKey = photo?.captureDateKey ?: current.anchorDateKey,
            )
        }
    }

    fun togglePhotoSelection(photoId: Long) {
        val photo = uiState.value.dateGroups
            .asSequence()
            .flatMap { it.photos.asSequence() }
            .firstOrNull { it.id == photoId }
        _controls.update { current ->
            val next = if (photoId in current.selectedPhotoIds) {
                current.selectedPhotoIds - photoId
            } else {
                current.selectedPhotoIds + photoId
            }
            val nextAnchor = when {
                next.isEmpty() -> null
                current.anchorDateKey != null -> current.anchorDateKey
                else -> photo?.captureDateKey
            }
            current.copy(
                selectedPhotoIds = next,
                anchorDateKey = nextAnchor,
            )
        }
    }

    fun clearSelection() {
        _controls.update {
            it.copy(
                selectedPhotoIds = emptySet(),
                anchorDateKey = null,
            )
        }
    }

    fun toggleSelectDate(dateKey: String) {
        val group = uiState.value.dateGroups.firstOrNull { it.dateKey == dateKey } ?: return
        val groupIds = group.photos.map { it.id }.toSet()
        if (groupIds.isEmpty()) return

        _controls.update { current ->
            val allAlreadySelected = groupIds.all { it in current.selectedPhotoIds }
            val next = if (allAlreadySelected) {
                current.selectedPhotoIds - groupIds
            } else {
                current.selectedPhotoIds + groupIds
            }
            current.copy(
                selectedPhotoIds = next,
                anchorDateKey = if (next.isEmpty()) null else dateKey,
            )
        }
    }

    fun selectSmartAllInAnchorDate() {
        val state = uiState.value
        val targetDateKey = state.anchorDateKey ?: state.dateGroups.firstOrNull()?.dateKey ?: return
        val groupIds = state.dateGroups
            .firstOrNull { it.dateKey == targetDateKey }
            ?.photos
            ?.map { it.id }
            ?.toSet()
            .orEmpty()
        if (groupIds.isEmpty()) return

        _controls.update { current ->
            current.copy(
                selectedPhotoIds = current.selectedPhotoIds + groupIds,
                anchorDateKey = targetDateKey,
            )
        }
    }

    fun selectSmartUploadedOnly() {
        val scopePhotos = resolveSmartSelectionScope()
        val uploadedIds = scopePhotos
            .filter { it.uploadStatus == UploadStatus.UPLOADED }
            .map { it.id }
            .toSet()

        _controls.update { current ->
            if (uploadedIds.isEmpty()) {
                current.copy(snackbarMessage = "Tidak ada foto berstatus Uploaded pada cakupan ini.")
            } else {
                current.copy(
                    selectedPhotoIds = uploadedIds,
                    anchorDateKey = current.anchorDateKey ?: scopePhotos.firstOrNull()?.captureDateKey,
                )
            }
        }
    }

    fun selectSmartUnpinnedOnly() {
        val scopePhotos = resolveSmartSelectionScope()
        val unpinnedIds = scopePhotos
            .filter { it.localState != LocalStorageState.KEPT_PINNED }
            .map { it.id }
            .toSet()

        _controls.update { current ->
            if (unpinnedIds.isEmpty()) {
                current.copy(snackbarMessage = "Semua foto pada cakupan ini sudah di-Keep/Pin.")
            } else {
                current.copy(
                    selectedPhotoIds = unpinnedIds,
                    anchorDateKey = current.anchorDateKey ?: scopePhotos.firstOrNull()?.captureDateKey,
                )
            }
        }
    }

    fun togglePinSelected() {
        val selectedIds = uiState.value.selectedPhotoIds.toList()
        if (selectedIds.isEmpty()) return

        viewModelScope.launch {
            _controls.update { it.copy(isBusy = true) }
            try {
                val selectedPhotos = resolvePhotosByIds(selectedIds)
                val pinnable = selectedPhotos.filter {
                    it.localState == LocalStorageState.LOCAL_FULL ||
                        it.localState == LocalStorageState.KEPT_PINNED
                }
                val shouldPin = pinnable.isEmpty() ||
                    pinnable.any { it.localState != LocalStorageState.KEPT_PINNED }

                val updatedIds = withContext(ioDispatcher) {
                    storageManager.setPinnedSafe(photoIds = selectedIds, pinned = shouldPin)
                }
                _controls.update {
                    it.copy(
                        selectedPhotoIds = emptySet(),
                        anchorDateKey = null,
                        snackbarMessage = if (updatedIds.isEmpty()) {
                            "Tidak ada foto lokal penuh yang dapat diubah status Pin."
                        } else if (shouldPin) {
                            "${updatedIds.size} foto di-Keep/Pin (kebal hapus massal & auto-clean)."
                        } else {
                            "${updatedIds.size} foto dilepas dari Keep/Pin."
                        },
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _controls.update {
                    it.copy(snackbarMessage = t.message ?: "Gagal memperbarui status Keep/Pin.")
                }
            } finally {
                _controls.update { it.copy(isBusy = false) }
            }
        }
    }

    fun pasteEditToSelected() {
        val selectedIds = uiState.value.selectedPhotoIds.toList()
        if (selectedIds.isEmpty()) return
        val copied = editRecipeClipboard.copiedRecipe.value
        if (copied == null) {
            _controls.update {
                it.copy(snackbarMessage = "Belum ada resep edit yang disalin. Salin dari Live Preview terlebih dahulu.")
            }
            return
        }

        viewModelScope.launch {
            _controls.update { it.copy(isBusy = true) }
            try {
                val updatedCount = withContext(ioDispatcher) {
                    editPresetManager.pasteEditRecipe(
                        recipe = copied,
                        targetPhotoIds = selectedIds,
                    )
                }
                _controls.update {
                    it.copy(
                        selectedPhotoIds = emptySet(),
                        anchorDateKey = null,
                        snackbarMessage = "Resep edit ditempel ke $updatedCount foto (non-destructive).",
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _controls.update {
                    it.copy(snackbarMessage = t.message ?: "Gagal menempel resep edit secara massal.")
                }
            } finally {
                _controls.update { it.copy(isBusy = false) }
            }
        }
    }

    fun deleteLocalSelected() {
        val selectedIds = uiState.value.selectedPhotoIds.toList()
        if (selectedIds.isEmpty()) return

        viewModelScope.launch {
            _controls.update { it.copy(isBusy = true) }
            try {
                val snapshotPhotos = resolvePhotosByIds(selectedIds).associateBy { it.id }
                val result = withContext(ioDispatcher) {
                    storageManager.deleteLocalKeepThumbSafe(selectedIds)
                }
                for (convertedId in result.convertedToThumbOnlyIds) {
                    snapshotPhotos[convertedId]?.let { photo ->
                        displayBroadcaster.onPhotoUpdated(
                            photo.copy(
                                localFullPath = null,
                                fullFileSizeBytes = 0L,
                                localState = LocalStorageState.THUMB_ONLY,
                                trashedAtMillis = null,
                            ),
                        )
                    }
                }
                deviceTelemetryMonitor.refreshStorage()

                val converted = result.convertedToThumbOnlyIds.size
                val skipped = result.skippedProtectedIds.size
                val freedLabel = formatBytesCompact(result.freedBytes)
                val message = when {
                    converted > 0 && skipped > 0 ->
                        "$converted foto diubah ke Thumb-Only ($freedLabel dibebaskan). $skipped foto dilindungi dilewati. File Google Drive tetap aman."
                    converted > 0 ->
                        "$converted foto diubah ke Thumb-Only ($freedLabel dibebaskan). File Google Drive tetap aman."
                    else ->
                        "Tidak ada file lokal dihapus: $skipped foto dilindungi (Pending/Uploading/Kept/Event terkunci). File Google Drive tetap aman."
                }

                _controls.update {
                    it.copy(
                        selectedPhotoIds = emptySet(),
                        anchorDateKey = null,
                        snackbarMessage = message,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _controls.update {
                    it.copy(snackbarMessage = t.message ?: "Gagal menghapus file lokal.")
                }
            } finally {
                _controls.update { it.copy(isBusy = false) }
            }
        }
    }

    fun moveSelectedToTrash() {
        val selectedIds = uiState.value.selectedPhotoIds.toList()
        if (selectedIds.isEmpty()) return

        viewModelScope.launch {
            _controls.update { it.copy(isBusy = true) }
            try {
                val snapshotPhotos = resolvePhotosByIds(selectedIds).associateBy { it.id }
                val trashedAt = nowMillis()
                val result = withContext(ioDispatcher) {
                    storageManager.moveToTrashSafe(photoIds = selectedIds, nowMillis = trashedAt)
                }
                for (movedId in result.movedIds) {
                    snapshotPhotos[movedId]?.let { photo ->
                        displayBroadcaster.onPhotoUpdated(
                            photo.copy(
                                localState = LocalStorageState.LOCAL_TRASH,
                                trashedAtMillis = trashedAt,
                            ),
                        )
                    }
                }
                deviceTelemetryMonitor.refreshStorage()

                val moved = result.movedIds.size
                val skipped = result.skippedIds.size
                val message = when {
                    moved > 0 && skipped > 0 ->
                        "$moved foto dipindah ke Sampah ($skipped foto dilindungi dilewati). File Google Drive tetap aman."
                    moved > 0 ->
                        "$moved foto dipindah ke Sampah (auto-hapus 24 jam). File Google Drive tetap aman."
                    else ->
                        "Tidak ada foto dipindah ke Sampah: $skipped foto dilindungi (Pending/Uploading/Kept/Event terkunci). File Google Drive tetap aman."
                }

                _controls.update {
                    it.copy(
                        selectedPhotoIds = emptySet(),
                        anchorDateKey = null,
                        snackbarMessage = message,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _controls.update {
                    it.copy(snackbarMessage = t.message ?: "Gagal memindah foto ke Sampah.")
                }
            } finally {
                _controls.update { it.copy(isBusy = false) }
            }
        }
    }

    fun retrySelectedFailed() {
        val selectedIds = uiState.value.selectedPhotoIds.toList()
        if (selectedIds.isEmpty()) return

        viewModelScope.launch {
            _controls.update { it.copy(isBusy = true) }
            try {
                val settings = withContext(ioDispatcher) {
                    settingsDataStore.settingsFlow.first()
                }
                if (settings.offlineTetherMode) {
                    _controls.update {
                        it.copy(
                            snackbarMessage = "Mode Offline aktif. Hubungkan akun Google Drive untuk mengulang upload.",
                        )
                    }
                    return@launch
                }

                val poolState = uploadCoordinator.poolState.value
                when (poolState.poolError) {
                    UploadPoolError.AuthExpired -> {
                        _controls.update {
                            it.copy(
                                snackbarMessage = "Upload dijeda karena sesi Google Drive kedaluwarsa. Login ulang terlebih dahulu.",
                            )
                        }
                        return@launch
                    }

                    UploadPoolError.DriveQuotaFull -> {
                        _controls.update {
                            it.copy(
                                snackbarMessage = "Upload dijeda karena kuota Google Drive penuh. Kosongkan ruang Drive terlebih dahulu.",
                            )
                        }
                        return@launch
                    }

                    is UploadPoolError.NetworkOffline,
                    UploadPoolError.None,
                    -> Unit
                }

                var enqueued = 0
                withContext(ioDispatcher) {
                    for (chunk in selectedIds.distinct().chunked(EventStorageManager.SQLITE_BIND_CHUNK_SIZE)) {
                        enqueued += photoDao.enqueueBatchForUpload(chunk)
                    }
                }
                if (enqueued > 0) {
                    if (poolState.poolError is UploadPoolError.NetworkOffline ||
                        (poolState.isPaused && poolState.poolError == UploadPoolError.None)
                    ) {
                        uploadCoordinator.resume()
                    } else {
                        uploadCoordinator.kick()
                    }
                }
                _controls.update {
                    it.copy(
                        selectedPhotoIds = emptySet(),
                        anchorDateKey = null,
                        snackbarMessage = if (enqueued > 0) {
                            "$enqueued foto dimasukkan ke antrean upload FIFO."
                        } else {
                            "Tidak ada foto terpilih yang perlu diulang upload."
                        },
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _controls.update {
                    it.copy(snackbarMessage = t.message ?: "Gagal mengulang antrean foto terpilih.")
                }
            } finally {
                _controls.update { it.copy(isBusy = false) }
            }
        }
    }

    fun openTrashSheet() {
        _controls.update { it.copy(isTrashSheetOpen = true) }
    }

    fun closeTrashSheet() {
        _controls.update { it.copy(isTrashSheetOpen = false) }
    }

    fun restoreTrashItem(photoId: Long) {
        viewModelScope.launch {
            _controls.update { it.copy(isBusy = true) }
            try {
                val restored = withContext(ioDispatcher) {
                    storageManager.restoreFromTrash(listOf(photoId))
                }
                deviceTelemetryMonitor.refreshStorage()
                _controls.update {
                    it.copy(
                        snackbarMessage = if (restored > 0) {
                            "Foto dipulihkan ke Galeri lokal."
                        } else {
                            "Foto tidak ditemukan di Sampah."
                        },
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _controls.update {
                    it.copy(snackbarMessage = t.message ?: "Gagal memulihkan foto dari Sampah.")
                }
            } finally {
                _controls.update { it.copy(isBusy = false) }
            }
        }
    }

    fun restoreAllTrash() {
        val trashIds = uiState.value.trashItems.map { it.id }
        if (trashIds.isEmpty()) return

        viewModelScope.launch {
            _controls.update { it.copy(isBusy = true) }
            try {
                val restored = withContext(ioDispatcher) {
                    storageManager.restoreFromTrash(trashIds)
                }
                deviceTelemetryMonitor.refreshStorage()
                _controls.update {
                    it.copy(
                        snackbarMessage = "$restored foto dipulihkan dari Sampah.",
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _controls.update {
                    it.copy(snackbarMessage = t.message ?: "Gagal memulihkan semua item Sampah.")
                }
            } finally {
                _controls.update { it.copy(isBusy = false) }
            }
        }
    }

    fun emptyTrashNow() {
        viewModelScope.launch {
            _controls.update { it.copy(isBusy = true) }
            try {
                val result = withContext(ioDispatcher) {
                    storageManager.emptyTrashNow()
                }
                deviceTelemetryMonitor.refreshStorage()
                val totalCleaned = result.convertedToThumbOnlyIds.size + result.deletedRecordIds.size
                val freedLabel = formatBytesCompact(result.freedBytes)
                _controls.update {
                    it.copy(
                        snackbarMessage = if (totalCleaned > 0) {
                            "Sampah dikosongkan ($totalCleaned item, $freedLabel dibebaskan). File Google Drive tetap aman."
                        } else {
                            "Sampah sudah kosong."
                        },
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _controls.update {
                    it.copy(snackbarMessage = t.message ?: "Gagal mengosongkan Sampah.")
                }
            } finally {
                _controls.update { it.copy(isBusy = false) }
            }
        }
    }

    fun clearSnackbar() {
        _controls.update { it.copy(snackbarMessage = null) }
    }

    private fun resolveSmartSelectionScope(): List<PhotoItemEntity> {
        val state = uiState.value
        val anchor = state.anchorDateKey
        if (anchor != null) {
            val anchorGroup = state.dateGroups.firstOrNull { it.dateKey == anchor }
            if (anchorGroup != null && anchorGroup.photos.isNotEmpty()) {
                return anchorGroup.photos
            }
        }
        return state.dateGroups.flatMap { it.photos }
    }

    private suspend fun resolvePhotosByIds(ids: List<Long>): List<PhotoItemEntity> {
        val distinctIds = ids.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        val cachedById = latestEventPhotos.associateBy { it.id }
        val resolved = ArrayList<PhotoItemEntity>(distinctIds.size)
        val missingIds = ArrayList<Long>()
        for (id in distinctIds) {
            val hit = cachedById[id]
            if (hit != null) {
                resolved += hit
            } else {
                missingIds += id
            }
        }
        if (missingIds.isNotEmpty()) {
            withContext(ioDispatcher) {
                for (chunk in missingIds.chunked(EventStorageManager.SQLITE_BIND_CHUNK_SIZE)) {
                    resolved += photoDao.getByIds(chunk)
                }
            }
        }
        return resolved
    }

    private fun applyFilterAndSearch(
        photos: List<PhotoItemEntity>,
        filter: GalleryFilter,
        searchQuery: String,
    ): List<PhotoItemEntity> {
        val trimmedQuery = searchQuery.trim()
        return photos.filter { photo ->
            val matchesFilter = when (filter) {
                GalleryFilter.ALL -> true
                GalleryFilter.UPLOADED -> photo.uploadStatus == UploadStatus.UPLOADED
                GalleryFilter.PENDING -> photo.uploadStatus == UploadStatus.PENDING ||
                    photo.uploadStatus == UploadStatus.UPLOADING ||
                    photo.uploadStatus == UploadStatus.UNREVIEWED
                GalleryFilter.FAILED -> photo.uploadStatus == UploadStatus.FAILED
                GalleryFilter.KEPT -> photo.localState == LocalStorageState.KEPT_PINNED
            }
            val matchesSearch = trimmedQuery.isEmpty() ||
                photo.fileName.contains(trimmedQuery, ignoreCase = true) ||
                photo.captureDateKey.contains(trimmedQuery, ignoreCase = true)
            matchesFilter && matchesSearch
        }
    }

    private fun buildDateGroups(
        photos: List<PhotoItemEntity>,
        sort: GallerySort,
        selectedIds: Set<Long>,
    ): List<GalleryDateGroup> {
        if (photos.isEmpty()) return emptyList()

        val itemComparator = comparatorForSort(sort)
        val grouped = photos.groupBy { it.captureDateKey }
        val sortedEntries = if (sort == GallerySort.OLDEST) {
            grouped.entries.sortedBy { it.key }
        } else {
            grouped.entries.sortedByDescending { it.key }
        }

        return sortedEntries.map { (dateKey, items) ->
            val ordered = items.sortedWith(itemComparator)
            GalleryDateGroup(
                dateKey = dateKey,
                formattedDate = formatCaptureDateHeader(dateKey),
                photoCount = ordered.size,
                totalBytes = ordered.sumOf { it.fullFileSizeBytes.coerceAtLeast(0L) },
                photos = ordered,
                isAllSelected = ordered.isNotEmpty() && ordered.all { it.id in selectedIds },
            )
        }
    }

    private fun comparatorForSort(sort: GallerySort): Comparator<PhotoItemEntity> = when (sort) {
        GallerySort.NEWEST ->
            compareByDescending<PhotoItemEntity> { it.createdAtMillis }.thenByDescending { it.id }

        GallerySort.OLDEST ->
            compareBy<PhotoItemEntity> { it.createdAtMillis }.thenBy { it.id }

        GallerySort.LARGEST ->
            compareByDescending<PhotoItemEntity> { it.fullFileSizeBytes }
                .thenByDescending { it.createdAtMillis }

        GallerySort.SMALLEST ->
            compareBy<PhotoItemEntity> { it.fullFileSizeBytes }
                .thenByDescending { it.createdAtMillis }

        GallerySort.UPLOAD_STATUS ->
            compareBy<PhotoItemEntity> { uploadStatusRank(it.uploadStatus) }
                .thenByDescending { it.createdAtMillis }
    }

    private fun uploadStatusRank(status: UploadStatus): Int = when (status) {
        UploadStatus.FAILED -> 0
        UploadStatus.UPLOADING -> 1
        UploadStatus.PENDING -> 2
        UploadStatus.UNREVIEWED -> 3
        UploadStatus.UPLOADED -> 4
        UploadStatus.REJECTED -> 5
    }

    companion object {
        fun factory(
            settingsDataStore: SettingsDataStore,
            eventDao: EventDao,
            photoDao: PhotoDao,
            storageManager: EventStorageManager,
            editPresetManager: EditPresetManager,
            editRecipeClipboard: EditRecipeClipboard,
            displayBroadcaster: DisplayStateBroadcaster,
            uploadCoordinator: FifoUploadCoordinator,
            deviceTelemetryMonitor: DeviceTelemetryMonitor,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return GalleryViewModel(
                    settingsDataStore = settingsDataStore,
                    eventDao = eventDao,
                    photoDao = photoDao,
                    storageManager = storageManager,
                    editPresetManager = editPresetManager,
                    editRecipeClipboard = editRecipeClipboard,
                    displayBroadcaster = displayBroadcaster,
                    uploadCoordinator = uploadCoordinator,
                    deviceTelemetryMonitor = deviceTelemetryMonitor,
                ) as T
            }
        }
    }
}
