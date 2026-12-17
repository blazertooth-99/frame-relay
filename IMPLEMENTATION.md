# FrameRelay Implementation Spec

## Task 1: Context Bootstrap, Scaffold, 3-Theme & Room DB (WAL)

### 1.1 Build & Manifest Baseline
- Kotlin `2.0.21`, AGP `8.7.2`, Gradle `8.10.2`, KSP `2.0.21-1.0.28`, Room `2.6.1` (`room { schemaDirectory("$projectDir/schemas") }`).
- `minSdk = 26`, `targetSdk = 35`, `compileSdk = 35`, JVM target 17.
- Manifest permissions: `INTERNET`, `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `POST_NOTIFICATIONS`.
- USB host feature: `android.hardware.usb.host` (`required = false`), `res/xml/usb_device_filter.xml` covers USB class `6` (PTP/MTP) + Sony (`0x054c`), Canon (`0x04a9`), Nikon (`0x04b0`), Fujifilm (`0x04cb`).

### 1.2 3-Theme Environmental Design System
- `AppThemeMode`: `INDOOR_STUDIO` (default `#18181B` / `#FF6B2B`), `OUTDOOR_DAYLIGHT` (WCAG AAA `#F5F5F2` / `#D9480F`), `NIGHT_DARKROOM` (Pure OLED `#000000` / `#DC2626`).
- Immutable QR invariant across all modes: `qrBackground = #FFFFFF`, `qrForeground = #09090B`.
- 4-segment storage bar tokens map to each theme's semantic colors: `storageUploaded` (`statusSuccess`), `storageKept` (`statusInfo`), `storagePending` (`statusWarning`), `storageTrash` (`statusError`).
- Typography: `Inter` UI + `JetBrains Mono` with `fontFeatureSettings = "tnum"` for EXIF, filenames, upload progress, battery/temp telemetry, and MB/GB counters.

### 1.3 Preferences (`SettingsDataStore`)
- Backed by Jetpack Preferences DataStore (`camflow_settings`).
- Stores `AppSettings`: `themeMode`, `uploadMode` (`AUTO_SOOC`, `AUTO_PRESET`, `MANUAL_QUICK_EDIT`), `resizeProfile` (`ORIGINAL`, `FAST_2048`, `WEB_1200`), `displayMode` (`LOCAL_WEBSOCKET`, `HDMI_PRESENTATION`), watermark config (`enabled`, `logoPath`, `position`, `opacity`), `activePresetId`, `activeEventId`, `offlineTetherMode`, `autoCleanKeepLastN` (default `50`), `displayPort` (default `8080`).

### 1.4 4-State Cache/Trash & Select-by-Date State Machine (`EventStorageManager`)
```text
LOCAL_FULL ──(Pin)──────────────────> KEPT_PINNED  (immune to bulk delete / auto-clean)
LOCAL_FULL ──(moveToTrashSafe)──────> LOCAL_TRASH  (sets trashedAtMillis; skips locked/active/pinned)
LOCAL_TRASH ─(restoreFromTrash)─────> LOCAL_FULL   (clears trashedAtMillis)
LOCAL_TRASH ─(purge 24h / emptyNow)─> THUMB_ONLY   (if UPLOADED: delete full JPG, keep thumbPath & driveFileUrl)
                                    └> [REMOVED]   (if !UPLOADED: delete full + thumb + DB row)
LOCAL_FULL ──(cleanUploaded keep N)─> THUMB_ONLY   (if UPLOADED & unlocked & older than newest N)
```
- **Select-by-Date (`selectDeletableByDate`):** Returns only `localState == LOCAL_FULL` AND `uploadStatus !in {PENDING, UPLOADING, FAILED}` in unlocked events.
- **24h Trash Auto-Purge (`purgeTrashOlderThan24h`):** Cutoff = `nowMillis - 86_400_000L`. Never touches Google Drive.
- **Safe Vacuum (`resetAndVacuumDb`):** Refuses with `Result.failure(IllegalStateException)` if `activeUploadingCount > 0` OR Room reports `UPLOADING > 0`; otherwise runs `clearAllTables()` + `VACUUM`.

## Task 2: USB-C OTG PTP Engine & Fast Export Pipeline

