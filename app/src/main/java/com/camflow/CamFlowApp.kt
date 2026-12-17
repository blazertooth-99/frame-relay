package com.camflow

import android.app.Application
import com.camflow.core.data.db.CamFlowDatabase
import com.camflow.core.data.prefs.SettingsDataStore
import com.camflow.core.data.storage.EventStorageManager
import com.camflow.core.display.DisplayStateBroadcaster
import com.camflow.core.display.HdmiPresentationManager
import com.camflow.core.display.LocalDisplayServer
import com.camflow.core.edit.EditPresetManager
import com.camflow.core.edit.EditRecipeClipboard
import com.camflow.core.edit.QuickEditProcessor
import com.camflow.core.hardware.DeviceTelemetryMonitor
import com.camflow.core.hardware.UsbDeviceMonitor
import com.camflow.core.imaging.FastExportPipeline
import com.camflow.core.imaging.WatermarkConfig
import com.camflow.core.upload.DriveApiClient
import com.camflow.core.upload.DriveAuthManager
import com.camflow.core.upload.FifoUploadCoordinator
import com.camflow.core.upload.ResumableUploader
import com.camflow.core.upload.RetryUploadWorker
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient

class CamFlowApp : Application() {

    val database: CamFlowDatabase by lazy {
        CamFlowDatabase.getInstance(this)
    }

    val settingsDataStore: SettingsDataStore by lazy {
        SettingsDataStore(this)
    }

    val storageManager: EventStorageManager by lazy {
        EventStorageManager.fromDatabase(database)
    }

    val usbDeviceMonitor: UsbDeviceMonitor by lazy {
        UsbDeviceMonitor(this)
    }

    val deviceTelemetryMonitor: DeviceTelemetryMonitor by lazy {
        DeviceTelemetryMonitor(this)
    }

    val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder().build()
    }

    val driveAuthManager: DriveAuthManager by lazy {
        DriveAuthManager(this)
    }

    val driveApiClient: DriveApiClient by lazy {
        DriveApiClient(okHttpClient)
    }

    val resumableUploader: ResumableUploader by lazy {
        ResumableUploader(okHttpClient)
    }

    val fastExportPipeline: FastExportPipeline by lazy {
        FastExportPipeline()
    }

    val editPresetManager: EditPresetManager by lazy {
        EditPresetManager(
            presetDao = database.presetDao(),
            photoDao = database.photoDao(),
            presetsDir = File(filesDir, "presets"),
        )
    }

    val editRecipeClipboard: EditRecipeClipboard by lazy {
        EditRecipeClipboard()
    }

    val quickEditProcessor: QuickEditProcessor by lazy {
        QuickEditProcessor(
            lutLoader = { presetId -> editPresetManager.loadCubeLut(presetId) },
        )
    }

    val uploadScope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    val displayBroadcaster: DisplayStateBroadcaster by lazy {
        DisplayStateBroadcaster()
    }

    val localDisplayServer: LocalDisplayServer by lazy {
        LocalDisplayServer(
            broadcaster = displayBroadcaster,
            photoLookup = { photoId -> database.photoDao().getById(photoId) },
            allowedRoots = listOf(filesDir, cacheDir),
            scope = uploadScope,
        )
    }

    val hdmiPresentationManager: HdmiPresentationManager by lazy {
        HdmiPresentationManager(
            context = this,
            broadcaster = displayBroadcaster,
        )
    }

    val uploadCoordinator: FifoUploadCoordinator by lazy {
        FifoUploadCoordinator(
            photoDao = database.photoDao(),
            eventDao = database.eventDao(),
            tokenProvider = driveAuthManager,
            uploader = resumableUploader,
            driveApiClient = driveApiClient,
            scope = uploadScope,
            exportForUpload = { photo ->
                val settings = settingsDataStore.settingsFlow.first()
                val sourcePath = requireNotNull(photo.localFullPath) {
                    "Photo ${photo.id} has no localFullPath for export"
                }
                val exportDir = File(cacheDir, "exports/photo_${photo.id}")
                quickEditProcessor.exportWithRecipe(
                    pipeline = fastExportPipeline,
                    originalFile = File(sourcePath),
                    exportDir = exportDir,
                    resizeProfile = settings.resizeProfile,
                    watermarkConfig = WatermarkConfig(
                        enabled = settings.watermarkEnabled,
                        logoPath = settings.watermarkLogoPath,
                        position = settings.watermarkPosition,
                        opacity = settings.watermarkOpacity,
                        text = settings.watermarkText,
                    ),
                    recipeJson = photo.editRecipeJson,
                )
            },
            onScheduleWorkFallback = {
                RetryUploadWorker.enqueue(this)
            },
            onPhotoUploaded = { photo ->
                displayBroadcaster.onPhotoUploaded(photo)
            },
            deleteTempExportFile = { file ->
                runCatching {
                    file.delete()
                    file.parentFile?.takeIf { it.name.startsWith("photo_") }?.delete()
                }
            },
        )
    }
}
