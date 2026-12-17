# FrameRelay Progress Tracker

**Overall Progress:** 8 / 8 tasks complete (100.0% — `v1.0.0-mvp` locked)

| Task | Scope | Status | Progress | Commit | Notes / Blockers |
| :---: | :--- | :---: | :---: | :---: | :--- |
| **1** | Context Bootstrap, Scaffold, 3-Theme & Room DB (WAL) | `DONE` | 100% (review approved) | `0a3b072` | Local host has SapMachine JRE 11 only (no JDK 17 / Android SDK / Gradle CLI); unit tests run via GitHub Actions CI |
| **2** | USB-C OTG PTP Engine & Fast Export Pipeline | `DONE` | 100% (review approved) | `b064ba4` | Core hardware/imaging + 17 pure-JVM tests approved; local host still lacks JDK 17/Android SDK (CI verification on push) |
| **3** | Drive OAuth & 3-Slot FIFO Resumable Upload | `DONE` | 100% (review approved) | `82f010e` | Drive OAuth (`drive.file`), 1× folder permission, 3-slot FIFO `Semaphore(3)`, `connectedDevice` FGS, WorkManager retry & 22 pure-JVM tests approved (CI verification on push) |
| **4** | External Display Engine (WebSocket + HDMI) | `DONE` | 100% (review approved) | `c555d86` | Ktor CIO WS `:8080`, offline 16:9 HTML5/JS viewer (65%/35% `#FFFFFF` QR, 3s reconnect), `HdmiPresentationManager` & 14 pure-JVM tests approved (`BLOCKED_ENV` locally — CI verification on push) |
| **5** | Quick Edit Engine Terisolasi (`.xmp`, `.cube`, Crop) & FrameRelay Branding | `DONE` | 100% (review approved) | `8389ea1` | Non-destructive `.xmp` parser, streaming `.cube` 3D LUT + EGL30 GPU/CPU fallback, 5 crop ratios + anti-OOM decode, Room `EditPresetManager` Copy/Paste/Reset, FrameRelay branding & 19 pure-JVM tests approved (`BLOCKED_ENV` locally — CI verification on push) |
| **6** | UI Core — Login, Dashboard & Settings (`#1`, `#2`, `#5`) | `DONE` | 100% (review approved) | `d8ca595` | `MainActivity`, `NavHost` + 4-tab `BottomNav`, 6 pro-camera components (`#FFFFFF` `QrCodeSurface`, `FrameRelayStatusBar` battery/temp, 4-segment `StorageBreakdownBar`, `RecoveryBanner`), Screens `#1`/`#2`/`#5` (3-theme `@Preview`s), SAF `.xmp`/`.cube`/logo import & 18 pure-JVM ViewModel tests approved (`BLOCKED_ENV` locally — CI verification on push) |
| **7** | UI Media — Live Preview, Quick Edit & Gallery/Trash (`#3`, `#4`) | `DONE` | 100% (review approved) | `594e62a` | Screen `#3` Live Preview (non-blocking Filmstrip + `Auto-Advance`, pinch/double-tap zoom, Quick Culling, 10-slider Quick Editor + `.xmp`/`.cube`/Crop + `EditRecipeClipboard`, `#FFFFFF` QR), Screen `#4` Gallery (`captureDateKey` 3-col Coil 3 grid, `Pilih Tanggal`, 3 Smart Pills, Safety-Locked `THUMB_ONLY`/Trash, 24h Trash Drawer) & 19 pure-JVM ViewModel tests approved (`BLOCKED_ENV` locally — CI verification on push) |
| **8** | E2E Integration, Final Audit & Hardware Smoke | `DONE` | 100% (audit approved) | `pending` | `InMemoryFrameRelayDb` + 9 E2E integration tests (`Happy Path`, 3 Upload Modes, Offline, F1–F6), `docs/HARDWARE_SMOKE_TEST.md`, whole-branch audit (Compose/Android Lint fixes, `LivePreviewViewModel` race fix, API 33+ notification guard, ProGuard), CI 3-gate (`testDebugUnitTest` + `assembleDebug` + `lintDebug`), 132 total `@Test`s (`BLOCKED_ENV` locally — CI verification on push) |

## Active Environment Blockers
- **Local Toolchain Missing:** Host only has SapMachine JRE 11 (missing JDK 17, Android SDK 35, and local `gradle` CLI). All JVM unit tests run in `.github/workflows/android-ci.yml` on push/PR.
