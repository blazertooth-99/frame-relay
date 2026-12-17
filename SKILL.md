---
name: camflow-android-dev
description: Panduan permanen arsitektur, design system pro-kamera, aturan pipeline USB-to-Drive, manajemen cache/trash, dan standar Git/Docs untuk pengembangan & pemeliharaan lanjutan aplikasi FrameRelay Android (Kotlin + Jetpack Compose).
---

# FrameRelay — Next Development Skill & Engineering Guardrails

Baca file ini **sebelum menulis atau mengubah satu baris kode pun** di sesi pengembangan lanjutan.

## 1. Read-First Context Protocol (Hemat Token)
Jangan melakukan full-repo scan secara membabi buta. Muat konteks hanya dalam urutan ini:
1. `docs/STRUCTURE.md` — Peta folder & lokasi file aktual.
2. `ARCHITECTURE.md` — Batas modul, kontrak layer, dan skema Room DB.
3. `docs/PROGRESS.md` — Status task terakhir, *blocker*, dan commit terakhir.
4. `IMPLEMENTATION.md` — Baca **hanya** bagian modul yang akan disentuh.

---

## 2. Operating Modes Wajib
* **`caveman`:** Semua komunikasi, rencana, catatan review, dan update `CHANGELOG.md` wajib padat, langsung ke poin teknis, tanpa basa-basi atau paragraf pengisi.
* **`superpower`:**
  * Terapkan *spec/test-first* sebelum mengubah logika inti.
  * Dilarang mengklaim selesai sebelum menjalankan verifikasi nyata (`./gradlew testDebugUnitTest` / `./gradlew assembleDebug`).
  * Jika terjadi bug, lakukan *root-cause analysis* — dilarang menambal gejala dengan `try-catch` kosong atau `delay()` asal-asalan.
* **`antislop`:**
  * UI wajib bergaya *pro-camera hardware* (Sony Alpha / Leica / Capture One): tegas, kontras tinggi, nol gradien SaaS generik, nol kartu/dekorasi *boilerplate*.
  * Kode Kotlin wajib bersih, idiomatis (Coroutines/Flow/StateFlow), tanpa abstraksi berlebihan yang hanya dipakai 1 tempat.

---

## 3. Non-Negotiable Architecture Invariants
Setiap perubahan fitur di masa depan **DILARANG** melanggar 7 aturan inti berikut:

### A. USB-C OTG PTP/MTP Engine
* Gunakan Custom Kotlin PTP parser (`ObjectAdded` → cek `ObjectInfo` → `GetObject`).
* **JPG/JPEG-only:** Abaikan semua file RAW (`.ARW`, `.CR3`, `.NEF`, `.RAF`, `.DNG`) sebelum transfer dimulai agar jalur USB tidak tersumbat.
* Baca EXIF `DateTimeOriginal` untuk mengisi `captureDateKey` (`YYYY-MM-DD`). Jika EXIF kosong, fallback ke *timestamp* lokal saat diterima.
* Selalu pertahankan deteksi mode kamera **MSC vs MTP/PC Remote** di Hardware Preflight.

### B. Android 14/15 Foreground Service & Offline-First
* Wajib gunakan Foreground Service tipe **`connectedDevice`** (terikat ke USB) untuk sesi tethering panjang. **Dilarang** mengandalkan `dataSync` sebagai layanan utama karena limit 6 jam/24 jam di Android 15.
* Delegasikan *retry* antrean saat kabel dilepas atau sinyal kembali ke `WorkManager`.
* **Offline Tether Mode:** Aplikasi tidak boleh mengunci fotografer di layar Google Login. Capture USB, Live Preview HP, dan Local WebSocket Display harus tetap jalan 100% offline.

