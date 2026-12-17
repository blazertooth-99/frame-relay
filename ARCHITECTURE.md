# FrameRelay Architecture

## 4-Tier System Overview

```text
+-------------------------------------------------------------------+
| Tier 4: UI Layer (Jetpack Compose + Material 3 + 3-Theme Tokens)  |
|  feature/login | feature/dashboard | feature/preview |            |
|  feature/gallery | feature/settings                               |
+---------------------------------+---------------------------------+
                                  | StateFlow / Intent
+---------------------------------v---------------------------------+
| Tier 3: Domain & Orchestration                                    |
|  EventStorageManager (4-state Cache/Trash + Select-by-Date)       |
|  DisplayStateBroadcaster | QuickEditController | QueueCoordinator |
+---------+-----------------------+-----------------------+---------+
          |                       |                       |
+---------v---------+   +---------v---------+   +---------v---------+
| Tier 2: Pipelines |   | Tier 2: Data/WAL  |   | Tier 2: Display   |
|  core/hardware    |   |  core/data/db     |   |  core/display     |
|  (USB PTP JPG)    |   |  (Room WAL, DAOs) |   |  (Ktor WS :8080,  |
|  core/imaging     |   |  core/data/prefs  |   |   HDMI Present.)  |
|  (Resize/LUT/WM)  |   |  (DataStore)      |   |                   |
|  core/upload      |   |                   |   |                   |
|  (Drive 3-FIFO)   |   |                   |   |                   |
+---------+---------+   +---------+---------+   +---------+---------+
          |                       |                       |
+---------v-----------------------v-----------------------v---------+
| Tier 1: Platform & OS Services (Android 8–15, minSdk 26/target 35)|
|  UsbManager | connectedDevice FGS | WorkManager | Credential Mgr  |
|  Internal filesDir / cacheDir | SQLite WAL (camflow.db)           |
+-------------------------------------------------------------------+
```

