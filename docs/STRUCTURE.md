# FrameRelay Directory Structure

```text
frame-relay/
├── .github/workflows/
│   └── android-ci.yml                          # GitHub Actions CI: JDK 17 + Gradle 8.10.2 testDebugUnitTest, assembleDebug & lintDebug
├── .gitignore                                  # Android/Gradle ignores + .superpowers/
├── AGENTS.md                                   # Permanent agent context, 8-task roadmap, locked rules & Git gate
├── ARCHITECTURE.md                             # 4-tier architecture, package boundaries, async pipeline & Room WAL schema
├── CHANGELOG.md                                # Keep a Changelog entries + independent Code Review Notes
├── IMPLEMENTATION.md                           # Task-by-task technical spec & 4-state Cache/Trash state machine
├── SKILL.md                                    # Locked FrameRelay engineering guardrails, 3-theme tokens & post-MVP roadmap
├── build.gradle.kts                            # Root Gradle plugin declarations (AGP, Kotlin, Compose, KSP, Room)
├── gradle.properties                           # JVM args, parallel/caching, AndroidX, non-transitive R
├── settings.gradle.kts                         # Root project name (CamFlow) & :app module include
├── gradle/
│   ├── libs.versions.toml                      # Version catalog (Kotlin 2.0.21, AGP 8.7.2, Room 2.6.1, Compose BOM, etc.)
│   └── wrapper/gradle-wrapper.properties       # Gradle 8.10.2 distribution metadata
├── docs/
│   ├── HARDWARE_SMOKE_TEST.md                  # Field hardware smoke checklist (Android 14/15, Sony/Canon/Nikon/Fuji, HDMI/QR)
│   ├── PROGRESS.md                             # Task 1–8 status table, commit hashes & environment blockers
│   ├── STRUCTURE.md                            # This directory map
│   └── TEST_TRACKER.md                         # Task 1–8 & F1–F6 failure scenario verification matrix
└── app/
    ├── build.gradle.kts                        # :app config (minSdk 26, targetSdk 35, KSP, top-level Room schema export, JUnit 5)
    ├── proguard-rules.pro                      # Baseline R8 / ProGuard rules for Room, Coroutines, OkHttp/Ktor
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml             # Permissions (CONNECTED_DEVICE FGS, USB host feature, no dataSync)
        │   ├── res/
        │   │   ├── values/strings.xml          # App name string resource
        │   │   └── xml/usb_device_filter.xml   # PTP class 6 + Sony/Canon/Nikon/Fujifilm USB VIDs
        │   └── java/com/camflow/
        │       ├── CamFlowApp.kt               # Application entry holding Room DB, Settings, Storage, Upload, Display, QuickEdit & Telemetry
        │       ├── MainActivity.kt             # Single-activity Compose host (USB onNewIntent, Telemetry & HDMI Activity binding)
        │       ├── ui/
        │       │   ├── components/
        │       │   │   ├── FrameRelayStatusBar.kt  # Top pro-camera telemetry strip (USB, mode, BatteryManager % + °C)
        │       │   │   ├── StatusBadge.kt          # Rectangular tabular-mono status badges (7 variants)
        │       │   │   ├── QueueRow.kt             # FIFO upload slot/queue row with smooth progress & retry action
        │       │   │   ├── QrCodeSurface.kt        # Immutable #FFFFFF/#09090B QR panel (off-Main-Thread ImageBitmap)
        │       │   │   ├── RecoveryBanner.kt       # High-contrast action banners (Offline, USB/MSC, Auth Expired, Quota)
        │       │   │   └── StorageBreakdownBar.kt  # 4-segment internal storage bar (Uploaded/Kept/Pending/Trash) + StatFs GB
        │       │   └── navigation/
        │       │       ├── FrameRelayDestination.kt # Route definitions & 4-tab BottomNav metadata
        │       │       └── FrameRelayAppRoot.kt    # Live 3-theme NavHost, startup purge/auto-start, BottomNav & all 5 screens wired
        │       ├── feature/
        │       │   ├── login/
        │       │   │   ├── LoginViewModel.kt       # Google OAuth, Offline Tether Mode & USB MSC/MTP preflight state
        │       │   │   └── LoginScreen.kt          # Screen #1 Login & Hardware Preflight + 3-theme @Previews
        │       │   ├── dashboard/
        │       │   │   ├── DashboardViewModel.kt   # 3-way Upload switch, 3-slot FIFO queue, Event Folder, Display & Recovery
        │       │   │   └── DashboardScreen.kt      # Screen #2 Dashboard Command Center + Folder/QR modals + 3-theme @Previews
        │       │   ├── preview/
        │       │   │   ├── LivePreviewViewModel.kt # Non-blocking Filmstrip, Quick Culling, Quick Editor & Offline/Drive QR state
        │       │   │   └── LivePreviewScreen.kt    # Screen #3 Live Preview, Zoom Canvas, Filmstrip, Quick Editor & 3-theme @Previews
        │       │   ├── gallery/
        │       │   │   ├── GalleryViewModel.kt     # Date grouping, Select-by-Date, Smart Pills, Safety Lock & 24h Trash state
        │       │   │   └── GalleryScreen.kt        # Screen #4 Date-Grouped Coil 3 Grid, Multi-Select Bar, Trash Sheet & @Previews
        │       │   └── settings/
        │       │       ├── SettingsViewModel.kt    # 3-theme, Export/Watermark, SAF Preset Manager, Display & DB Reset guard
        │       │       └── SettingsScreen.kt       # Screen #5 Settings & Field Setup + SAF pickers + 3-theme @Previews
        │       └── core/
        │           ├── edit/
        │           │   ├── EditRecipeClipboard.kt      # App-scoped StateFlow<EditRecipe?> clipboard shared by Screen #3 & #4
        │           │   ├── EditRecipeModels.kt         # CropAspectRatio, NormalizedCropRect, XmpToneParams & EditRecipe
        │           │   ├── EditRecipeCodec.kt          # Pure-JVM RFC 8259 EditRecipe/XmpToneParams JSON codec (strict \uXXXX)
        │           │   ├── XmpBasicParser.kt           # XXE-safe Lightroom/ACR .xmp parser (crs-scoped, top-level rdf:Description)
        │           │   ├── CubeLutParser.kt            # Streaming 17/33/65 .cube 3D LUT parser & deterministic CPU CubeLutEvaluator
        │           │   ├── CropAndRatioEngine.kt       # 5-ratio crop math, anti-OOM computeSafeDecodeTargetEdge & Bitmap crop
        │           │   ├── GpuLutRenderer.kt           # Offscreen EGL14/GLES30 GL_TEXTURE_3D shader & 64-row strip CPU fallback
        │           │   ├── EditPresetManager.kt        # Room PresetDao/PhotoDao import, cacheEpoch LRU LUT cache, Copy/Paste/Reset
        │           │   └── QuickEditProcessor.kt       # Isolated limitedParallelism(2) edit pipeline & zero-overhead passthrough
        │           ├── display/
        │           │   ├── DisplayModels.kt            # DisplaySyncMode, DisplayQrStatus, Frame/Server/HDMI StateFlow models
        │           │   ├── DisplayJsonCodec.kt         # Pure-JVM RFC 8259 JSON codec, StrictJsonObjectValidator & ZXing SVG QR
        │           │   ├── DisplayStateBroadcaster.kt  # Single StateFlow source of truth (Offline/Auto/Starred/Manual + photoVersion)
        │           │   ├── LocalNetworkAddressResolver.kt # Pure-JVM LAN IPv4 address resolver (wlan/ap priority)
        │           │   ├── ExternalDisplayHtml.kt      # Offline 16:9 HTML5/JS viewer (65% dark / 35% #FFFFFF QR, 3s reconnect)
        │           │   ├── LocalDisplayServer.kt       # Ktor CIO WS server (:8080), canonical path guard & per-client StateFlow push
        │           │   └── HdmiPresentationManager.kt  # DisplayManager + WeakReference<Activity> Presentation backup & EXIF rotation
        │           ├── theme/
        │           │   ├── ColorTokens.kt      # AppThemeMode, CamFlowColors (3 palettes + immutable #FFFFFF QR)
        │           │   ├── Typography.kt       # Inter UI + JetBrains Mono tabular numeral (`tnum`) styles
        │           │   └── CamFlowTheme.kt     # LocalCamFlowColors CompositionLocal & CamFlowTheme composable
        │           ├── hardware/
        │           │   ├── DeviceTelemetryMonitor.kt # Sticky BatteryManager %/°C receiver, IO StatFs & compact formatters
        │           │   ├── PtpConstants.kt     # ISO 15740 PTP opcodes, events, responses, formats & USB classes
        │           │   ├── CameraVendorProfile.kt # Sony/Canon/Nikon/Fujifilm/Generic timing quirks & PC Remote hints
        │           │   ├── PtpPacketCodec.kt   # Pure-JVM little-endian PTP command/event/ObjectInfo UTF-16LE codec
        │           │   ├── PtpFormatFilter.kt  # Pre-transfer JPG-only filter rejecting RAW/video/HEIF extensions
        │           │   ├── ExifDateExtractor.kt # DateTimeOriginal -> YYYY-MM-DD with epoch fallback & JSON serializer
        │           │   ├── UsbDeviceMonitor.kt # MSC vs PTP/MTP preflight detector & USB BroadcastReceiver StateFlow
        │           │   └── UsbPtpEngine.kt     # PtpTransport, multi-packet UsbBulkPtpTransport & atomic capture engine
        │           ├── imaging/
        │           │   ├── ImageMath.kt        # Pure-JVM aspect-preserving resize (no upscale) & 5-pos watermark rect math
        │           │   ├── WatermarkRenderer.kt # Non-destructive ARGB_8888 bitmap watermark compositing
        │           │   ├── FastExportPipeline.kt # EXIF-oriented export (2048px Q85), Task 5 transform hook, MD5 & thumbs
        │           │   └── QrGenerator.kt      # Offline ZXing QR matrix & bitmap generator (#FFFFFF / #09090B locked)
        │           ├── upload/
        │           │   ├── DriveJsonCodec.kt   # Pure-JVM Drive v3 JSON encoder & string-aware key extractor (no org.json)
        │           │   ├── DriveAuthManager.kt # Credential Manager OAuth (drive.file), DriveTokenProvider & OfflineMode
        │           │   ├── DriveApiClient.kt   # OkHttp Drive v3 client: 1x folder permission & typed DriveApiException
        │           │   ├── ResumableUploader.kt # DriveFileUploader & 2 MiB RandomAccessFile chunked resumable uploader + MD5
        │           │   ├── UploadBackoffPolicy.kt # Exponential backoff schedule (5s -> 15s -> 30s cap)
        │           │   ├── FifoUploadCoordinator.kt # Semaphore(3) FIFO pool, 401 refresh, 403 quota lock & Task 4 hook
        │           │   ├── RetryUploadWorker.kt # WorkManager CONNECTED fallback worker (camflow_retry_uploads)
        │           │   └── TetherForegroundService.kt # Android 15 connectedDevice FGS & live status notification
        │           └── data/
        │               ├── prefs/
        │               │   └── SettingsDataStore.kt    # Preferences DataStore for theme, upload/resize/display/watermark prefs
        │               ├── db/
        │               │   ├── Entities.kt             # EventFolderEntity, PhotoItemEntity (zero BLOBs), PresetEntity, StorageBreakdown
        │               │   ├── Converters.kt           # Room TypeConverters for UploadStatus, LocalStorageState, PresetType
        │               │   ├── EventDao.kt             # EventFolder CRUD & lock/Drive folder queries
        │               │   ├── PhotoDao.kt             # FIFO queue, atomic upload mutations, captureDateKey, 4-segment storage & Trash
        │               │   ├── PresetDao.kt            # .xmp / .cube preset persistence
        │               │   └── CamFlowDatabase.kt      # Room WAL database (exportSchema=true, no destructive migration, VACUUM helper)
        │               └── storage/
        │                   └── EventStorageManager.kt  # Select-by-Date, safe Trash/Restore, 24h auto-purge, Clean Uploaded, guarded VACUUM
        └── test/java/com/camflow/
            ├── e2e/
            │   ├── InMemoryFrameRelayDb.kt             # SQL-faithful pure-JVM EventDao, PhotoDao, PresetDao & transaction/VACUUM mock
            │   └── FrameRelayEndToEndIntegrationTest.kt # 9-scenario E2E suite (Happy Path, 3 Modes, Offline, F1–F6 across all modules)
            ├── feature/
            │   ├── login/
            │   │   └── LoginViewModelTest.kt           # Offline Tether, USB preflight states, Google Sign-In & permission actions
            │   ├── dashboard/
            │   │   └── DashboardViewModelTest.kt       # 3-way upload switch, 3-slot FIFO cap, 4 recovery banners, Drive folder & WS
            │   ├── preview/
            │   │   └── LivePreviewViewModelTest.kt     # Auto-Advance filmstrip, Culling/Safety Locks, Upload Now resume, Edit & QR
            │   ├── gallery/
            │   │   └── GalleryViewModelTest.kt         # Date grouping, Select-by-Date, Smart Pills, Safety Lock, THUMB_ONLY & Trash
            │   └── settings/
            │       └── SettingsViewModelTest.kt        # 3-theme, export/watermark, real EditPresetManager import/delete & DB reset guard
            └── core/
            ├── theme/
            │   └── ColorTokensTest.kt                  # Verifies all 3 theme palettes, storage bar tokens & #FFFFFF QR invariant
            ├── hardware/
            │   └── PtpEngineAndFilterTest.kt           # Verifies PTP codec, RAW filter, vendor profiles, MSC/PTP & 50+50 burst
            ├── imaging/
            │   └── ExportMathAndQrTest.kt              # Verifies EXIF date/JSON, resize math, 5-pos watermark rect, QR & MD5
            ├── edit/
            │   ├── XmpBasicParserTest.kt               # Valid/child/partial/corrupt/XXE/exif-collision/nested-Look XMP tests
            │   ├── CubeLutParserTest.kt                # 17^3/33^3, custom domain, inline #, trilinear blend & invalid .cube tests
            │   ├── CropAndRatioEngineTest.kt           # 5 ratios (6000x4000 & 4000x6000), 45MP anti-OOM & EditRecipeCodec tests
            │   └── EditPresetManagerAndPipelineTest.kt # Room import/rollback/delete, 1050-ID paste, non-destructive hash & passthrough
            ├── display/
            │   ├── DisplayStateBroadcasterTest.kt      # Sync modes (AUTO/STARRED/MANUAL), Offline QR hide, malformed EXIF & SVG QR
            │   └── LocalDisplayServerTest.kt           # Live Ktor CIO + OkHttp WS broadcast, multi-client, path traversal 403 & QR SVG
            ├── upload/
            │   ├── ResumableUploaderAndApiTest.kt      # MockWebServer tests: 1x folder perm, 3-chunk upload, F3 drop/resume, MD5, 401/403/429
            │   └── FifoUploadCoordinatorTest.kt        # Semaphore(3) FIFO, immediate slot release + backoff, 401 refresh, 403 quota lock, recovery
            └── data/storage/
                └── EventStorageManagerTest.kt          # Verifies safety locks, pinned/locked/active immunity, THUMB_ONLY, 24h purge & VACUUM guard
```