### C. Room SQLite (WAL) & 4-State Cache/Trash Lifecycle
* **DILARANG menyimpan file gambar (BLOB) di SQLite.** Simpan file fisik di internal storage (`filesDir` untuk antrean aktif, `cacheDir` untuk thumbnail), dan simpan hanya path + ukuran byte + metadata di Room.
* Wajib pertahankan indeks pada `captureDateKey` dan `(uploadStatus, localState)` untuk performa instan fitur **Select All with Same Date** dan kalkulasi storage (`SUM(fullFileSizeBytes)`).
* **4 State Penyimpanan Lokal (terpisah dari Status Cloud):**
  1. `LOCAL_FULL` — JPG asli + thumbnail ada di HP.
  2. `KEPT_PINNED` — Dikunci user; **kebal** dari Clean Uploaded, Select by Date bulk delete, dan auto-cleanup.
  3. `THUMB_ONLY` — JPG asli dihapus (set `localFullPath = null`, `fullFileSizeBytes = 0`); thumbnail (~40 KB) & `driveFileUrl` tetap ada agar Gallery & QR tetap hidup.
  4. `LOCAL_TRASH` — Dipindah sementara dengan `trashedAtMillis` untuk auto-purge 24 jam atau kosongkan manual.
* **Safety Lock:** File berstatus `PENDING`, `UPLOADING`, atau `FAILED` **tidak boleh** ikut terhapus oleh aksi *bulk delete* / *auto-cleanup*.
* Menghapus file lokal atau mengosongkan Sampah di aplikasi **TIDAK PERNAH** menghapus file di Google Drive.

### D. Google Drive Upload Pipeline (FIFO 3-Slot)
* **Anti Rate-Limit:** Panggil `permissions.create(anyone: reader)` **HANYA 1× di level Folder Event**. Dilarang memanggil permission per file.
* Kunci konkurensi tepat di **3 worker FIFO** via `Semaphore(3)` berdasarkan `createdAt` terlama.
* Gunakan Resumable Upload (chunk `2–4 MB`) + *exponential backoff* (`5s → 15s → 30s`).
* Profil kompresi export default: `2048px Q85` (~1.5 MB) + opsi Watermark non-destructive sebelum masuk antrean upload.

### E. External Display Engine (`com.camflow.core.display`)
* Default: **Ktor Embedded WebSocket (`http://<ip>:8080`)** agar port USB-C bebas untuk Kamera + USB-C PD Hub. Backup: Android `Presentation` API (HDMI) yang **wajib** memakai `Activity` window token via `WeakReference<Activity>` (dilarang `applicationContext.createDisplayContext()`).
* Layout Display: 65% area foto gelap + 35% panel QR putih murni (`#FFFFFF` / `#09090B`) dengan *auto-reconnect* 3 detik, 100% offline (SVG QR lokal via ZXing, nol CDN eksternal).
* Sembunyikan panel QR secara otomatis saat mode Offline (foto melebar 100%); di mode Manual/Starred, update layar eksternal hanya setelah foto disetujui/di-push.
* Endpoint `/api/photo/{id}` wajib memvalidasi canonical path terhadap `allowedRoots` (`filesDir`, `cacheDir`) dan menolak `LOCAL_TRASH`/`REJECTED`.

### F. Quick Edit Non-Destructive (`com.camflow.core.edit` — `.xmp`, `.cube` 3D LUT, Crop)
* Proses edit & LUT GPU harus selalu non-destructive terhadap file JPG lokal sumber (`PhotoItemEntity.editRecipeJson` metadata-only; zero schema change), dan berjalan di dispatcher terisolasi (`Dispatchers.Default.limitedParallelism(2)`) agar tidak memblokir *capture thread* USB maupun *Unreviewed Filmstrip*.
* `XmpBasicParser` wajib membatasi pembacaan ke namespace Camera Raw (`crs:`) pada direct child `<rdf:Description>` dari `<rdf:RDF>` (mencegah kolisi `exif:*` dan nested `<crs:Look>`).
* `GpuLutRenderer` wajib membatasi `EGL14.eglTerminate(EGL_DEFAULT_DISPLAY)` hanya saat `displayInitialized == true` (mencegah refcount underflow HWUI/Compose) dan menyediakan *deterministic CPU strip fallback*.
* Foto tanpa edit (`recipe == null || recipe.isIdentity`) wajib melewati tahap edit (*zero-overhead passthrough*).
* **Branding vs Internal IDs:** Nama user-facing resmi adalah **FrameRelay** (`strings.xml`, External Display, FGS notification); pertahankan `namespace`/`applicationId` (`com.camflow`) & `camflow.db` selama sprint aktif.