## Package Boundaries & Layer Contracts
- `com.camflow.core.theme`: Immutable 3-theme color tokens (`AppThemeMode`, `CamFlowColors`), typography (`Inter` + `JetBrains Mono` `tnum`), `CamFlowTheme`. No data or hardware imports.
- `com.camflow.core.data.prefs`: `SettingsDataStore` (`AppSettings`, `UploadMode`, `ResizeProfile`, `DisplayMode`, `WatermarkPosition`).
- `com.camflow.core.data.db`: Room WAL database (`CamFlowDatabase`), entities (`EventFolderEntity`, `PhotoItemEntity`, `PresetEntity`), `StorageBreakdown`, DAOs (`EventDao`, `PhotoDao`, `PresetDao`), `CamFlowTypeConverters`. Zero UI/hardware imports.
- `com.camflow.core.data.storage`: `EventStorageManager` — single owner of local file deletion, 4-state transitions, Select-by-Date filtering, 24h Trash purge, and guarded `VACUUM`.
- `com.camflow.core.hardware`: USB-C OTG PTP engine (`PtpConstants`, `CameraVendorProfile`, pure-JVM `PtpPacketCodec`, `PtpFormatFilter`, `ExifDateExtractor`, `UsbDeviceMonitor`, `PtpTransport` / `UsbBulkPtpTransport`, `UsbPtpEngine`). Zero UI/DB imports; emits `CapturedPhotoEvent` via `SharedFlow` on `Dispatchers.IO`.
- `com.camflow.core.imaging`: Pure-JVM `ImageMath`, non-destructive `WatermarkRenderer`, `FastExportPipeline` (EXIF orientation + `optionalTransform: ((Bitmap) -> Bitmap)?` hook for Task 5 `.xmp`/`.cube`/Crop + `ResizeProfile` + atomic write + MD5 + ~40 KB thumbnail), and offline ZXing `QrGenerator` (`#FFFFFF` / `#09090B` locked). Zero UI/DB imports.
- `com.camflow.core.upload`: Pure-JVM `DriveJsonCodec` (no `org.json`), `DriveAuthManager` (AndroidX Credential Manager + restricted `drive.file` scope + Offline Mode), `DriveApiClient` (1× folder `anyone:reader` permission, typed HTTP exceptions), `DriveFileUploader` / `ResumableUploader` (2 MiB chunked `RandomAccessFile` streaming + offset resume + MD5 check), `UploadBackoffPolicy` (`5s → 15s → 30s`), `FifoUploadCoordinator` (`Semaphore(3)` FIFO, atomic `PhotoDao.markUploading`, `onPhotoUploaded` hook for Task 4 External Display, `autoCleanupSuppressed` on 403 quota full), `TetherForegroundService` (Android 15 `connectedDevice` FGS only), and `RetryUploadWorker` (`WorkManager` `CONNECTED` offline/unplug handoff).
- `com.camflow.core.display`: `DisplayModels` (`DisplaySyncMode`, `DisplayQrStatus`, `DisplayedPhoto`, `DisplayFrameState`, `DisplayServerState`, `HdmiDisplayState`), pure-JVM `DisplayJsonCodec` (RFC 8259 JSON encoder + `StrictJsonObjectValidator` + ZXing `#FFFFFF`/`#09090B` SVG QR), `DisplayStateBroadcaster` (single `StateFlow<DisplayFrameState>` source of truth enforcing Offline Tether QR suppression & `AUTO_ALL`/`STARRED_ONLY`/`MANUAL_ONLY` rules), `LocalNetworkAddressResolver`, offline `ExternalDisplayHtml` (16:9 `65fr/35fr` pro-camera viewer with 3s auto-reconnect), `LocalDisplayServer` (Ktor CIO `:8080`, per-client WS `StateFlow` collector, canonical-path-confined `/api/photo/{id}` disk streaming, offline `/api/qr/{id}` SVG), and `HdmiPresentationManager` (`DisplayManager` + `WeakReference<Activity>` `Presentation` backup with EXIF orientation + `collectLatest`). Zero Room DB schema changes; hooked from `FifoUploadCoordinator.onPhotoUploaded`.
- `com.camflow.core.edit`: Isolated non-destructive Quick Edit engine (`EditRecipeModels`, pure-JVM `EditRecipeCodec`, XXE-safe `XmpBasicParser`, streaming `CubeLutParser` + deterministic `CubeLutEvaluator`, `CropAndRatioEngine` with anti-OOM `computeSafeDecodeTargetEdge`, OpenGL ES 3.0 `GpuLutRenderer` + 64-row strip `SoftwareQuickEditRenderer`, Room-backed `EditPresetManager` with 4-entry `cacheEpoch` LRU LUT cache & Copy-Paste/Reset batch ops, and `QuickEditProcessor` on `Dispatchers.Default.limitedParallelism(2)` hooked into `FastExportPipeline` with zero-overhead identity passthrough). Zero Room DB schema changes (uses existing `PhotoItemEntity.editRecipeJson` & `PresetEntity`).
- `com.camflow.ui.components`: Reusable pro-camera Compose primitives (`FrameRelayStatusBar` with live `BatteryManager` `%`/`°C` telemetry, `StatusBadge`, `QueueRow`, immutable `#FFFFFF`/`#09090B` `QrCodeSurface`, `RecoveryBanner`, 4-segment `StorageBreakdownBar`).
- `com.camflow.ui.navigation` & `com.camflow.MainActivity`: Single-activity Compose `NavHost` (`LOGIN`, `DASHBOARD`, `PREVIEW`, `GALLERY`, `SETTINGS`), flat 4-tab `BottomNav` (hidden on Login), live 3-theme `CamFlowTheme` root (`collectAsStateWithLifecycle` for lint-safe `startDestination`), Android 15 system-bar contrast sync, startup `autoPurgeTrash24h` & `displayAutoStart` wiring, USB `onNewIntent` hot-plug handling, and `HdmiPresentationManager` `attachActivity`/`detachActivity` lifecycle binding.
- `com.camflow.feature.login` / `dashboard` / `settings`: Unidirectional `@Immutable` `UiState` + `StateFlow` ViewModels (`LoginViewModel`, `DashboardViewModel`, `SettingsViewModel`) wired directly to Task 1–5 engines (zero hardcoded dummy data, zero Main-Thread disk I/O).
- `com.camflow.feature.preview` / `gallery`: Full UI Media layer replacing Task 6 stubs — `LivePreviewViewModel`/`LivePreviewScreen` (non-blocking Unreviewed Filmstrip + `Auto-Advance`, pinch/double-tap zoom canvas, Quick Culling `Star`/`Reject`/`Push TV`/`Upload Now`, Quick Editor `ModalBottomSheet` with all 10 XMP tone sliders + `.cube` 3D LUT + 5 Crop ratios + shared `EditRecipeClipboard`, `#FFFFFF` QR card) and `GalleryViewModel`/`GalleryScreen` (Event Switcher + `Lock Event`, 4-segment storage bar, 5 filters/search/5 sorts, `captureDateKey` date-grouped 3-col Coil 3 `LazyVerticalGrid` with 1-tap `Pilih Tanggal` + 3 Smart Selection Pills, Safety-Locked `Hapus Lokal (Thumb-Only)` & `Ke Sampah`, and 24h Trash Drawer `ModalBottomSheet`). Zero Room DB schema changes.