### 2.1 USB Mode Preflight & Vendor Quirk Registry (`core/hardware`)
- `UsbDeviceMonitor` tracks `CameraConnectionState` (`Disconnected`, `WrongUsbMode`, `PermissionRequired`, `Connected`) via `StateFlow` and `ContextCompat.registerReceiver(..., RECEIVER_NOT_EXPORTED)` for attach/detach/explicit-package USB permission intents.
- Pure-JVM `UsbDeviceMonitor.assessInterfaceClasses` classifies USB class `6` (`PTP_READY`) vs class `8` (`MASS_STORAGE_DETECTED`) vs `UNSUPPORTED`.
- `CameraVendorProfile` isolates Sony (`0x054C`), Canon (`0x04A9`), Nikon (`0x04B0`), Fujifilm (`0x04CB`), and `GENERIC` `objectAddedDelayMs` + PC Remote hints outside the PTP loop (Playbook C).

### 2.2 PTP Packet Flow & JPG-Only Gate (`PtpPacketCodec`, `PtpFormatFilter`, `UsbPtpEngine`)
```text
Interrupt IN (ObjectAdded 0x4002) -> decodeObjectAddedHandle
  -> Bulk OUT/IN (GetObjectInfo 0x1008) -> decodeObjectInfo (UTF-16LE filename @ payload+52)
  -> PtpFormatFilter.isSupportedJpg (reject .ARW/.CR2/.CR3/.NEF/.NRW/.RAF/.DNG/.ORF/.RW2/.SRW/.PEF/.MP4/.MOV/.AVI/.HIF/.HEIF)
     ├─[REJECT] -> return null (0 GetObject calls; USB bus stays clear)
     └─[ACCEPT] -> Bulk OUT/IN (GetObject 0x1009, multi-packet length header)
                   -> atomic *.tmp -> renameTo (originalsDir on ioDispatcher)
                   -> ExifDateExtractor -> optional thumbnail -> emit CapturedPhotoEvent
```
- `PtpTransport` decouples USB bulk I/O (`UsbBulkPtpTransport`) from `UsbPtpEngine` for pure-JVM burst testing.
- `ExifDateExtractor.parseExifDateToKey` converts EXIF `DateTimeOriginal` (`YYYY:MM:DD HH:MM:SS`) to `YYYY-MM-DD`; falls back to `Instant.ofEpochMilli(fallbackEpochMillis).atZone(zoneId).toLocalDate()` on null/blank/invalid values. `ExtractedExif.toJson()` uses pure-JVM RFC 8259 escaping.

### 2.3 Non-Destructive Export, Watermark & Offline QR (`core/imaging`)
- `ImageMath.computeTargetDimensions` scales longest edge without ever upscaling (`FAST_2048`: `2048px Q85`, `WEB_1200`: `1200px Q80`, `ORIGINAL`: `Q95`). `computeWatermarkRect` places watermark within image bounds + margin for all 5 `WatermarkPosition` values.
- `WatermarkRenderer.applyWatermark` copies source into a fresh `ARGB_8888` mutable `Bitmap` (original file & bitmap untouched).
- `FastExportPipeline.exportForUpload` runs on `ioDispatcher`: downsampled EXIF-oriented decode -> `optionalTransform` hook (Task 5 Quick Edit `.xmp`/`.cube`/Crop) -> resize -> optional watermark -> atomic `*.tmp` rename -> streaming MD5 hex -> explicit `Bitmap.recycle()` in `finally`. `generateThumbnail` creates fast ~40 KB thumbs (`360px Q75`).
- `QrGenerator` (`encodeMatrix` pure-JVM + `generateBitmap` Android) uses ZXing `QRCodeWriter` (`ErrorCorrectionLevel.M`, `MARGIN = 2`) with locked `#FFFFFF` background and `#09090B` foreground.

## Task 3: Google Drive OAuth & 3-Slot FIFO Resumable Upload