---

## 4. UI & 3-Theme Design System Rules
* **Komponen Reusable (`com.camflow.ui.components`):** `FrameRelayStatusBar` (telemetri `BatteryManager` `%` + `°C`), `StatusBadge`, `QueueRow`, `QrCodeSurface` (wajib `ImageBitmap` off-Main-Thread tanpa manual `.recycle()`, latar `#FFFFFF` / `#09090B`), `RecoveryBanner`, dan `StorageBreakdownBar` (4 segmen).
* **Screen Core & Media (`com.camflow.feature.*` & `com.camflow.ui.navigation`):** `MainActivity` (`singleTop` + `onNewIntent` USB + `HdmiPresentationManager.attachActivity`/`detachActivity`), `FrameRelayAppRoot` (`NavHost` + flat 4-tab `BottomNav` minimal `48dp`), `feature/login`, `feature/dashboard`, `feature/preview` (non-blocking Unreviewed Filmstrip + Quick Editor + `EditRecipeClipboard`), `feature/gallery` (`captureDateKey` 3-col Coil 3 grid + Select-by-Date + Safety Lock + 24h Trash Drawer), `feature/settings`.
* **Disiplin Compose & Media:** Wajib `@Immutable` `UiState`, `key` + `contentType` pada `LazyVerticalGrid`/`LazyRow`, bungkus Coil 3 `ImageRequest` (`LocalPlatformContext.current`) dalam `remember(context, path)`, gunakan draw-phase `Modifier.graphicsLayer { ... }`, hindari `StateFlow.value` di dalam body Composable/`remember` (pakai `collectAsStateWithLifecycle()` agar lolos Compose Lint `StateFlowValueCalledInComposition`), hindari blocking I/O / `file.delete()` di Main Thread (gunakan `NonCancellable + ioDispatcher` untuk cleanup temp SAF), hindari write DataStore/Room per-frame pada `Slider` (simpan saat `onValueChangeFinished`), dan jangan pernah menimpa `uploadStatus = 'UPLOADED'` menjadi `'REJECTED'` saat `rejectAndMoveToTrash`.
* **Android 13+ Notifikasi & Lint:** Wajib cek `POST_NOTIFICATIONS` sebelum `NotificationManager.notify(...)` pada API 33+ (`TetherForegroundService`), serta pertahankan `lint { warning += "InvalidPackage" }` untuk Ktor Server CIO.
* **Tipografi:** `Inter` untuk UI; `JetBrains Mono` (tabular numerals) wajib untuk EXIF, nama file, progres upload, suhu/baterai, dan kapasitas MB/GB.
* **Aturan Mutlak QR Code:** Latar belakang (*quiet-zone*) QR Code di HP maupun External Display **selalu `#FFFFFF` murni** pada seluruh tema.
* **Token Warna Terkunci:**

| Token | 01 · Indoor (Default) | 02 · Outdoor (WCAG AAA) | 03 · Night (Pure OLED) |
| :--- | :--- | :--- | :--- |
| `bg/canvas` | `#18181B` | `#F5F5F2` | `#000000` |
| `bg/surface` | `#222226` | `#FFFFFF` | `#0F0D0D` |
| `bg/surface-subtle` | `#2C2C32` | `#E8E8E3` | `#1A1515` |
| `border/default` | `#35353D` | `#BDBDB5` | `#2B2121` |
| `text/primary` | `#F4F4F5` | `#09090B` | `#E6C9B8` |
| `text/secondary` | `#A1A1AA` | `#47474F` | `#9E7D70` |
| `accent/primary` | `#FF6B2B` | `#D9480F` | `#DC2626` |
| `status/success` | `#22C55E` | `#15803D` | `#16A34A` |
| `status/warning` | `#F59E0B` | `#B45309` | `#D97706` |
| `status/error` | `#EF4444` | `#B91C1C` | `#F87171` |
| `status/info` | `#38BDF8` | `#0369A1` | `#EA580C` |