## Async Capture → Fork → Preview / Upload Pipeline
```text
Camera (USB-C OTG PTP)
  └─> UsbPtpEngine (skip RAW; ObjectAdded -> GetObjectInfo -> GetObject JPG)
        ├─> Save full JPG to filesDir + generate ~40 KB thumb in cacheDir
        ├─> Parse EXIF DateTimeOriginal -> captureDateKey (YYYY-MM-DD)
        ├─> Insert PhotoItemEntity (Room WAL, LOCAL_FULL)
        │
        ├─[Fork A: Local Instant UI]──> Live Preview / Unreviewed Filmstrip / Local WS Display
        └─[Fork B: Cloud Queue]───────> FastExport (2048px Q85 + optional LUT/Watermark)
                                          └─> Semaphore(3) FIFO Resumable Upload (connectedDevice FGS)
                                                └─> Update driveFileId/driveFileUrl + Push QR to Display
```

## Room SQLite Schema (`camflow.db`, WAL Mode, v1)
- **Journal Mode:** `JournalMode.WRITE_AHEAD_LOGGING`, `exportSchema = true`, NO `fallbackToDestructiveMigration()`.
- **`event_folders`:** `id (PK)`, `name`, `driveFolderId`, `driveFolderUrl`, `isLocked`, `createdAtMillis`.
- **`photos`:** `id (PK)`, `eventId (FK -> event_folders CASCADE)`, `fileName`, `captureDateKey`, `localFullPath`, `thumbPath`, `fullFileSizeBytes`, `thumbFileSizeBytes`, `exifJson`, `uploadStatus`, `localState`, `isStarred`, `editRecipeJson`, `uploadSessionUri`, `uploadedBytes`, `driveFileId`, `driveFileUrl`, `retryCount`, `lastError`, `trashedAtMillis`, `createdAtMillis`. **Zero BLOB columns.**
  - Indices: `(captureDateKey)`, `(eventId)`, `(uploadStatus, localState)`.
- **`presets`:** `id (PK)`, `name`, `type (XMP_BASIC | CUBE_LUT)`, `filePath`, `parsedParamsJson`, `createdAtMillis`.
- **4 `LocalStorageState` values:** `LOCAL_FULL`, `KEPT_PINNED`, `THUMB_ONLY`, `LOCAL_TRASH`.