### 3.1 Auth & Drive REST v3 (`DriveJsonCodec`, `DriveAuthManager`, `DriveApiClient`)
- `DriveJsonCodec`: pure-JVM RFC 8259 JSON encoder + string-aware tokenizer (zero `org.json` dependency).
- `DriveAuthManager` (`DriveTokenProvider`): AndroidX Credential Manager (`GetCredentialRequest` / `GetCustomCredentialOption`) scoped to `https://www.googleapis.com/auth/drive.file`, `applicationContext`-only (zero Activity leaks), `Mutex`-serialized `refreshAccessToken()`, `StateFlow<DriveAuthState>` (`SignedOut`, `SignedIn`, `OfflineMode`).
- `DriveApiClient.createPublicEventFolder`: `POST /drive/v3/files?fields=id,webViewLink` (`application/vnd.google-apps.folder`) + **1×** `POST /drive/v3/files/{id}/permissions` (`{"role":"reader","type":"anyone"}`). Typed `DriveApiException` hierarchy (`Unauthorized`, `QuotaExceeded`, `RateLimited(retryAfterSeconds?)`, `TransientHttpError`, `PermanentHttpError`).

### 3.2 Chunked Resumable Upload (`ResumableUploader`)
- Default chunk `2 MiB` (`DEFAULT_CHUNK_BYTES`), min/step `256 KiB` (`MIN_CHUNK_BYTES`), streamed via `RandomAccessFile` (`FileSliceRequestBody`, zero full-file RAM buffering).
- Protocol: `POST /upload/drive/v3/files?uploadType=resumable&fields=id,webViewLink,md5Checksum` -> save `Location` -> `PUT Content-Range: bytes start-end/total` (`308` persists confirmed `Range` offset after every chunk; `200`/`201` verifies case-insensitive `md5Checksum` vs local `md5Hex`, throwing `Md5MismatchException` on mismatch).
- Resume on existing `uploadSessionUri`: `PUT Content-Range: bytes */total` (`Content-Length: 0`) -> `308` resumes from `Range` end + 1, `200`/`201` completes immediately, `404`/`410` initiates fresh session from byte 0. Zero `/permissions` calls per photo.

### 3.3 3-Slot FIFO Pool, ConnectedDevice FGS & WorkManager Fallback
```text
PENDING (createdAtMillis ASC)
  ──[Semaphore(3) + atomic PhotoDao.markUploading]──> UPLOADING
      ├─[200/201 + MD5 OK]──> UPLOADED (clear sessionUri, invoke onPhotoUploaded for Task 4)
      ├─[401]───────────────> 1× silent refreshAccessToken() -> retry OR pause(AuthExpired) + FAILED (0 retry burn)
      ├─[403 QuotaExceeded]─> pause(DriveQuotaFull, autoCleanupSuppressed=true) + FAILED (0 retry burn)
      ├─[MD5 mismatch]──────> FAILED (clear sessionUri/offset=0) + release slot + backoff + WorkManager
      └─[IO / 429 / 5xx]────> FAILED (keep sessionUri+offset) + IMMEDIATE slot release
                               └─> async backoff outside semaphore (5s -> 15s -> 30s) + RetryUploadWorker
```
- `TetherForegroundService`: declared `android:foregroundServiceType="connectedDevice"` (NEVER `dataSync`), started via `ServiceCompat.startForeground(..., FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)`, channel `"camflow_tether_channel"`, live text `"FrameRelay Tether · X uploading · Y pending"`. On USB unplug, stops foreground and enqueues `RetryUploadWorker` if pending/failed/uploading > 0.
- `RetryUploadWorker` (`CoroutineWorker`): unique work `"camflow_retry_uploads"`, `ExistingWorkPolicy.KEEP`, `NetworkType.CONNECTED`, recovers stuck `UPLOADING` rows, requeues `FAILED`, drains pool.

## Task 4: External Display Engine (WebSocket + HDMI)

