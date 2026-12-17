# CamFlow Test Tracker

## Task Verification Matrix

| Task | Test Suite | Local Status | CI Status | Notes |
| :---: | :--- | :---: | :---: | :--- |
| **1** | `ColorTokensTest`, `EventStorageManagerTest` | `BLOCKED_ENV` | `PENDING_CI` | Local host has SapMachine JRE 11 only (no JDK 17 / Android SDK / Gradle CLI). Push triggers `.github/workflows/android-ci.yml`. |
| **2** | `PtpEngineAndFilterTest` (11 tests), `ExportMathAndQrTest` (6 tests) | `BLOCKED_ENV` | `PENDING_CI` | Pure-JVM JUnit 5 + MockK suites written (codec, RAW filter, vendor profiles, MSC/PTP, 50+50 burst, ZLP handling, immediate error fast-fail, ISO 15740 txId=0/CloseSession, extensionless JPG normalization, EXIF trailing-newline/fallback/JSON, resize/watermark math, ZXing QR, MD5); awaiting CI run. |
| **3** | `ResumableUploaderAndApiTest` (11 tests), `FifoUploadCoordinatorTest` (11 tests) | `BLOCKED_ENV` | `PENDING_CI` | Pure-JVM JUnit 5 + MockWebServer + MockK suites (22 tests: 1× folder perm, 3-chunk streaming + 0 per-file perms, F3 drop/resume, probe 410 & mid-chunk 404 restart/bound, 308 no-Range, 0-byte reject, MD5 mismatch, 401/403/429 typing, `DriveJsonCodec`, `Semaphore(3)` FIFO, DAO exception permit cap, immediate slot release + `5s→15s→30s` backoff, 401 refresh vs `AuthExpired`, 403 `DriveQuotaFull` + `autoCleanupSuppressed` preservation, temp export cleanup on failure, crash recovery, FGS notification text, multi-threaded `Dispatchers.IO` drain); awaiting CI run. |
| **4** | `DisplayStateBroadcasterTest` (10 tests), `LocalDisplayServerTest` (4 tests) | `BLOCKED_ENV` | `PENDING_CI` | Pure-JVM JUnit 5 + Ktor CIO + OkHttp integration suites (14 tests: `AUTO_ALL` instant preview -> `UPLOADED` QR ready without `photoVersion` bump, Offline QR hiding, `MANUAL_ONLY`/`STARRED_ONLY` gating, `LOCAL_TRASH`/`REJECTED` clear, `FAILED -> ERROR`, no-op settings idempotency, strict RFC 8259 malformed `exifJson` -> `null`, ZXing SVG `#FFFFFF`/`#09090B`, live WS snapshot/broadcast/multi-client isolation, `start()`/`stop()` restart idempotency, `/api/photo/{id}` streaming + `thumbPath` fallback + `REJECTED`/`TRASH` 404 + path traversal 403, `/api/qr/{id}` SVG vs offline/pending 404); local host lacks JDK 17/Gradle, awaiting CI run. |
| **5** | `XmpBasicParserTest`, `CubeLutParserTest`, `CropRatioTest` | `TODO` | `TODO` | Task 5 |
| **6** | `LoginPreflightViewModelTest`, `DashboardViewModelTest`, `SettingsViewModelTest` | `TODO` | `TODO` | Task 6 |
| **7** | `LivePreviewViewModelTest`, `GalleryCacheViewModelTest` | `TODO` | `TODO` | Task 7 |
| **8** | `CamFlowEndToEndIntegrationTest` | `TODO` | `TODO` | Task 8 |

## Failure Scenarios (F1–F6)

| ID | Scenario | Target Task | Status | Verification Mechanism |
| :---: | :--- | :---: | :---: | :--- |
| **F1** | Camera connected in MSC (Mass Storage) instead of MTP/PC Remote | Task 2 / 6 | `BLOCKED_ENV` | `PtpEngineAndFilterTest` (`UsbDeviceMonitor.assessInterfaceClasses` written in Task 2; UI banner in Task 6; awaiting CI run) |
| **F2** | High-speed RAW+JPG burst flood (skip `.ARW`/`.CR3`/`.NEF`/`.RAF`/`.DNG`, EXIF fallback) | Task 2 / 8 | `BLOCKED_ENV` | `PtpEngineAndFilterTest` (50 RAW + 50 JPG mock burst) & `ExportMathAndQrTest` (EXIF fallback); awaiting CI run |
| **F3** | Mid-upload 4G/5G drop at 60% (persist `uploadSessionUri` + `uploadedBytes`, resume offset) | Task 3 / 8 | `BLOCKED_ENV` | `ResumableUploaderAndApiTest` (MockWebServer chunk-2 503 drop -> `PUT bytes */total` -> resume remaining bytes only) & `FifoUploadCoordinatorTest` (immediate slot release + `5s→15s→30s` backoff); awaiting CI run |
| **F4** | USB cable unplugged mid-session (`connectedDevice` FGS stops, `WorkManager` retries offline queue) | Task 3 / 8 | `BLOCKED_ENV` | `TetherForegroundService` (`connectedDevice` FGS handoff to `RetryUploadWorker`), `FifoUploadCoordinatorTest` (`onScheduleWorkFallback` + `recoverStuckUploads`); instrumented WorkManager E2E in Task 8 |
| **F5** | Select-by-Date / Bulk Delete / 24h Trash purge vs `KEPT_PINNED`, `PENDING`/`UPLOADING`/`FAILED`, `isLocked`, `THUMB_ONLY` | Task 1 / 8 | `BLOCKED_ENV` | `EventStorageManagerTest` (written in Task 1; awaiting CI run) |
| **F6** | DB Reset & `VACUUM` triggered while `UPLOADING > 0` (must refuse to prevent SQLite corruption) | Task 1 / 8 | `BLOCKED_ENV` | `EventStorageManagerTest` (written in Task 1; awaiting CI run) |
