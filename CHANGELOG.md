# Changelog

All notable changes to CamFlow (`frame-relay`) follow [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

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