### 4.1 Reactive State & Sync Policy (`DisplayModels`, `DisplayStateBroadcaster`)
- Single source of truth `StateFlow<DisplayFrameState>` observed by both `LocalDisplayServer` (WebSocket) and `HdmiPresentationManager` (HDMI).
- `DisplaySyncMode`: `AUTO_ALL` (mapped from `UploadMode.AUTO_SOOC` / `AUTO_PRESET`), `STARRED_ONLY`, `MANUAL_ONLY` (mapped from `UploadMode.MANUAL_QUICK_EDIT`).
  - `AUTO_ALL`: `onPhotoCaptured` immediately pushes local preview (`qrStatus = GENERATING`), then `onPhotoUploaded` updates in-place to `qrStatus = READY` without bumping `photoVersion` (prevents re-downloading full JPG over hotspot).
  - `STARRED_ONLY`: auto-pushes only when `photo.isStarred == true` or explicit `pushPhotoToDisplay()`.
  - `MANUAL_ONLY`: never auto-pushes on capture; updates only on explicit `pushPhotoToDisplay()` / `onPhotoApprovedForUpload()`.
  - **Offline Tether Mode (`offlineTetherMode = true`):** Immediately sets `showQrPanel = false`, `qrStatus = HIDDEN_OFFLINE` while photo remains visible full-width.
  - Trashing (`LOCAL_TRASH`) or rejecting (`REJECTED`) the currently displayed photo clears display back to `IDLE`.

### 4.2 Ktor Embedded WebSocket Server & Offline Viewer (`LocalDisplayServer`, `DisplayJsonCodec`, `ExternalDisplayHtml`)
- Ktor `3.0.1` `CIO` server (`http://<device-ip>:8080`, supports `port = 0` in tests via `resolvedConnectors()`), exposing `StateFlow<DisplayServerState>` (`isRunning`, `hostAddress`, `port`, `url`, `connectedClients`, `lastError`).
- Routes:
  - `GET /`: Offline 16:9 HTML5/JS pro-camera viewer (`#18181B`/`#0F172A` 65% photo stage + `#FFFFFF`/`#09090B` 35% QR panel, `.is-offline` collapse to 100% photo, `JetBrains Mono` `tabular-nums` filename/EXIF bar, zero external CDNs, `RECONNECT_DELAY_MS = 3000` with timer & stale-socket guards).
  - `GET /health` & `GET /api/state`: Server health + current `DisplayFrameState` JSON.
  - `GET /api/photo/{id}`: Disk streaming via `call.respondFile` (zero SQLite BLOBs) with canonical-path confinement to `allowedRoots` (`filesDir`, `cacheDir` -> `403` on escape), `404` on `LOCAL_TRASH`/`REJECTED`, and `localFullPath` -> `thumbPath` fallback.
  - `GET /api/qr/{id}`: Pure-JVM ZXing SVG QR (`#FFFFFF` bg / `#09090B` fg, `shape-rendering="crispEdges"`) served only when online + `UPLOADED` + non-blank `driveFileUrl` (`404` otherwise).
  - `WS /ws`: Per-client child coroutine collecting `broadcaster.state` (guarantees initial snapshot + monotonic updates with zero cross-client head-of-line blocking).
- `DisplayJsonCodec`: Pure-JVM RFC 8259 JSON encoder with `StrictJsonObjectValidator` (prevents malformed `exifJson` from breaking WebSocket frames).

### 4.3 Wired HDMI Backup (`HdmiPresentationManager`)
- Uses `DisplayManager` (`DISPLAY_CATEGORY_PRESENTATION`) + `WeakReference<Activity>` (`attachActivity`/`detachActivity`) so `CamFlowHdmiPresentation` holds a valid Activity window token without leaking Activities.
- Main-thread-serialized lifecycle (`runOnMainThread`), `collectLatest` frame updates, IO-dispatched bounded `BitmapFactory` decode with `ExifInterface` orientation rotation/flip, `#FFFFFF` QR via `QrGenerator.generateBitmap`, and bitmap recycling + scope cancellation in `onStop()`.

## Task 5: Quick Edit Engine Terisolasi & FrameRelay Branding

### 5.1 Official Branding (`FrameRelay`)
- Updated user-facing strings to **FrameRelay**: `strings.xml` (`app_name`), `ExternalDisplayHtml.kt` (`FrameRelay External Display`, `FRAMERELAY LIVE`, `FRAMERELAY`), and `TetherForegroundService.kt` (`FrameRelay USB Tether`, `FrameRelay Tether · ...`).
- Internal identifiers (`namespace`, `applicationId`, `com.camflow.*`, `camflow.db`, `camflow_tether_channel`) intentionally preserved to prevent mid-sprint import churn or Room migration risk.

