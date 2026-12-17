# FrameRelay — Physical Hardware Smoke Test Guide

Panduan uji lapangan (*field-ready*) sebelum deployment produksi. Eksekusi berurutan pada perangkat fisik Android 14/15 + kamera asli.

---

## 1. Hardware Prerequisites

| Komponen | Spesifikasi Minimum / Rekomendasi | Catatan Lapangan |
| :--- | :--- | :--- |
| **Android Host** | Android 14 / 15 (API 34–35), USB-C OTG Host | Battery ≥ 50%, *Disable Battery Optimization* untuk FrameRelay |
| **Kabel / Hub** | Kabel USB-C to USB-C Data (10 Gbps) **atau** USB-C PD Hub (Power Delivery + Data) | Wajib kabel data (bukan charging-only); PD Hub wajib untuk sesi > 1 jam |
| **Kamera** | Sony Alpha / Canon EOS / Nikon Z/DSLR / Fujifilm X/GFX | Set **RAW + JPG** di kamera untuk uji filter JPG-only |
| **Display Utama** | iPad / Tablet / Laptop / Smart TV (Browser modern, 1 Wi-Fi / Hotspot LAN) | Akses `http://<ip>:8080` (tanpa internet tetap jalan) |
| **Display Backup** | Adaptor USB-C to HDMI + Monitor/TV HDMI | Jalur fallback *DisplayManager* `Presentation` jika Wi-Fi venue penuh |
| **Jaringan** | 4G/5G stabil + akun Google Drive (`drive.file`) | Siapkan mode Airplane untuk uji Offline Tether |

---

## 2. Camera Settings per Brand (MSC → MTP / PC Remote + RAW + JPG)

| Brand | USB Mode Wajib (Matikan MSC / Mass Storage) | Image Quality | Catatan Penting |
| :--- | :--- | :--- | :--- |
| **Sony Alpha** (A7IV / A7RV / A9 / FX3) | `Setup` → `USB` → `USB Connection Mode` → **PC Remote** (atau **MTP**) | `RAW + JPEG` (Fine/Std) | Set `USB LUN Setting` = `Single`; matikan `Ctrl w/ Smartphone` |
| **Canon EOS** (R5 / R6 II / R8 / 5D) | `Wrench` → `USB connection app` → **Photo Import/Remote Control** (PTP/MTP) | `RAW + L JPG` | Nonaktifkan kunci Wi-Fi/Bluetooth *Auto Transfer* agar PTP tidak bentrok |
| **Nikon Z / DSLR** (Z6 II / Z8 / D850) | `Setup Menu` → `USB` → **MTP/PTP** (bukan Mass Storage) | `NEF (RAW) + JPEG Fine` | Jika USB-C PD aktif, pastikan `USB Power Delivery` tidak memutus data |
| **Fujifilm X / GFX** (X-T5 / X-H2 / GFX100) | `Connection Setting` → `USB Mode` → **USB Tether Shooting Auto** (atau **MTP**) | `FINE + RAW` | Pastikan `Save Data Setup` tetap simpan salinan di SD Card kamera |

---

## 3. 6-Scenario Physical Pass/Fail Checklist Matrix

