# CamFlow Implementation Spec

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