### 5.2 Non-Destructive Recipe & Parsers (`core/edit`)
- **Zero Room Schema Change:** Persists recipes into existing `PhotoItemEntity.editRecipeJson` via targeted atomic `PhotoDao.updateEditRecipe` / `updateEditRecipeBatch` (500-ID SQLite bind chunking) and stores imported `.xmp` / `.cube` presets in existing `PresetEntity` (`PresetDao`).
- `EditRecipeModels` + pure-JVM `EditRecipeCodec`: `CropAspectRatio` (`ORIGINAL`, `4:5`, `9:16`, `1:1`, `16:9`), `NormalizedCropRect` (`0f..1f`), `XmpToneParams` (10 Lightroom/ACR Basic Panel parameters), `EditRecipe` (`isIdentity`, `normalized()`), RFC 8259 JSON encode/decode with strict 4-hex `\uXXXX` validation.
- `XmpBasicParser`: XXE-safe XML parser matching Camera Raw namespace (`CAMERA_RAW_NS_URI` / `crs:` prefix) on direct `<rdf:RDF>` child `<rdf:Description>` elements only (ignores `exif:*` collisions and nested Lightroom 7.3+ `<crs:Look>` blocks). Supports attribute + child-element syntax, Kelvin (`5500K` neutral) & `IncrementalTemperature`/`IncrementalTint`, and enforces `MAX_XMP_FILE_BYTES`.
- `CubeLutParser` + `CubeLutEvaluator`: Streaming `BufferedReader` parser for `17³` / `33³` / `65³` `.cube` 3D LUTs (handles `TITLE`, `DOMAIN_MIN`/`DOMAIN_MAX`, inline `#` comments, rejects `LUT_1D_SIZE`/truncated/extra/non-numeric rows) + deterministic CPU R-fastest trilinear sampler & 6-stage pro-camera tone math matching GLSL shader 1:1.

### 5.3 GPU 3D LUT Renderer, Isolated Export Pipeline & Anti-OOM
- `GpuLutRenderer`: Offscreen `EGL14` Pbuffer + `GLES30` `GL_TEXTURE_3D` (`GL_RGB8`, `GL_UNPACK_ALIGNMENT = 1`, `GL_LINEAR` half-texel inset) + `#version 300 es` shader combining XMP tone + 3D LUT blend (`0f..1f`). Tracks `displayInitialized` & `madeCurrent` for safe `EGL_DEFAULT_DISPLAY` refcount teardown; falls back automatically to 64-row strip `SoftwareQuickEditRenderer` when EGL/GLES30 is unavailable or image exceeds GPU texture limits.
- `EditPresetManager`: Atomic `*.tmp` preset copy into `filesDir/presets`, DB-first `deletePreset` with canonical-path guard, `cacheEpoch`-versioned `Mutex`-guarded 4-entry LRU LUT cache, Copy/Paste/Reset Edit.
- `QuickEditProcessor` + `FastExportPipeline`:
  - Render order: `Source JPG (Read-Only)` -> `EXIF Orientation` -> `Crop/Ratio` -> `XMP Tone + 3D LUT` (on isolated `Dispatchers.Default.limitedParallelism(2)`) -> `Resize (2048px Q85)` -> `Watermark (Task 2)` -> `Atomic Output`.
  - Anti-OOM for 33–45MP originals: `CropAndRatioEngine.computeSafeDecodeTargetEdge` computes safe pre-crop `inSampleSize` target (capped at `4096px`) before allocating `Bitmap`.
  - Zero-overhead passthrough when `recipe == null || recipe.isIdentity` (including deleted `lutPresetId` with neutral tone & no crop).

## Task 6: UI Core — Navigation Shell, Login (#1), Dashboard (#2) & Settings (#5)

