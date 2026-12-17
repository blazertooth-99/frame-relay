# CamFlow (`frame-relay`) — Permanent Agent Context

Read `SKILL.md` + this file before any code change. Load extra context strictly in order: `docs/STRUCTURE.md` → `ARCHITECTURE.md` → `docs/PROGRESS.md` → relevant `IMPLEMENTATION.md` section.

## Operating Modes (Mandatory)
- **`caveman`:** Concise, technical-only docs, commit messages, PR/review notes, and `CHANGELOG.md`. Zero filler.
- **`superpower`:** Spec/test-first before core logic. Never claim pass without real verification (`./gradlew testDebugUnitTest` / CI). Root-cause fixes only — no silent `try-catch` or arbitrary `delay()`.
- **`antislop`:** Pro-camera hardware UI (Sony Alpha / Leica / Capture One): high-contrast, crisp borders, zero SaaS gradients, zero boilerplate cards. Clean idiomatic Kotlin (`Coroutines`/`Flow`/`StateFlow`).

## 8-Task Roadmap
| Task | Scope |
| :--- | :--- |
| **1** | Context bootstrap, Gradle scaffold, 3-Theme design system, `SettingsDataStore`, Room WAL DB & `EventStorageManager` |
| **2** | USB-C OTG PTP engine (JPG-only, EXIF `captureDateKey`), MSC/MTP monitor, 2048px Q85 export, Watermark, ZXing QR |
| **3** | Google Drive OAuth (Credential Manager `drive.file`), 1× folder permission, 3-slot FIFO `Semaphore(3)` in `connectedDevice` FGS, Resumable Upload, `WorkManager` retry |
| **4** | External Display Engine: Ktor CIO WebSocket (`http://<ip>:8080`, 65% photo / 35% `#FFFFFF` QR, 3s reconnect) + HDMI `Presentation` backup |
| **5** | Isolated non-destructive Quick Edit (`.xmp`, `.cube` 3D LUT GPU shader, Crop ratios, Copy-Paste preset) |
| **6** | UI Core: `#1 Login` (Preflight + Offline Tether), `#2 Dashboard` (Event, 3-way Upload Mode, 3-slot Queue, Telemetry), `#5 Settings` |
| **7** | UI Media: `#3 Live Preview` (non-blocking Unreviewed Filmstrip + Quick Edit) & `#4 Gallery & Cache/Trash Manager` (Select-by-Date + 4-segment bar) |
| **8** | E2E integration suite (Mock USB + MockWebServer Drive + Room + Ktor WS), F1–F6 scenarios, `docs/HARDWARE_SMOKE_TEST.md`, final audit |

## Locked Technical Rules
1. **Android 15 FGS Law:** Active USB tethering MUST use `android:foregroundServiceType="connectedDevice"`. NEVER use `dataSync` as primary (6h/24h quota). Delegate unplugged/offline retries to `WorkManager`.
2. **USB PTP JPG-Only & `captureDateKey`:** Skip RAW (`.ARW`, `.CR3`, `.NEF`, `.RAF`, `.DNG`) before `GetObject`. Populate `captureDateKey` (`YYYY-MM-DD`) from EXIF `DateTimeOriginal` (fallback: local receive date).
3. **Room WAL (Zero BLOBs) & 4-State Cache/Trash:**
   - Store file paths + byte telemetry only (`filesDir` full JPG, `cacheDir` ~40 KB thumb). Index `captureDateKey`, `eventId`, `(uploadStatus, localState)`.
   - `LOCAL_FULL` | `KEPT_PINNED` | `THUMB_ONLY` (`localFullPath = null`, `fullFileSizeBytes = 0`, keep `thumbPath` + `driveFileUrl`) | `LOCAL_TRASH` (`trashedAtMillis`, 24h auto-purge).
   - **Safety Lock:** Never bulk-delete or auto-clean `KEPT_PINNED`, `PENDING`, `UPLOADING`, `FAILED`, or `isLocked = true` events. Local delete/trash NEVER deletes Drive files.
   - **No Destructive Migration:** Never call `fallbackToDestructiveMigration()`. Export schema + explicit `Migration(old, new)`.
4. **QR Quiet Zone:** Always pure `#FFFFFF` background + `#09090B` foreground in all 3 themes and External Display.

## Git & Docs Gate (Per Task)
1. Pass unit/integration tests (or record `BLOCKED_ENV` honestly + verify in GitHub Actions CI).
2. Independent code review → append findings & fixes to `CHANGELOG.md` under `### Code Review Notes`.
3. Sync `ARCHITECTURE.md`, `IMPLEMENTATION.md`, `docs/PROGRESS.md`, `docs/STRUCTURE.md`, `docs/TEST_TRACKER.md`.
4. Commit with conventional format (`<type>(<scope>): <concise summary>`) and push to active branch.
