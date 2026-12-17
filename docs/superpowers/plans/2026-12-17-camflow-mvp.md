# CamFlow MVP Implementation Plan (8-Task Optimized)

> **For agentic workers:** REQUIRED SUB-SKILL: `superpowers:subagent-driven-development` + repo `SKILL.md` (`camflow-android-dev`). Operating modes: `caveman` (concise/technical), `superpower` (spec/test-first, real verification), `antislop` (pro-camera UI, clean Kotlin).

**Goal:** Build CamFlow (`frame-relay`), an Android-native Kotlin + Jetpack Compose tether-to-cloud photography app with USB-C OTG JPG capture, 4-state Cache/Trash & Select-by-Date storage management, 3-slot FIFO resumable Google Drive upload (`connectedDevice` FGS), Local WebSocket/HDMI External Display, isolated non-destructive Quick Edit (`.xmp`/`.cube` LUT/Crop), and 3 environmental themes.

**Architecture:** Modular Android app (`core/theme`, `core/data`, `core/hardware`, `core/imaging`, `core/upload`, `core/display`, `feature/*`) backed by Room SQLite (WAL mode) storing file paths & byte telemetry (zero BLOBs). Async pipeline forks immediately after USB JPG transfer into local preview and `Semaphore(3)` FIFO Drive upload.

**Tech Stack:** Kotlin 2.0, Jetpack Compose + Material 3, Room (WAL), Coroutines/Flow, OkHttp 5 + Retrofit, Google Credential Manager (`drive.file`), Coil 3, AndroidX ExifInterface, ZXing Core, Ktor Embedded CIO + WebSockets, WorkManager, DataStore Preferences, JUnit 5 + MockK + Turbine.

**Spec & Guardrails:** `D:\Mini project\frame-relay\SKILL.md` & `D:\Mini project\frame-relay\AGENTS.md`

## Global Constraints
- Android Native Kotlin only; `minSdk = 26`, `targetSdk = 35`, `compileSdk = 35`.
- Android 15 FGS Law: Use `foregroundServiceType="connectedDevice"` for active USB tethering (NEVER `dataSync` as primary due to 6h/24h limit); delegate unplugged/offline retries to `WorkManager`.
- JPG/JPEG-only over USB PTP (`ObjectAdded` → `GetObjectInfo` → `GetObject`); skip `.ARW`, `.CR3`, `.NEF`, `.RAF`, `.DNG`.
- Room SQLite (WAL) stores paths + byte sizes only (NEVER image BLOBs). Indexed `captureDateKey` (`YYYY-MM-DD`) and `(uploadStatus, localState)`.
- 4 Local Storage States: `LOCAL_FULL`, `KEPT_PINNED`, `THUMB_ONLY`, `LOCAL_TRASH` (`trashedAtMillis` + 24h auto-purge).
- Safety Lock: Never bulk-delete or auto-cleanup `KEPT_PINNED`, `PENDING`, `UPLOADING`, `FAILED`, or `isLocked = true` events. Local delete NEVER deletes Drive files.
- Google Drive: `permissions.create(anyone: reader)` called **1× per EventFolder**; max 3 concurrent FIFO uploads (`Semaphore(3)`), resumable 2–4 MB chunks, backoff `5s → 15s → 30s`.
- External Display: Ktor Embedded WebSocket (`http://<ip>:8080`, 65% dark photo / 35% `#FFFFFF` QR, 3s reconnect) + HDMI `Presentation` API backup. Hide QR when Offline; Manual/Starred mode updates display only after approval/push.
- 3 Themes (`Indoor #18181B/#FF6B2B`, `Outdoor #F5F5F2/#D9480F`, `Night #000000/#DC2626`) + `Inter` & `JetBrains Mono` + mandatory `#FFFFFF` QR quiet zone.

## Review Focus
1. **4-State Cache/Trash & Select-by-Date Integrity:** `Select All with Same Date` respects `KEPT_PINNED` and active upload safety locks (`PENDING`/`UPLOADING`/`FAILED`); `THUMB_ONLY` clears `localFullPath` & `fullFileSizeBytes = 0` while preserving `thumbPath` & `driveFileUrl`; `LOCAL_TRASH` auto-purges items older than 24h.
2. **Android 15 FGS Compliance:** Manifest declares `connectedDevice` (not `dataSync`) for tether service; `WorkManager` handles offline/unplugged retries.
3. **Burst RAW+JPG Flood:** PTP filter skips RAW before download; `captureDateKey` falls back cleanly to local date when EXIF `DateTimeOriginal` is absent.
4. **Mid-Upload 4G/5G Drop at 60%:** Persists `uploadSessionUri` + `uploadedBytes`, releases semaphore slot, resumes from exact byte offset.
5. **Active-Worker DB Reset Guard:** `resetAndVacuumDb()` refuses execution while `UPLOADING > 0` to prevent SQLite corruption.

---

