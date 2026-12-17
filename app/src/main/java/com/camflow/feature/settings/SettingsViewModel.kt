package com.camflow.feature.settings

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.camflow.core.data.db.EventDao
import com.camflow.core.data.db.PhotoDao
import com.camflow.core.data.db.PresetEntity
import com.camflow.core.data.prefs.AppSettings
import com.camflow.core.data.prefs.DisplayMode
import com.camflow.core.data.prefs.ResizeProfile
import com.camflow.core.data.prefs.SettingsDataStore
import com.camflow.core.data.prefs.WatermarkPosition
import com.camflow.core.data.storage.EventStorageManager
import com.camflow.core.edit.EditPresetManager
import com.camflow.core.hardware.formatBytesCompact
import com.camflow.core.theme.AppThemeMode
import com.camflow.core.upload.FifoUploadCoordinator
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val presets: List<PresetEntity> = emptyList(),
    val lockedEventCount: Int = 0,
    val activeQueueCount: Int = 0,
    val canResetDatabase: Boolean = true,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val isBusy: Boolean = false,
)

private data class SettingsFeedbackState(
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val isBusy: Boolean = false,
)

private data class SettingsGuardsSnapshot(
    val lockedEventCount: Int,
    val activeQueueCount: Int,
    val activeUploadSlots: Int,
)

