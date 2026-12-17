# Changelog

All notable changes to CamFlow (`frame-relay`) follow [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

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