### 6.1 App Shell, Telemetry & Reusable Pro-Camera Components (`MainActivity`, `ui/navigation`, `ui/components`)
- `MainActivity`: Single-activity `ComponentActivity` registered for `MAIN`/`LAUNCHER` + `ACTION_USB_DEVICE_ATTACHED` (`singleTop` + `onNewIntent`), managing `UsbDeviceMonitor`, `DeviceTelemetryMonitor`, and `HdmiPresentationManager.attachActivity`/`detachActivity`.
- `DeviceTelemetryMonitor`: `ACTION_BATTERY_CHANGED` sticky broadcast (`%`, `°C`, charging) + IO-dispatched `StatFs` internal storage telemetry + pure-JVM `formatBytesCompact` / `formatSpeedMbps`.
- `FrameRelayAppRoot`: Live 3-theme `CamFlowTheme`, direct `settingsFlow.collect` (avoids synthetic default flash), `WindowInsetsControllerCompat` light/dark system-bar sync, startup `autoPurgeTrash24h` purge, `displayAutoStart` server trigger on entering non-Login routes, flat 4-tab `BottomNav` (`48dp+` targets, hidden on `#1 Login`), and honest Task 7 stubs for `#3 Preview` and `#4 Gallery`.
- Reusable components: `FrameRelayStatusBar`, `StatusBadge` (`UPLOADED`/`UPLOADING`/`PENDING`/`FAILED`/`OFFLINE`/`USB_OK`/`USB_ERROR`), `QueueRow`, `QrCodeSurface` (off-Main-Thread `ImageBitmap` on immutable `#FFFFFF` / `#09090B` quiet-zone across all 3 themes, no unsafe `.recycle()`), `RecoveryBanner`, and 4-segment `StorageBreakdownBar`.

### 6.2 Screen #1 Login & Preflight (`feature/login`)
- `LoginViewModel` + `LoginScreen`: Credential Manager Google Sign-In (`drive.file`), mandatory secondary CTA `Start Offline Tether Mode (Local Only)` (persists `offlineTetherMode`, switches `DriveAuthManager` to `OfflineMode`, hides Display QR via `DisplayStateBroadcaster`), and live `UsbDeviceMonitor` Hardware Preflight checklist card with MSC -> MTP / PC Remote vendor hints and USB permission request.

### 6.3 Screen #2 Dashboard Command Center (`feature/dashboard`)
- `DashboardViewModel` + `DashboardScreen`:
  - **Failure & Recovery Banners:** Reactive banners for `OFFLINE_SIGNAL` (resumes & retries failed uploads), `USB_WRONG_MODE`/`USB_DISCONNECTED` (MSC->MTP hint + Rescan/Permission), `AUTH_EXPIRED` (Re-Auth), and `DRIVE_QUOTA_FULL`.
  - **Camera USB Status Card:** Live connection status + `JPG-Only (RAW Skipped)` indicator.
  - **Active Event Session Card:** Active Drive folder info, scrollable `EventFolderModal` (select existing or create folder with 1× `DriveApiClient.createPublicEventFolder` permission toggle), and `Session QR` modal (`#FFFFFF` `QrCodeSurface`).
  - **3-Way Upload Mode Switch:** `Auto All` | `★ Starred Only` | `⏸ Paused / Manual` atomically syncing `SettingsDataStore` (preserving `AUTO_PRESET`), `FifoUploadCoordinator` (`pause()`/`resume()`), and `DisplayStateBroadcaster`.
  - **Internal Storage Summary Widget:** 4-segment `StorageBreakdownBar` (`Uploaded`, `Kept`, `Pending`, `Trash`) + `StatFs` `GB / Total GB` + shortcut to Gallery tab.
  - **External Display Control Card:** WebSocket ON/OFF switch, `http://<ip>:8080` mono URL + clipboard copy, connected client count, and HDMI Presentation indicator (unconditionally stops HDMI on toggle OFF).
  - **FIFO Upload Queue:** Strictly capped 3 active `UPLOADING` slots with live `UploadChunkProgress` + ordered `PENDING`/`FAILED` rows.

### 6.4 Screen #5 Settings & Field Setup (`feature/settings`)
- `SettingsViewModel` + `SettingsScreen`:
  - Live 3-Theme Switcher (`Indoor Studio`, `Outdoor Daylight`, `Night OLED`).
  - Export Profile (`2048px Fast Q85`, `1200px Web Q80`, `Original Q95`) & Non-Destructive Watermark config (position, smooth local-state opacity slider committing on `onValueChangeFinished`, PNG logo SAF picker, and wired `WatermarkRenderer.applyTextWatermark` text fallback).
  - `.xmp` & `.cube` Preset Manager via SAF `OpenDocument` (copied to temp on `Dispatchers.IO`, cleaned up in `NonCancellable + ioDispatcher`, delegated to `EditPresetManager`).
  - External Display Port (`1024..65535`), Auto-Start toggle, and WebSocket vs HDMI mode.
  - Storage & DB Maintenance: `Auto-Purge Trash 24 Jam` toggle, safe `Bersihkan Cache Uploaded` (`EventStorageManager.cleanUploadedToThumbOnly` + StatFs refresh), and `Reset & Vacuum DB` (confirmation dialog + automatic block when `countLockedEvents() > 0` or `countActiveQueuePhotos() > 0`).