class SettingsViewModel(
    private val settingsDataStore: SettingsDataStore,
    private val editPresetManager: EditPresetManager,
    private val storageManager: EventStorageManager,
    private val eventDao: EventDao,
    private val photoDao: PhotoDao,
    private val uploadCoordinator: FifoUploadCoordinator,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onStorageMutated: suspend () -> Unit = {},
) : ViewModel() {

    private val _feedback = MutableStateFlow(SettingsFeedbackState())

    private val guardsFlow = combine(
        eventDao.observeLockedEventCount(),
        photoDao.observeActiveQueueCount(),
        uploadCoordinator.poolState,
    ) { lockedCount, activeQueueCount, poolState ->
        SettingsGuardsSnapshot(
            lockedEventCount = lockedCount,
            activeQueueCount = activeQueueCount,
            activeUploadSlots = poolState.activeUploads.size,
        )
    }

    val uiState: StateFlow<SettingsUiState> = combine(
        settingsDataStore.settingsFlow,
        editPresetManager.observePresets(),
        guardsFlow,
        _feedback,
    ) { settings, presets, guards, feedback ->
        SettingsUiState(
            settings = settings,
            presets = presets,
            lockedEventCount = guards.lockedEventCount,
            activeQueueCount = guards.activeQueueCount,
            canResetDatabase = guards.lockedEventCount == 0 &&
                guards.activeQueueCount == 0 &&
                guards.activeUploadSlots == 0,
            statusMessage = feedback.statusMessage,
            errorMessage = feedback.errorMessage,
            isBusy = feedback.isBusy,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = SettingsUiState(),
    )

    fun setThemeMode(mode: AppThemeMode) {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                settingsDataStore.setThemeMode(mode)
            }
        }
    }

    fun setResizeProfile(profile: ResizeProfile) {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                settingsDataStore.setResizeProfile(profile)
            }
        }
    }

    fun setWatermarkConfig(
        enabled: Boolean,
        logoPath: String?,
        position: WatermarkPosition,
        opacity: Float,
        text: String? = null,
    ) {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                val resolvedText = text ?: settingsDataStore.settingsFlow.first().watermarkText
                settingsDataStore.setWatermarkConfig(
                    enabled = enabled,
                    logoPath = logoPath,
                    position = position,
                    opacity = opacity.coerceIn(0f, 1f),
                    text = resolvedText,
                )
            }
        }
    }

    fun setDisplayMode(mode: DisplayMode) {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                settingsDataStore.setDisplayMode(mode)
            }
        }
    }

    fun setDisplayPort(port: Int) {
        if (port !in SettingsDataStore.MIN_DISPLAY_PORT..SettingsDataStore.MAX_DISPLAY_PORT) {
            _feedback.update {
                it.copy(
                    statusMessage = null,
                    errorMessage = "Port harus berada di rentang ${SettingsDataStore.MIN_DISPLAY_PORT}-${SettingsDataStore.MAX_DISPLAY_PORT}.",
                )
            }
            return
        }
        viewModelScope.launch {
            withContext(ioDispatcher) {
                settingsDataStore.setDisplayPort(port)
            }
            _feedback.update {
                it.copy(
                    statusMessage = "Port External Display disimpan: $port.",
                    errorMessage = null,
                )
            }
        }
    }

    fun setDisplayAutoStart(enabled: Boolean) {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                settingsDataStore.setDisplayAutoStart(enabled)
            }
        }
    }

    fun setAutoPurgeTrash24h(enabled: Boolean) {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                settingsDataStore.setAutoPurgeTrash24h(enabled)
            }
        }
    }

    fun reportError(message: String) {
        _feedback.update {
            it.copy(
                statusMessage = null,
                errorMessage = message,
            )
        }
    }

    fun importPresetFile(
        name: String,
        file: File,
        deleteSourceAfterImport: Boolean = false,
    ) {
        val ext = file.extension.lowercase(Locale.US)
        if (ext != "xmp" && ext != "cube") {
            _feedback.update {
                it.copy(
                    statusMessage = null,
                    errorMessage = "Format preset tidak didukung (.$ext). Gunakan file .xmp atau .cube.",
                )
            }
            if (deleteSourceAfterImport) {
                viewModelScope.launch {
                    withContext(NonCancellable + ioDispatcher) {
                        runCatching { file.delete() }
                    }
                }
            }
            return
        }

        val resolvedName = name.trim().ifBlank { file.nameWithoutExtension.ifBlank { "Preset" } }
        viewModelScope.launch {
            _feedback.update { it.copy(isBusy = true, statusMessage = null, errorMessage = null) }
            try {
                val result = withContext(ioDispatcher) {
                    when (ext) {
                        "xmp" -> editPresetManager.importXmpPreset(resolvedName, file)
                        "cube" -> editPresetManager.importCubeLutPreset(resolvedName, file)
                        else -> Result.failure(IllegalArgumentException("Unsupported preset format: .$ext"))
                    }
                }
                result.fold(
                    onSuccess = { preset ->
                        _feedback.update {
                            it.copy(
                                statusMessage = "Preset '${preset.name}' berhasil diimpor.",
                                errorMessage = null,
                            )
                        }
                    },
                    onFailure = { err ->
                        _feedback.update {
                            it.copy(
                                statusMessage = null,
                                errorMessage = err.message ?: "Gagal mengimpor file preset.",
                            )
                        }
                    },
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _feedback.update {
                    it.copy(
                        statusMessage = null,
                        errorMessage = t.message ?: "Gagal mengimpor file preset.",
                    )
                }
            } finally {
                if (deleteSourceAfterImport) {
                    withContext(NonCancellable + ioDispatcher) {
                        runCatching { file.delete() }
                    }
                }
                _feedback.update { it.copy(isBusy = false) }
            }
        }
    }

    fun deletePreset(presetId: Long) {
        viewModelScope.launch {
            _feedback.update { it.copy(isBusy = true, statusMessage = null, errorMessage = null) }
            try {
                val deleted = withContext(ioDispatcher) {
                    val activePresetId = settingsDataStore.settingsFlow.first().activePresetId
                    val removed = editPresetManager.deletePreset(presetId)
                    if (removed && activePresetId == presetId) {
                        settingsDataStore.setActivePresetId(null)
                    }
                    removed
                }
                _feedback.update {
                    if (deleted) {
                        it.copy(statusMessage = "Preset dihapus.", errorMessage = null)
                    } else {
                        it.copy(statusMessage = null, errorMessage = "Preset tidak ditemukan.")
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _feedback.update {
                    it.copy(
                        statusMessage = null,
                        errorMessage = t.message ?: "Gagal menghapus preset.",
                    )
                }
            } finally {
                _feedback.update { it.copy(isBusy = false) }
            }
        }
    }

    fun cleanUploadedCache() {
        if (uploadCoordinator.isAutoCleanupSuppressed) {
            _feedback.update {
                it.copy(
                    statusMessage = null,
                    errorMessage = "Pembersihan cache dikunci karena kuota Google Drive penuh.",
                )
            }
            return
        }

        viewModelScope.launch {
            _feedback.update { it.copy(isBusy = true, statusMessage = null, errorMessage = null) }
            try {
                val keepLastN = withContext(ioDispatcher) {
                    settingsDataStore.settingsFlow.first().autoCleanKeepLastN
                }
                val result = withContext(ioDispatcher) {
                    storageManager.cleanUploadedToThumbOnly(keepLastN)
                }
                onStorageMutated()
                val count = result.convertedToThumbOnlyIds.size
                val freedLabel = formatBytesCompact(result.freedBytes)
                _feedback.update {
                    it.copy(
                        statusMessage = if (count > 0) {
                            "Berhasil membersihkan $count foto uploaded ($freedLabel dibebaskan). File PIN & Pending tetap aman."
                        } else {
                            "Tidak ada file uploaded lama yang perlu dibersihkan (keep $keepLastN terakhir)."
                        },
                        errorMessage = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _feedback.update {
                    it.copy(
                        statusMessage = null,
                        errorMessage = t.message ?: "Gagal membersihkan cache uploaded.",
                    )
                }
            } finally {
                _feedback.update { it.copy(isBusy = false) }
            }
        }
    }

    fun resetAndVacuumDatabase() {
        viewModelScope.launch {
            _feedback.update { it.copy(isBusy = true, statusMessage = null, errorMessage = null) }
            try {
                val observedLocked = uiState.value.lockedEventCount
                val observedQueue = uiState.value.activeQueueCount
                val activeSlots = uploadCoordinator.poolState.value.activeUploads.size

                val dbLocked = withContext(ioDispatcher) { eventDao.countLockedEvents() }
                val lockedCount = maxOf(observedLocked, dbLocked)
                if (lockedCount > 0) {
                    _feedback.update {
                        it.copy(
                            statusMessage = null,
                            errorMessage = "Reset DB diblokir: masih ada $lockedCount event terkunci. Buka kunci event terlebih dahulu.",
                        )
                    }
                    return@launch
                }

                val dbQueueCount = withContext(ioDispatcher) { photoDao.countActiveQueuePhotos() }
                val totalActiveQueue = maxOf(observedQueue, dbQueueCount)
                if (totalActiveQueue > 0 || activeSlots > 0) {
                    _feedback.update {
                        it.copy(
                            statusMessage = null,
                            errorMessage = "Reset DB diblokir: masih ada antrean upload aktif ($totalActiveQueue antrean, $activeSlots slot berjalan).",
                        )
                    }
                    return@launch
                }

                val result = withContext(ioDispatcher) {
                    storageManager.resetAndVacuumDb(activeUploadingCount = activeSlots)
                }
                result.fold(
                    onSuccess = {
                        withContext(ioDispatcher) {
                            settingsDataStore.setActiveEventId(null)
                            settingsDataStore.setActivePresetId(null)
                        }
                        onStorageMutated()
                        _feedback.update {
                            it.copy(
                                statusMessage = "Database berhasil di-reset dan di-VACUUM. File di Google Drive tetap aman.",
                                errorMessage = null,
                            )
                        }
                    },
                    onFailure = { err ->
                        _feedback.update {
                            it.copy(
                                statusMessage = null,
                                errorMessage = err.message ?: "Reset & VACUUM database ditolak.",
                            )
                        }
                    },
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _feedback.update {
                    it.copy(
                        statusMessage = null,
                        errorMessage = t.message ?: "Gagal melakukan reset & VACUUM database.",
                    )
                }
            } finally {
                _feedback.update { it.copy(isBusy = false) }
            }
        }
    }

    fun clearMessages() {
        _feedback.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    companion object {
        fun factory(
            settingsDataStore: SettingsDataStore,
            editPresetManager: EditPresetManager,
            storageManager: EventStorageManager,
            eventDao: EventDao,
            photoDao: PhotoDao,
            uploadCoordinator: FifoUploadCoordinator,
            onStorageMutated: suspend () -> Unit = {},
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return SettingsViewModel(
                    settingsDataStore = settingsDataStore,
                    editPresetManager = editPresetManager,
                    storageManager = storageManager,
                    eventDao = eventDao,
                    photoDao = photoDao,
                    uploadCoordinator = uploadCoordinator,
                    onStorageMutated = onStorageMutated,
                ) as T
            }
        }
    }
}