---

## 5. Future Development Playbooks

### Playbook A: Menambah Fitur Baru
1. Tulis spesifikasi singkat & kontrak interface di `IMPLEMENTATION.md` terlebih dahulu.
2. Pastikan fitur tidak menambah *blocking I/O* pada *Main Thread* atau jalur *USB Capture*.
3. Tulis unit test / Mock test sebelum implementasi selesai.
4. Perbarui `ARCHITECTURE.md` jika menambah modul/layer baru.

### Playbook B: Migrasi Skema Room DB (Anti-Destructive)
* **Dilarang** memakai `fallbackToDestructiveMigration()` pada build rilis (bisa menghapus antrean foto fotografer saat acara).
* Naikkan `version` di `@Database`, ekspor skema JSON, tulis objek `Migration(old, new)` eksplisit, dan tambahkan `MigrationTestHelper` di unit test.

### Playbook C: Menambah Dukungan / Quirk Kamera Baru (Sony / Canon / Nikon / Fuji)
* Jangan mengubah loop inti `UsbPtpEngine` dengan `if/else` berantakan.
* Tambahkan vendor quirk (USB VID/PID, delay `ObjectAdded`, format kode PTP khusus) ke kelas `CameraVendorProfile` tersendiri + sertakan unit test mock packet.

### Playbook D: Mengubah UI / Screen Compose
* Wajib verifikasi kontras & tampilan di **ketiga tema** (Indoor, Outdoor, Night).
* Pastikan angka kapasitas storage dan 4 segmen warna (`Uploaded`, `Kept`, `Pending`, `Trash`) tetap sinkron dengan query Room.

### Roadmap Ekspansi Pasca-`v1.0.0-mvp`
* **Cloud Storage Adapter (Cloudflare R2 / S3-compatible):** Implementasikan adapter baru di bawah `core/upload/` mengikuti kontrak `DriveFileUploader` & `FifoUploadCoordinator` (tetap pertahankan `Semaphore(3)` FIFO, MD5 verification, dan `connectedDevice` FGS).
* **Multi-Brand Camera Quirks (Leica / Hasselblad / OM System / Panasonic):** Ikuti **Playbook C** melalui `CameraVendorProfile` + mock PTP packet test di `PtpEngineAndFilterTest`.
* **Bundled Font Assets & Physical Smoke:** Tambahkan file `.ttf` `Inter` & `JetBrains Mono` di `res/font/` pada fase polish jika dibutuhkan, dan eksekusi checklist lapangan `docs/HARDWARE_SMOKE_TEST.md` sebelum rilis Play Store / produksi.

---

## 6. Definition of Done (Docs, Trackers & Git Gate)
Suatu perubahan/task **BELUM SELESAI** sebelum seluruh poin berikut tuntas:
- [ ] Seluruh unit test & integration test terkait lolos (`./gradlew testDebugUnitTest`).
- [ ] Code review independen selesai; temuan & perbaikannya dicatat di `CHANGELOG.md`.
- [ ] Sinkronisasi dokumen bila ada perubahan:
  - `ARCHITECTURE.md` (perubahan struktur/kontrak/DB)
  - `IMPLEMENTATION.md` (perubahan alur fitur/state machine)
  - `SKILL.md` (jika ada aturan/invariant baru)
  - `docs/PROGRESS.md` (status task & commit hash)
  - `docs/STRUCTURE.md` (jika ada file ditambah/dipindah/dihapus)
  - `docs/TEST_TRACKER.md` (hasil test terbaru)
- [ ] Eksekusi Git:
  ```bash
  git add .
  git commit -m "<type>(<scope>): <ringkasan padat>"
  git push origin <active-branch>
