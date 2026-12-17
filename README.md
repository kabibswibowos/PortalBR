# Absensi Belgindo — APK-A (Android)

Paket ini hanya berisi source aplikasi Android karyawan APK-A. Aplikasi Desktop HRD dan APK-B tidak disertakan.

## Struktur

- `android/` — proyek Android Studio (Kotlin + Jetpack Compose).
- `server/` — aturan Firestore dan SQL setup Supabase yang digunakan oleh APK-A.
- `.github/workflows/` — workflow GitHub Actions untuk build APK.

## Build Android

1. Buka folder `android/` di Android Studio.
2. Pastikan `google-services.json` berada di `android/app/`.
3. Sinkronkan Gradle.
4. Jalankan aplikasi atau pilih **Build > Build APK(s)**.

Alternatif melalui GitHub Actions tersedia di `.github/workflows/`.

## Tampilan verifikasi wajah

Layar pengambilan wajah menggunakan preview kamera depan di dalam halaman aplikasi, dengan bingkai wajah melingkar, instruksi liveness berukuran besar, dan status proses yang mudah dibaca. Mesin analisis wajah, tantangan liveness, pengambilan sampel, dan alur hasil tetap menggunakan `FaceEngine` serta `LivenessAnalyzer` yang sudah ada.

## Backend

Konfigurasi Firebase dan Supabase APK-A tetap berada pada source yang sudah ada. Jangan menambahkan Supabase secret/service-role key atau Firebase service-account private key ke aplikasi Android.

## Catatan pengujian

Perubahan UI ini belum dikompilasi atau diuji pada perangkat Android dalam lingkungan penyuntingan ini. Lakukan Gradle Sync dan Build APK di Android Studio, lalu uji kamera depan, seluruh instruksi liveness (kedip, angguk, senyum/toleh sesuai tantangan), pembatalan, dan hasil pendaftaran/absensi pada perangkat nyata.

## Perubahan fitur

- Foto verifikasi yang ditolak tidak lagi diunggah ke Supabase; metadata percobaan tetap dicatat di Firestore (`attempts`).
- Karyawan dapat mengirim pengajuan tidak masuk dengan alasan dan lampiran surat dokter (gambar/PDF) atau mengambil foto langsung dari kamera. Lampiran disimpan di `absences/YYYY-MM/` dan pengajuan di koleksi Firestore `absences`.
- Dashboard karyawan menampilkan riwayat absensi dan pengajuan tidak masuk.
- Firestore Rules perlu diperbarui menggunakan `server/firestore.rules`; kebijakan Storage perlu diperbarui menggunakan `server/supabase_setup.sql`.

Catatan: source Android pada arsip ini tidak menyertakan file konfigurasi/build Gradle, sehingga APK belum dapat dikompilasi dari arsip ini secara mandiri.


## Fitur lembur
- Karyawan menekan **Mulai Lembur**, mengisi alasan, lalu menekan **Selesai Lembur** setelah pekerjaan berakhir.
- Waktu mulai dan selesai menggunakan server timestamp Firestore.
- Setelah selesai, status menjadi `completed`; persetujuan HRD tidak diperlukan. Desktop memantau perubahan dan menampilkan notifikasi saat lembur dimulai atau selesai.
- Terapkan ulang `server/firestore.rules` di Firebase Console agar izin transaksi mulai/selesai sesuai status baru.


## Pembaruan Smart Attendance v1.2.1
- Satu tombol **Pengajuan Izin** membuka formulir terpadu dengan tanggal otomatis hari ini dan kalender untuk mengubah tanggal.
- Kategori **Datang Terlambat** menampilkan waktu `HH:MM` dan alasan; pengajuan diperiksa HRD.
- Kategori **Tidak Masuk** dan **Cuti** menampilkan tanggal mulai–sampai, alasan, serta foto wajib dari kamera atau galeri.
- Aturan UI absensi masuk: 07.55 ke bawah normal; 07.56–07.59 peringatan ringan; 08.00–08.05 peringatan terlambat; 08.06–08.30 dinonaktifkan; mulai 08.31 hanya jika izin terlambat hari itu disetujui HRD dan waktu yang disetujui telah tercapai.
- Waktu transaksi absensi tetap menggunakan `FieldValue.serverTimestamp()` dari Firestore. Pemeriksaan rentang jam di antarmuka Android masih memakai jam perangkat; untuk penegakan anti-manipulasi penuh, aturan waktu perlu dipindahkan ke Cloud Function/server sebelum produksi.
- Foto Tidak Masuk/Cuti disimpan privat di Supabase Storage pada folder `absences/`; Firestore hanya menyimpan path foto. Pengajuan datang terlambat tidak memerlukan foto.


## Pendaftaran KTP dan OCR
- Setelah login Google, formulir pendaftaran menyediakan unggah foto KTP sisi depan.
- OCR berjalan di perangkat memakai Google ML Kit Text Recognition Latin; hasil NIK, nama, tempat/tanggal lahir, jenis kelamin, alamat, RT/RW, kelurahan/desa, kecamatan, kabupaten/kota, provinsi, golongan darah, agama, status perkawinan, pekerjaan, kewarganegaraan, dan masa berlaku diisikan sebagai bantuan.
- Semua kolom tetap dapat diperiksa dan diedit karyawan sebelum mengirim pendaftaran. OCR yang tidak terbaca tidak otomatis mengisi nilai palsu; pengguna dapat mengisi manual.
- Foto KTP diunggah ke bucket privat Supabase pada `identity/{uid}.jpg`; path dan hasil formulir disimpan pada dokumen `employees/{uid}`. Desktop HRD menggunakan service key dari konfigurasi lokal untuk melihat foto KTP.
- Jalankan ulang `server/supabase_setup.sql` agar kebijakan insert mengizinkan folder `identity/`. Pastikan bucket `absensi` tetap PRIVATE dan jangan pernah memasukkan service-role key ke APK.
- Karena arsip ini tidak menyertakan konfigurasi Gradle, tambahkan dependency berikut pada `android/app/build.gradle` (atau file Gradle modul yang digunakan) sebelum build:
  `implementation("com.google.mlkit:text-recognition:16.0.1")`
- OCR bukan verifikasi keaslian dokumen. HRD tetap perlu memeriksa data identitas dan foto dokumen secara manual.


## Konfigurasi Gradle dan OCR KTP

Arsip pembaruan ini sudah digabung dengan konfigurasi Gradle yang dikirim terpisah:
- `build.gradle.kts`
- `settings.gradle.kts`
- `gradle.properties`
- `app/build.gradle.kts`

Dependency ML Kit Text Recognition sudah ditambahkan ke `app/build.gradle.kts`:
`com.google.mlkit:text-recognition:16.0.1`

Saat menyalin ke repository GitHub, salin isi folder `ProyekAbsensi/Android/android/` ke folder `android/` di repository (pertahankan file `gradlew`, `gradlew.bat`, dan folder `gradle/wrapper/` yang sudah ada di repository). Jangan menimpa wrapper yang sudah berfungsi.