### Task 1: Context Bootstrap, Scaffold, 3-Theme & Room DB (WAL)
**Skills:** `superpower`, `antislop`, `caveman`
**Files:**
- Create: `AGENTS.md`, `ARCHITECTURE.md`, `IMPLEMENTATION.md`, `CHANGELOG.md`, `docs/PROGRESS.md`, `docs/STRUCTURE.md`, `docs/TEST_TRACKER.md`, `.gitignore`, `.github/workflows/android-ci.yml`
- Create: `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`, `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`, `app/src/main/res/xml/usb_device_filter.xml`
- Create: `app/src/main/java/com/camflow/CamFlowApp.kt`, `app/src/main/java/com/camflow/core/theme/{ColorTokens.kt,Typography.kt,CamFlowTheme.kt}`
- Create: `app/src/main/java/com/camflow/core/data/prefs/SettingsDataStore.kt`
- Create: `app/src/main/java/com/camflow/core/data/db/{Entities.kt,EventDao.kt,PhotoDao.kt,PresetDao.kt,CamFlowDatabase.kt}`
- Create: `app/src/main/java/com/camflow/core/data/storage/EventStorageManager.kt`
- Test: `app/src/test/java/com/camflow/core/theme/ColorTokensTest.kt`, `app/src/test/java/com/camflow/core/data/storage/EventStorageManagerTest.kt`

**Interfaces:**
- Produces: `AppThemeMode`, `CamFlowColors`, `CamFlowTheme`, `SettingsDataStore`, `EventFolderEntity`, `PhotoItemEntity` (with `captureDateKey`, `uploadStatus`, `localState`, `localFullPath`, `thumbPath`, `fullFileSizeBytes`, `thumbFileSizeBytes`, `trashedAtMillis`, `driveFileUrl`), `UploadStatus`, `LocalStorageState` (`LOCAL_FULL`, `KEPT_PINNED`, `THUMB_ONLY`, `LOCAL_TRASH`), `PresetEntity`, `StorageBreakdown` (4 segments: `uploadedBytes`, `keptBytes`, `pendingBytes`, `trashBytes`), `PhotoDao` (FIFO, `getByCaptureDateKey`, `getStorageBreakdown`, `moveToTrash`, `restoreFromTrash`, `purgeExpiredTrash`, `convertToThumbOnly`), `EventStorageManager` (`selectDeletableByDate`, `moveToTrashSafe`, `purgeTrashOlderThan24h`, `emptyTrashNow`, `cleanUploadedToThumbOnly`, `deleteEventFolder`, `resetAndVacuumDb`).

### Task 2: USB-C OTG PTP Engine & Fast Export Pipeline
**Skills:** `superpower`, `caveman`
**Deliverables:** Custom Kotlin `UsbPtpEngine` (`ObjectAdded`/`GetObject` JPG-only, skip RAW, parse EXIF `DateTimeOriginal` → `captureDateKey`), `UsbDeviceMonitor` (auto-reconnect + MSC vs MTP detection), `FastExportPipeline` (2048px Q85 resize), `WatermarkRenderer` (non-destructive Drive-only), `QrGenerator` (ZXing `#FFFFFF` quiet zone).

### Task 3: Drive OAuth & 3-Slot FIFO Resumable Upload
**Skills:** `superpower`, `caveman`
**Deliverables:** `DriveAuthManager` (Credential Manager `drive.file`), folder-level `permissions.create` 1×, `Semaphore(3)` FIFO in `connectedDevice` `TetherForegroundService`, `ResumableUploader` (2–4 MB chunks + `5s→15s→30s` backoff), `RetryUploadWorker` (`WorkManager` fallback).

### Task 4: External Display Engine (WebSocket + HDMI)
**Skills:** `superpower`, `antislop`, `caveman`
**Deliverables:** `LocalDisplayServer` (Ktor CIO `http://<ip>:8080`), embedded dark HTML5 viewer (65% photo / 35% `#FFFFFF` QR, 3s auto-reconnect), `HdmiPresentationManager` backup, `DisplayStateBroadcaster` (hide QR Offline; Manual/Starred approval gate).

### Task 5: Quick Edit Engine Terisolasi (`.xmp`, `.cube` 3D LUT & Crop)
**Skills:** `superpower`, `caveman`
**Deliverables:** `EditRecipe`, `XmpBasicParser`, `CubeLutParser` (GPU 3D LUT shader), `CropRatio` (`Original`, `4:5`, `9:16`, `1:1`, `16:9`), Copy-Paste Edit Preset, wired non-destructively into Task 2 export pipeline.

### Task 6: UI Core — Login, Dashboard & Settings (`#1`, `#2`, `#5`)
**Skills:** `antislop`, `superpower`, `caveman`
**Deliverables:** `#1 Login` (+ Hardware Preflight MSC/MTP + Offline Tether Mode), `#2 Dashboard` (Event Session, 3-way Upload Mode, 3-slot Queue, Battery/Temp StatusBar, error banners), `#5 Settings` (3-Theme switcher, Watermark, Import `.xmp`/`.cube`, Display & DB controls).

### Task 7: UI Media — Live Preview, Quick Edit & Gallery/Trash (`#3`, `#4`)
**Skills:** `antislop`, `superpower`, `caveman`
**Deliverables:** `#3 Live Preview` (Unreviewed Filmstrip non-blocking, Quick Editor + Copy-Paste, Star/Reject/Push TV, QR), `#4 Gallery & Cache Manager` (Sticky Date Headers + 1-tap `Select All Same Date`, Smart Selection Pills, Pin/Keep, 4-segment Storage Bar `Uploaded/Kept/Pending/Trash`, Trash Drawer + 24h auto-purge / Empty Trash, Event Switcher + Lock).

### Task 8: E2E Integration, Final Audit & Hardware Smoke
**Skills:** `superpower`, `caveman`
**Deliverables:** Full integration test suite (Mock USB + MockWebServer Drive + Room + Ktor WS) covering all upload modes, 5 failure scenarios + Cache/Trash/Select-by-Date flows, `docs/HARDWARE_SMOKE_TEST.md`, final `SKILL.md` lock, whole-branch review.
