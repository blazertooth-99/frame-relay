# Changelog

All notable changes to FrameRelay (`frame-relay`) follow [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### Task 5 — Isolated Non-Destructive Quick Edit Engine & FrameRelay Branding (`8389ea1`)
- Updated official user-facing brand to **FrameRelay** across `strings.xml`, `ExternalDisplayHtml.kt`, `TetherForegroundService.kt`, and project docs while preserving internal `com.camflow` package/`camflow.db` contracts.
- Added targeted atomic `PhotoDao.updateEditRecipe` and `updateEditRecipeBatch` queries (zero Room schema migration needed; uses existing `PhotoItemEntity.editRecipeJson` and `PresetEntity`).
- Added `core/edit/` non-destructive Quick Edit engine (`EditRecipeModels.kt`, pure-JVM `EditRecipeCodec.kt`, XXE-safe `XmpBasicParser.kt`, streaming `CubeLutParser.kt` + deterministic `CubeLutEvaluator`, `CropAndRatioEngine.kt` with 5 ratios & anti-OOM `computeSafeDecodeTargetEdge`, OpenGL ES 3.0 `GpuLutRenderer.kt` + 64-row strip `SoftwareQuickEditRenderer`, Room-backed `EditPresetManager.kt` with LRU LUT cache & Copy/Paste/Reset, and isolated `QuickEditProcessor.kt` on `Dispatchers.Default.limitedParallelism(2)`).
- Extended `FastExportPipeline.exportForUpload` with backward-compatible `decodeMaxEdgePx` + `suspendTransform` hooks and wired `editPresetManager` + `quickEditProcessor` into `CamFlowApp.kt` (zero-overhead passthrough for unedited photos).
- Added pure-JVM JUnit 5 + MockK test suites (`XmpBasicParserTest.kt`: 6 tests, `CubeLutParserTest.kt`: 5 tests, `CropAndRatioEngineTest.kt`: 4 tests, `EditPresetManagerAndPipelineTest.kt`: 4 tests; 19 tests total).

### Code Review Notes (Task 5)
- **IMPORTANT (`XmpBasicParser.kt`):** Enforced `if (!isCameraRawNs) return` before attribute matching so non-`crs` attributes (`exif:Saturation="Normal"`, `exifEX:Temperature="25.0"`) never collide/fail, and restricted `<rdf:Description>` scanning to direct children of `<rdf:RDF>` so nested Lightroom 7.3+ `<crs:Look>` blocks cannot overwrite Basic Panel tone.
- **IMPORTANT (`EditPresetManager.kt`):** Rethrew `CancellationException` explicitly with `inserted` rollback guard (preventing post-commit preset file deletion), moved `lutCache` write strictly after `presetDao.insert`, and added `cacheEpoch` + DB-first `deletePreset` eviction to eliminate `loadCubeLut`/`deletePreset` stale-cache resurrection races.
- **IMPORTANT (`GpuLutRenderer.kt`):** Added `displayInitialized` & `madeCurrent` flags gating `glDelete*`, `eglMakeCurrent(NO_SURFACE)`, and `eglTerminate(EGL_DEFAULT_DISPLAY)` to prevent Android shared-EGL refcount underflow; added `if (program == 0) return null` guard.
- **MINOR (`QuickEditProcessor.kt`, `CubeLutParser.kt`, `EditPresetManager.kt`, `EditRecipeCodec.kt`, `XmpBasicParser.kt`):** Enabled zero-overhead passthrough when a deleted `lutPresetId` resolves to `null` with neutral tone/no crop; removed redundant `@OptIn(ExperimentalCoroutinesApi::class)`; handled inline `#` comments in `.cube` size/RGB rows; fixed concurrent `presetsDir.mkdirs()` TOCTOU; enforced strict 4-hex `\uXXXX` validation and `MAX_XMP_FILE_BYTES` on `parse(String)`.
- **MINOR (`TetherForegroundService.kt`, `FifoUploadCoordinatorTest.kt`):** Aligned foreground notification user-facing text to `FrameRelay USB Tether` / `FrameRelay Tether` (internal channel/action IDs unchanged) and updated unit test assertion.
- **Tests (`com.camflow.core.edit`):** Added regression tests for `exif:*` namespace collision, nested `<crs:Look>`, inline `.cube` `#` comments, `"\u+041"` malformed escape, DB-insert orphan file cleanup, missing `sourcePhotoId` copy-paste failure, `loadCubeLut` null after delete, and deleted-LUT zero-overhead passthrough.

### Task 4 — External Display Engine (WebSocket + HDMI) (`c555d86`)
- Added `core/display/` models & reactive broadcaster (`DisplayModels.kt`, `DisplayStateBroadcaster.kt`, `LocalNetworkAddressResolver.kt`) enforcing Offline Tether QR hiding, `AUTO_ALL` / `STARRED_ONLY` / `MANUAL_ONLY` sync rules, `LOCAL_TRASH`/`REJECTED` display clearing, and `photoVersion` cache-busting.
- Added pure-JVM `DisplayJsonCodec.kt` (RFC 8259 JSON encoder + `StrictJsonObjectValidator` + ZXing `#FFFFFF`/`#09090B` SVG QR) and offline pro-camera 16:9 `ExternalDisplayHtml.kt` (65% dark stage / 35% `#FFFFFF` QR panel, `.is-offline` 100% photo collapse, 3s auto-reconnect, zero external CDNs).
- Added Ktor CIO `LocalDisplayServer.kt` (`GET /`, `/health`, `/api/state`, `/api/photo/{id}` with canonical `allowedRoots` confinement + `thumbPath` fallback, `/api/qr/{id}` SVG, `WS /ws` per-client `StateFlow` streaming) and `HdmiPresentationManager.kt` (`DisplayManager` + `WeakReference<Activity>` `Presentation` backup with EXIF orientation & safe bitmap lifecycle).
- Wired `displayBroadcaster`, `localDisplayServer`, `hdmiPresentationManager`, and `FifoUploadCoordinator.onPhotoUploaded` hook in `CamFlowApp.kt`.
- Added pure-JVM JUnit 5 + Ktor CIO + OkHttp suites (`DisplayStateBroadcasterTest.kt`: 10 tests, `LocalDisplayServerTest.kt`: 4 tests).

### Code Review Notes (Task 4)
- **CRITICAL (`HdmiPresentationManager.kt`, `DisplayModels.kt`):** Added `attachActivity()`/`detachActivity()` (`WeakReference<Activity>`) and passed live `Activity` as `Presentation` `outerContext` to prevent `WindowManager.BadTokenException` (was using `applicationContext.createDisplayContext()`), and surfaced errors via `HdmiDisplayState.lastError`.
- **IMPORTANT (`DisplayJsonCodec.kt`):** Replaced brace-counting `isValidJsonObject` with recursive-descent `StrictJsonObjectValidator` (RFC 8259 keys/escapes/depth cap 64) so malformed `exifJson` falls back to `null` instead of corrupting WS JSON frames.
- **IMPORTANT (`LocalDisplayServer.kt`):** Replaced shared `broadcastJob` with per-session `broadcaster.state.collect` child coroutines inside `webSocket("/ws")` to eliminate initial-snapshot out-of-order races and cross-client head-of-line blocking.
- **IMPORTANT (`HdmiPresentationManager.kt`):** Serialized `start()`, `stop()`, `attachActivity()`, and `detachActivity()` onto `mainHandler`, added `ExifInterface` orientation rotation/flip in `CamFlowHdmiPresentation`, and switched to `collectLatest` to cancel superseded burst decodes.
- **IMPORTANT (`DisplayStateBroadcaster.kt`, `DisplayModels.kt`, `DisplayJsonCodec.kt`):** Guarded `setOfflineMode()`/`applySettings()` against no-op `updatedAtMillis` bumps and versioned `imageUrl` with `photoVersion` so QR completion (`GENERATING` -> `READY`) never triggers full-JPG re-downloads.
- **IMPORTANT (`LocalDisplayServer.kt`):** Rejected `UploadStatus.REJECTED` with `404` on `/api/photo/{id}`, added `localFullPath` -> `thumbPath` missing-file fallback, and unified path validation into `AuthorizedFileResult` with root-separator guard.
- **MINOR (`ExternalDisplayHtml.kt`):** Added `if (ws !== socket) return;` guards on all 4 WebSocket handlers so stale sockets cannot race newer connections.
- **Tests (`DisplayStateBroadcasterTest.kt`, `LocalDisplayServerTest.kt`):** Added regression tests for malformed `exifJson`, stable `photoVersion` on upload completion, no-op settings/offline idempotency, `FAILED -> ERROR`, multi-client WS isolation, `start()`/`stop()` restart idempotency, `REJECTED` 404, and `thumbPath` disk fallback.

### Task 3 — Google Drive OAuth & 3-Slot FIFO Resumable Upload (`82f010e`)
- Added `okhttp-mockwebserver` test dependency (`gradle/libs.versions.toml`, `app/build.gradle.kts`), enabled `TetherForegroundService` (`foregroundServiceType="connectedDevice"`) in `AndroidManifest.xml`, and added targeted atomic upload-status queries in `PhotoDao.kt` (`markUploading`, `updateUploadProgress`, `markUploaded`, `markFailed`, `requeueFailedToPending`, `requeueAllFailedToPending`, `recoverStuckUploadingToPending`, `getFailedPhotos`).
- Added `core/upload/` pure-JVM & OkHttp Drive layer (`DriveJsonCodec.kt`, `DriveAuthManager.kt`, `DriveApiClient.kt`, `ResumableUploader.kt`, `UploadBackoffPolicy.kt`): Credential Manager OAuth (`drive.file`), 1× Event Folder `anyone:reader` permission, 2 MiB `RandomAccessFile` chunked resumable upload with offset probe (`bytes */total`), MD5 verification, and typed HTTP error mapping (`401`, `403 storageQuotaExceeded`, `429`, `5xx`).
- Added `FifoUploadCoordinator.kt` (`Semaphore(3)` strict FIFO, immediate slot release on failure, `5s → 15s → 30s` async backoff outside semaphore, 1× silent 401 refresh, 403 quota pause with `autoCleanupSuppressed = true`, `onPhotoUploaded` hook for Task 4), `RetryUploadWorker.kt` (`WorkManager` `CONNECTED` fallback), `TetherForegroundService.kt` (Android 15 `connectedDevice` FGS), and lazy wiring in `CamFlowApp.kt`.
- Added pure-JVM JUnit 5 + MockWebServer + MockK suites (`ResumableUploaderAndApiTest.kt`, `FifoUploadCoordinatorTest.kt`).

### Code Review Notes (Task 3)
- **CRITICAL (`FifoUploadCoordinator.kt` `dispatchLoop`):** Eliminated double `uploadSlots.release()` when `claimNextPendingPhoto()` threw a non-`CancellationException` by tracking `permitHandedToWorker` in a single `try/finally` around permit ownership transfer.
- **CRITICAL (`FifoUploadCoordinator.kt` `drainPendingAndAwait`):** Replaced `MutableSharedFlow<Unit>` (`stateChanged`) with monotonic `stateVersion = MutableStateFlow(0L)` checked before polling state and awaited via `stateVersion.first { it != version }` to prevent lost-wakeup deadlocks on multi-threaded `Dispatchers.IO`.
- **IMPORTANT (`FifoUploadCoordinator.kt`, `CamFlowApp.kt`):** Wrapped upload/finalize steps in `finally` with `canonicalPath`-safe `cleanupExportFileIfDistinct` so temp export files never leak on failure/cancellation (while never touching original local photos), and isolated `CamFlowApp` exports into per-photo subdirectories `cacheDir/exports/photo_${photo.id}` to prevent same-filename collisions across concurrent slots.
- **IMPORTANT (`ResumableUploader.kt`, `DriveApiClient.kt`):** Caught `IOException` in `executeRequest` / `executeCancellable` and invoked `coroutineContext.ensureActive()` before rethrowing so coroutine cancellation propagates as `CancellationException` rather than `IOException("Canceled")`.
- **IMPORTANT (`ResumableUploader.kt` chunk `PUT` loop):** Handled HTTP `404`/`410` mid-chunk session expiry by restarting a fresh upload session from offset `0` once (bounded by `restartedOnExpiry`), invoking `onSessionCreated(newUri)` and `onChunkUploaded(0L, totalBytes)`.
- **IMPORTANT (`DriveAuthManager.kt`):** Replaced `runCatching` in `signInWithCredentialManager()`, `refreshAccessToken()`, and `signOut()` with explicit `try/catch` that rethrows `CancellationException`.
- **MINOR (`FifoUploadCoordinator.kt` `pause`):** Preserved existing quota protection via `current.autoCleanupSuppressed || suppressAutoCleanup` so concurrent `AuthExpired` never clears `DriveQuotaFull` suppression (only `resume()` resets it).
- **Tests (`ResumableUploaderAndApiTest.kt`, `FifoUploadCoordinatorTest.kt`):** Added 8 regression tests covering probe `410` expiry, mid-chunk `404` single restart + loop bound, `308` probe without `Range` header, 0-byte rejection, DAO exception single-release permit cap, temp export cleanup on failure, `pause` `autoCleanupSuppressed` preservation, and multi-threaded `Dispatchers.IO` `drainPendingAndAwait()`.

### Task 2 — USB-C OTG PTP Engine & Fast Export Pipeline (`b064ba4`)
- Added pure-JVM PTP protocol layer (`PtpConstants.kt`, `CameraVendorProfile.kt`, `PtpPacketCodec.kt`, `PtpFormatFilter.kt`) with little-endian `ByteBuffer` encoding/decoding, UTF-16LE `ObjectInfo` filename parsing, Sony/Canon/Nikon/Fujifilm quirk profiles, and strict JPG-only pre-transfer RAW/video rejection.
- Added `ExifDateExtractor.kt` (`DateTimeOriginal` -> `YYYY-MM-DD` with epoch fallback and pure-JVM escaped JSON) and `UsbDeviceMonitor.kt` (MSC vs MTP/PTP interface class detector, `StateFlow<CameraConnectionState>`, `RECEIVER_NOT_EXPORTED` receiver, explicit-package `FLAG_MUTABLE` USB permission intent).
- Added `UsbPtpEngine.kt` (`PtpTransport` boundary, multi-packet `UsbBulkPtpTransport`, atomic `*.tmp` file writes on `ioDispatcher`, `SharedFlow<CapturedPhotoEvent>`, vendor-paced capture loop).
- Added `core/imaging/` (`ImageMath.kt`, `WatermarkRenderer.kt`, `FastExportPipeline.kt`, `QrGenerator.kt`) providing non-upscaling resize math, 5-position non-destructive watermarking, Task 5 `optionalTransform` hook, streaming MD5, ~40 KB thumbnails, and offline ZXing QR generation with locked `#FFFFFF` quiet zone.
- Added pure-JVM JUnit 5 + MockK unit test suites (`PtpEngineAndFilterTest.kt` including 50 RAW + 50 JPG burst verification, `ExportMathAndQrTest.kt`).

### Code Review Notes (Task 2)
- **CRITICAL (`UsbPtpEngine.kt` `readBulkContainer`):** Retried `bulkTransfer` once when `firstRead == 0` to consume trailing USB Still Image Zero-Length Packets (ZLP) after `maxPacketSize`-aligned `DATA` containers before reading `RESP_OK`.
- **IMPORTANT (`PtpPacketCodec.kt`, `UsbPtpEngine.kt`):** Added `decodeContainerType` and checked `type == TYPE_DATA` in `getObjectInfo` / `getObjectBytes` before reading the second container so immediate `TYPE_RESPONSE` errors (`DeviceBusy`, `InvalidObjectHandle`) fast-fail without a 5s stall.
- **IMPORTANT (`UsbPtpEngine.kt` `startCaptureLoop` & `UsbBulkPtpTransport`):** Added elapsed-time fast-null backoff (`50ms` -> `250ms` cap) and `isClosed` loop termination to prevent 100% CPU spin when `interruptIn == null` or USB unplug returns immediate `ENODEV`.
- **IMPORTANT (`UsbDeviceMonitor.kt` `ACTION_USB_DEVICE_DETACHED`):** Broadened detach guard to include `activeDevice == null` so unplugging an MSC camera clears `WrongUsbMode` back to `Disconnected`.
- **IMPORTANT (`UsbDeviceMonitor.kt` `evaluateDevice`):** Preserved an active PTP camera when a `MASS_STORAGE_DETECTED` device attaches (prevents USB-C PD Hub SD card readers from dropping `Connected` state).
- **MINOR (`UsbPtpEngine.kt`):** Enforced ISO 15740 §9.3.1 `TransactionID = 0` for `OP_OPEN_SESSION`, subsequent IDs starting at `1` (skipping `0`/`-1` on wrap), best-effort `OP_CLOSE_SESSION` in `close()`, and consistent `.jpg` normalization for extensionless `FORMAT_EXIF_JPEG` filenames on both first-write and collision paths.
- **MINOR (`UsbDeviceMonitor.kt`, `FastExportPipeline.kt`, `ExifDateExtractor.kt`):** Stored `applicationContext` to avoid Activity leaks; guarded `current.recycle()` with `!current.isRecycled` after `optionalTransform`; trimmed `rawDateTimeOriginal` before regex matching to handle trailing `\n`/`\r\n`.
- **Tests (`PtpEngineAndFilterTest.kt`, `ExportMathAndQrTest.kt`):** Added regression unit tests for ZLP between `DATA` and `RESP_OK`, immediate `TYPE_RESPONSE` fast-fail, `OP_OPEN_SESSION` `txId == 0` + `OP_CLOSE_SESSION`, trailing-newline EXIF timestamps, and extensionless JPEG normalization.

### Task 1 — Context Bootstrap, Scaffold, 3-Theme & Room DB (WAL) (`0a3b072`)
- Added permanent project context and trackers (`AGENTS.md`, `ARCHITECTURE.md`, `IMPLEMENTATION.md`, `CHANGELOG.md`, `docs/PROGRESS.md`, `docs/STRUCTURE.md`, `docs/TEST_TRACKER.md`).
- Scaffolded Android Gradle project (`Kotlin 2.0.21`, `AGP 8.7.2`, `minSdk 26`, `targetSdk 35`, KSP + Room schema export) with `.gitignore` and `.github/workflows/android-ci.yml`.
- Configured `AndroidManifest.xml` (`FOREGROUND_SERVICE_CONNECTED_DEVICE`, no `dataSync`) and `usb_device_filter.xml` (PTP class 6 + Sony/Canon/Nikon/Fujifilm VIDs).
- Implemented 3-theme environmental design system (`ColorTokens.kt`, `Typography.kt`, `CamFlowTheme.kt`) with locked pro-camera hex tokens, tabular mono styles, 4-segment storage bar tokens, and immutable `#FFFFFF` QR quiet zone.
- Implemented `SettingsDataStore.kt` backed by Preferences DataStore.
- Implemented Room WAL database (`Entities.kt`, `Converters.kt`, `EventDao.kt`, `PhotoDao.kt`, `PresetDao.kt`, `CamFlowDatabase.kt`) with zero BLOBs, indexed `captureDateKey` / `eventId` / `(uploadStatus, localState)`, and no destructive migration.
- Implemented `EventStorageManager.kt` enforcing Select-by-Date safety lock, `KEPT_PINNED` / active-upload / locked-event immunity, `THUMB_ONLY` preservation of `thumbPath` & `driveFileUrl`, 24h Trash auto-purge, and active-worker `VACUUM` guard.
- Added JUnit 5 + MockK unit tests (`ColorTokensTest.kt`, `EventStorageManagerTest.kt`).

### Code Review Notes
- **CRITICAL (`app/build.gradle.kts`):** Moved `room { schemaDirectory("$projectDir/schemas") }` out of `android { ... }` to top-level Gradle extension scope so Room plugin configures cleanly.
- **IMPORTANT (`EventStorageManager.kt`):** Injected `ioDispatcher: CoroutineDispatcher = Dispatchers.IO` and wrapped all physical file deletions in `withContext(ioDispatcher)` to guarantee zero blocking disk I/O on caller/Main threads.
- **IMPORTANT (`EventStorageManager.kt` `deleteEventFolder`):** Reordered execution to commit the DB deletion transaction FIRST and delete physical JPG/thumb files on `ioDispatcher` ONLY after transaction commit succeeds (prevents disk data loss if DB transaction throws).
- **MINOR (`CamFlowTheme.kt`):** Simplified `onAccent` to `Color(0xFFFFFFFF)` (removed redundant `if/else`).
- **MINOR (`EventStorageManager.kt`):** Guarded `freedBytes` increments so byte count only accumulates when `deletePhysicalFile` returns `true`.
- **MINOR (`app/proguard-rules.pro`):** Added baseline R8/ProGuard rules file for release builds and updated `docs/STRUCTURE.md`.
- **Tests (`EventStorageManagerTest.kt`):** Updated constructor to pass `Dispatchers.Unconfined` and added tests verifying DB-first transaction ordering on failure and `freedBytes` accounting when physical deletion fails.