| # | Skenario Uji | Prosedur Eksekusi Fisik | Kriteria PASS (Wajib Terpenuhi) | Status (`PASS` / `FAIL`) | Catatan / Bug ID |
| :-: | :--- | :--- | :--- | :-: | :--- |
| **1** | **Preflight, USB Wrong Mode (MSC→MTP) & Hot-Plug** | 1. Set kamera ke **Mass Storage (MSC)**, colok USB-C ke HP.<br>2. Cek Screen `#1 Login` & `#2 Dashboard`.<br>3. Ubah kamera ke **MTP / PC Remote**, cabut-colok ulang.<br>4. Saat sesi aktif, cabut paksa kabel USB lalu pasang lagi. | • Saat MSC: banner `WrongUsbMode` tampil dengan hint brand kamera (zero crash).<br>• Saat MTP/PC Remote: dialog izin USB muncul → status `USB READY` + nama kamera.<br>• Cabut-colok paksa: capture loop berhenti bersih & tersambung lagi tanpa restart app. | `[ ] PASS`<br>`[ ] FAIL` | |
| **2** | **Burst 30–50 RAW+JPG + Non-Blocking Filmstrip** | 1. Set kamera **RAW + JPG**, mode **Auto All**.<br>2. Tembak burst **30–50 foto** berturut-turut.<br>3. Saat burst masuk, buka `#3 Live Preview`, matikan **Auto-Advance**, buka **Quick Edit** (`.xmp` / `.cube` / Crop 4:5) pada foto #1. | • **0 file RAW** (`.ARW`/`.CR3`/`.NEF`/`.RAF`) ditransfer atau muncul di app.<br>• Queue FIFO aktif maksimal **3 slot paralel** (stabil, zero OOM/ANR).<br>• Foto baru masuk ke Filmstrip & `Unreviewed` badge naik tanpa membajak layar editor.<br>• File JPG asli tidak termutasi; export hasil edit terunggah ke Drive. | `[ ] PASS`<br>`[ ] FAIL` | |
| **3** | **External Display Wi-Fi (`:8080`) & HDMI Backup** | 1. Nyalakan External Display di `#2 Dashboard`, buka `http://<ip>:8080` di iPad/Laptop.<br>2. Jepret 1 foto → ukur tampilan 65% foto / 35% panel QR `#FFFFFF`.<br>3. Scan QR dari jarak **2 meter** di ruang gelap (darkroom).<br>4. Matikan & nyalakan Wi-Fi klien.<br>5. Uji colok USB-C to HDMI monitor. | • Foto muncul instan (< 1 dtk) dengan badge `Generating QR...` lalu otomatis jadi QR SVG `#FFFFFF`/`#09090B`.<br>• QR terbaca kamera HP klien dari jarak **2 meter** di ruang gelap & membuka link Drive.<br>• Setelah Wi-Fi klien pulih, browser auto-reconnect dalam **~3 detik** tanpa reload manual.<br>• HDMI `Presentation` menampilkan foto + QR quiet-zone `#FFFFFF` bersih. | `[ ] PASS`<br>`[ ] FAIL` | |
| **4** | **Offline Tether Mode (Zero-Internet)** | 1. Aktifkan **Airplane Mode** (Wi-Fi LAN tetap hidup untuk display lokal / atau mati total).<br>2. Masuk via tombol **Offline Tether Mode** di `#1 Login` (tanpa Google Login).<br>3. Jepret 5 foto → cek `#3 Live Preview` & External Display. | • Capture USB-C + Preview + Quick Edit berjalan 100% mulus tanpa error login.<br>• Panel QR di `#3 Live Preview` & External Display **tersembunyi bersih** (`HIDDEN_OFFLINE`), zero error popup.<br>• Banner recovery offline informatif & tombol `Upload Now` menolak aman tanpa crash. | `[ ] PASS`<br>`[ ] FAIL` | |
| **5** | **Cache, Select-by-Date, Safety Lock & Trash** | 1. Pastikan ≥ 10 foto hari ini sudah `UPLOADED` + 1 foto `PENDING`.<br>2. Di `#4 Gallery`, **Keep/Pin 3 foto**.<br>3. Tap **1-tap `Pilih Tanggal`** → tap **Hapus Lokal**.<br>4. Cek 4-segment storage bar + ruang bebas MB.<br>5. Buka foto `THUMB_ONLY` & scan QR-nya.<br>6. Pindah 2 foto ke **Sampah** → **Pulihkan 1** → **Kosongkan Sampah**.<br>7. Cek Google Drive web. | • Ruang lokal berkurang nyata (MB freed terlihat di bar 4-segmen).<br>• **3 foto Pinned + 1 foto Pending tetap aman** (`KEPT_PINNED` / `LOCAL_FULL`).<br>• Foto `THUMB_ONLY` tetap tampil thumbnail di Galeri & QR Drive tetap valid/scannable.<br>• Restore & Empty Trash sukses bersih.<br>• **0 file terhapus di Google Drive** (semua foto cloud utuh 100%). | `[ ] PASS`<br>`[ ] FAIL` | |
| **6** | **Long-Session Endurance (15–30+ Menit)** | 1. Pasang PD Hub (atau baterai HP), aktifkan tethering + upload.<br>2. Kunci layar HP (*screen-off* / masuk saku) selama **15–30 menit**.<br>3. Jepret berkala setiap 1–2 menit.<br>4. Pantau `FrameRelayStatusBar` (Battery `%` & thermal `°C`) + notifikasi FGS. | • Foreground Service `connectedDevice` tetap hidup saat *screen-off* (tidak di-kill OS Android 15, tanpa batas kuota `dataSync`).<br>• Foto saat layar mati tetap terekam & terunggah otomatis ke Drive.<br>• Suhu baterai stabil (< 43°C), konsumsi baterai wajar, zero memory leak / crash. | `[ ] PASS`<br>`[ ] FAIL` | |

---

## 4. Sign-Off Record

| Field | Nilai |
| :--- | :--- |
| **Build / Commit SHA** | `______________________________` |
| **Android Device & OS** | `______________________________` |
| **Camera Body & Firmware** | `______________________________` |
| **Tester & Tanggal** | `______________________________` |
| **Keputusan Rilis** | `[ ] GO (Semua 6/6 PASS)` / `[ ] NO-GO (Ada FAIL)` |