## Task 7: UI Media — Live Preview & Quick Editor (#3) + Gallery, Cache Manager & Trash (#4)

### 7.1 Shared Edit Clipboard & Storage/DAO Additions (Zero Room Schema Change)
- `EditRecipeClipboard` (`core/edit/`): Thread-safe `StateFlow<EditRecipe?>` shared across Screen #3 (`Copy Edit` / `Paste Edit`) and Screen #4 (batch `Paste Edit`).
- `PhotoDao`: Added targeted atomic queries `updateStarred`, `enqueueForUpload`, `enqueueBatchForUpload`, `rejectAndMoveToTrash` (`WHERE localState = 'LOCAL_FULL' AND uploadStatus != 'UPLOADING'`, preserving `UPLOADED` via SQL `CASE`), and `updatePinnedStateBatch`.
- `EventStorageManager`: Added `deleteLocalKeepThumbSafe(photoIds)` (converts only unlocked `LOCAL_FULL` + `UPLOADED` photos to `THUMB_ONLY`, preserving `thumbPath` & `driveFileUrl`, returning exact skipped protected IDs & freed bytes; never calls Drive delete) and `setPinnedSafe(photoIds, pinned)` (500-ID chunking).

### 7.2 Screen #3 Live Preview, Unreviewed Filmstrip & Quick Editor (`feature/preview`)
- `LivePreviewViewModel` + `LivePreviewScreen`:
  - **Non-Blocking Filmstrip + `Auto-Advance`:** Shared `shareIn` + `flatMapLatest` event/photo snapshot eliminates event-switch tear frames. With `Auto-Advance` OFF, incoming USB burst shots prepend to the horizontal `LazyRow(key, contentType)` filmstrip (`180x180` Coil 3) and increment `unreviewedCount` without hijacking the active photo.
  - **Viewfinder Canvas & EXIF Strip:** `awaitEachGesture` consumes pointer events only on multi-touch pinch or zoomed pan (`scale > 1.01f`) so single-finger vertical scroll passes through at `1x`, with deferred draw-phase `Modifier.graphicsLayer { ... }` and double-tap `1x <-> 2.5x`. Non-destructive edited preview renders off-Main-Thread (`1080px` max edge, zero `.recycle()` on `ImageBitmap`).
  - **Quick Culling & Display Actions (`≥48dp`):** `Star` (updates Room + notifies `DisplayStateBroadcaster`), `Reject & Cancel Queue` (refuses `UPLOADING`/`KEPT_PINNED`/`THUMB_ONLY`/locked events; clears TV display), `Push TV`, and `Upload Now` (resumes paused Manual/Offline pools while blocking `AuthExpired`/`DriveQuotaFull`).
  - **Quick Editor `ModalBottomSheet`:** `.xmp` & `.cube` presets, LUT intensity slider, all 10 `XmpToneParams` sliders (Exposure, Contrast, Highlights, Shadows, Whites, Blacks, Temp, Tint, Vibrance, Saturation) with local drag state, 5 Crop ratios (`Original`, `4:5`, `9:16`, `1:1`, `16:9`), `Copy Edit`, `Paste Edit`, `Reset Edit`, `Simpan Edit`.
  - **QR Code Card:** `HiddenOffline` in Offline Tether Mode, `Preparing` while `PENDING`/`UPLOADING`, and `#FFFFFF`/`#09090B` `QrCodeSurface` + Copy/Open Drive when `UPLOADED`.

