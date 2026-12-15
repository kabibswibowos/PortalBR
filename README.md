# Absensi Belgindo — Android (karyawan) + Desktop (HRD)

```
android/   Proyek Android Studio (Kotlin + Jetpack Compose), package com.belgindorayaabsen
desktop/   Aplikasi HRD Windows/Linux/Mac (Python + CustomTkinter)
server/    firestore.rules + supabase_setup.sql
```

## Langkah setup (urut)

### 1. Firebase (database + API)
1. Firebase Console → proyek `absensi-cc4d3` → **Build → Firestore Database → Create** (mode production, region terdekat).
2. Tab **Rules** → tempel isi `server/firestore.rules` → Publish.
3. **Authentication → Sign-in method → Google → Enable.**
4. **Project settings → Your apps → com.belgindorayaabsen → Add fingerprint (SHA-1).**
   Ambil SHA-1 debug: Android Studio → Gradle → `app > Tasks > android > signingReport`.
   (Saat ini `google-services.json` Anda `oauth_client: []` = login Google BELUM akan jalan sampai SHA-1 ditambahkan.)
5. **Unduh ulang `google-services.json`**, timpa `android/app/google-services.json`.
6. Di Authentication → Google → *Web SDK configuration* salin **Web client ID**, tempel ke
   `Config.WEB_CLIENT_ID` (`android/app/src/main/java/com/belgindorayaabsen/Config.kt`).
7. **Project settings → Service accounts → Generate new private key** → simpan sebagai
   `desktop/serviceAccount.json` (hanya di komputer HRD, jangan dibagikan).

### 2. Supabase (foto)
1. SQL Editor → jalankan `server/supabase_setup.sql` (membuat bucket privat `absensi` + izin: HP hanya boleh upload).
2. **Settings → API Keys → Secret key** (`sb_secret_...`) → isi `desktop/config.json`
   (salin dari `config.example.json`). **Jangan** taruh secret key di Android dan jangan kirim di chat.

### 3. Build
- Android: buka folder `android/` di Android Studio → Sync → Run / Build APK.
  (Versi AGP/Kotlin di `build.gradle.kts` bisa diminta naik oleh Android Studio; terima saja.)
- Desktop: `cd desktop && pip install -r requirements.txt && python hrd_app.py`
  EXE Windows: jalankan `build_exe.bat`.

### 4. Uji dengan Kabib Wibowo
1. HP: daftar dengan akun Google → isi formulir → daftarkan wajah (kedip/toleh/senyum lalu tahan lurus).
2. Desktop → tab **Karyawan** → pilih Kabib → Jabatan `IT Support`, 08:00–16:00 → Simpan (status otomatis *active*).
3. HP: tekan **Periksa lagi** → absen masuk di dalam radius 100 m dari -7.050674, 110.632633.
   Pengaturan kantor (lat/lng/radius/ambang) ada di desktop → tab **Pengaturan**
   (nilai awal dibuat otomatis sesuai data Anda).

## Cara kerja ringkas
- **Wajah**: ML Kit (kedip/toleh/senyum acak = liveness aktif) → MobileFaceNet (vektor 192-dim, 3 sampel saat daftar,
  dicocokkan dengan cosine similarity) → model anti-spoofing berbasis **tekstur** (foto cetak / layar HP).
- **Gelap/silau/terlalu jauh** → aplikasi menolak dan meminta "cari tempat lebih terang", dekatkan, dst.
- **USB debugging, root, fake GPS** dicek otomatis tiap 3 detik + saat dibuka; jika aktif muncul layar pemblokiran.
- **Waktu** memakai jam server Firestore (jam HP hanya dicatat; selisih >2 menit ditandai di desktop).
- **Terlambat**: masuk lewat menit 08:00 → peringatan saja; denda dibahas HRD.
- **Pengingat**: dua checkbox di Beranda (masuk jam mulai, pulang jam selesai); tidak muncul bila sudah absen. Hari kerja: Senin–Sabtu (`Config.WORK_DAYS`).
- **Foto**: absen → Supabase `attendance/YYYY-MM/`, master → `master/` (tidak dihapus). Desktop menghapus foto bulan sebelumnya
  tiap tanggal ≥10 (otomatis saat desktop dibuka, sekali per bulan). Riwayat di Firestore tetap selamanya.
- **Satu akun satu HP**: terikat saat daftar; HRD bisa "Reset perangkat" di desktop.

## Catatan jujur
- Kode ini **belum saya compile/jalankan di Android** (lingkungan saya tidak punya Android SDK). Logika desktop sudah lolos tes unit
  (`pytest desktop/test_logic.py`) dan compile Python. Kemungkinan ada koreksi kecil saat build pertama.
- Ambang wajah (0.65) dan spoof (0.20) adalah nilai awal; **kalibrasi** dengan beberapa karyawan di lokasi nyata, lalu ubah di tab Pengaturan.
- Tidak ada liveness yang 100% kebal; percobaan gagal & absen mencurigakan tampil di desktop untuk ditinjau.
- Data wajah = data biometrik. Ada checkbox persetujuan saat daftar; sesuaikan dengan kebijakan privasi perusahaan (UU PDP).
- Penghapusan otomatis tanggal 10 butuh aplikasi desktop dibuka minimal sekali setelah tanggal 10.
- Kunci Supabase publishable di APK hanya bisa upload (bukan baca/hapus), tapi siapa pun yang membongkar APK bisa mengunggah file sampah. Untuk produksi, pertimbangkan Supabase Third-party Auth (Firebase).

## Build APK lewat GitHub Actions (tanpa Android Studio)
1. Buat repositori **Private** di GitHub, unggah isi folder `absensi/` (jangan unggah `config.json` / `serviceAccount.json`).
   Folder tersembunyi `.github` kadang terlewat saat drag-and-drop: bila tab **Actions** kosong, buat dua file workflow lewat
   *Add file → Create new file* dengan path `.github/workflows/buat-keystore.yml` dan `.github/workflows/build-apk.yml`.
2. Settings → Secrets and variables → Actions → New repository secret: `KEYSTORE_PASSWORD` (isi sandi bebas, min. 6 karakter).
3. Actions → **1 - Buat keystore** → Run workflow. Buka hasilnya: catat **SHA1** di ringkasan, unduh artifact `keystore-rahasia`.
4. Buat secret `KEYSTORE_BASE64` berisi seluruh isi `keystore.b64.txt` dari artifact tadi.
5. Firebase: tambahkan SHA1 itu, unduh ulang `google-services.json`, ganti `android/app/google-services.json` di repo; isi Web client ID di `Config.kt`.
6. Actions → **2 - Build APK** → Run workflow → unduh artifact `absensi-apk` → pasang di HP.
Jangan jalankan langkah 3 lagi (kunci baru = SHA1 berubah = login Google gagal). Simpan keystore baik-baik.