### 7.3 Screen #4 Gallery, Select-by-Date, Safety Lock & Trash Drawer (`feature/gallery`)
- `GalleryViewModel` + `GalleryScreen`:
  - **Event Switcher & `Lock Event`:** Switches active `EventFolderEntity` and toggles `isLocked` (blocks bulk delete/clean).
  - **4-Segment Storage Card + Search/5 Filters/5 Sorts + `Retry All Failed (N)`:** `StorageBreakdownBar` + `Sampah (X MB)` pill; filters (`ALL`/`UPLOADED`/`PENDING`/`FAILED`/`KEPT`), search, 5 sorts (`NEWEST`/`OLDEST`/`LARGEST`/`SMALLEST`/`UPLOAD_STATUS`), and Offline/Auth/Quota-safe retry.
  - **Date-Grouped 3-Col Grid (`captureDateKey`):** `LazyVerticalGrid` with stable keys (`hdr_*`, `photo_*`), explicit `contentType`, and remembered Coil 3 `LocalPlatformContext` `360x360` `ImageRequest`s. Each date header shows Indonesian date + count + MB + 1-tap `Pilih Tanggal`.
  - **Smart Selection Pills & Multi-Select Bar:** `+ Semua di [Tanggal]`, `+ Hanya yang Sudah Upload`, `+ Belum di-Keep`; real-time selected MB readout; `Keep/Pin`, `Paste Edit`, `Hapus Lokal (Bebaskan X MB)` (`THUMB_ONLY` + `DisplayStateBroadcaster` sync), `Ke Sampah`, and `Retry`. Explicit snackbar reports skipped protected items (`PENDING`/`UPLOADING`/`KEPT_PINNED`/locked) and Drive safety.
  - **Trash Drawer (`ModalBottomSheet`):** Displays `LOCAL_TRASH` items with 24h auto-purge countdown (`remember(isTrashSheetOpen)`), per-item/all `Pulihkan`, and Drive-safe `Kosongkan Sampah (Bebaskan X MB)` confirmation dialog.

## Task 8: E2E Integration Suite, Whole-Branch Audit & `v1.0.0-mvp` Verification

### 8.1 Full-Pipeline E2E Suite (`app/src/test/java/com/camflow/e2e/`)
- `InMemoryFrameRelayDb`: Pure-JVM SQL-faithful implementation of `EventDao` (10), `PhotoDao` (45), `PresetDao` (5), `CASCADE` delete, `StorageBreakdown` math, `captureDateKey` queries, and `VACUUM` counter.
- `FrameRelayEndToEndIntegrationTest` (9 deterministic JUnit 5 tests, zero `Thread.sleep`, zero Robolectric):
  - Wires `UsbPtpEngine` + binary `PtpPacketCodec` + `MockPtpTransport` -> `InMemoryFrameRelayDb` -> `FifoUploadCoordinator` + `ResumableUploader` + `DriveApiClient` (`MockWebServer`) -> `DisplayStateBroadcaster` + live Ktor CIO `LocalDisplayServer` (`127.0.0.1:0`) -> `EventStorageManager` -> `EditPresetManager` + `QuickEditProcessor` -> `LivePreviewViewModel` & `GalleryViewModel`.
  - Covers Happy Path (`Auto All`, RAW `.ARW` skip, 1× folder permission), all 3 Upload Modes (`AUTO_ALL`, `STARRED_ONLY`, `MANUAL_ONLY`), Offline Tether Mode (zero internet, QR hidden on phone & WebSocket), and F1–F6 failure/recovery scenarios.

### 8.2 Whole-Branch Lint, ProGuard & CI Verification Gate
- `.github/workflows/android-ci.yml`: Runs `testDebugUnitTest --stacktrace`, `assembleDebug --stacktrace`, and `lintDebug --stacktrace` (132 `@Test` methods across 18 test suites).
- `app/build.gradle.kts` (`lint { warning += "InvalidPackage" }`) & `app/proguard-rules.pro` (`-dontwarn org.slf4j.**`, `-dontwarn java.lang.management.**`) keep Ktor CIO clean under Android Lint and R8.
- `FrameRelayAppRoot.kt` (`collectAsStateWithLifecycle` for lint-safe `startDestination`), `TetherForegroundService.kt` (API 33+ `POST_NOTIFICATIONS` permission check before `manager.notify`), and `docs/HARDWARE_SMOKE_TEST.md` (physical Sony/Canon/Nikon/Fuji + HDMI + 2m darkroom QR smoke checklist).
