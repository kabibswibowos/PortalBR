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
- Setelah selesai, status menjadi `pending` dan menunggu keputusan HRD di tab **Lembur** pada Desktop.
- HRD dapat menyetujui atau menolak. Persetujuan dilakukan melalui Firebase Admin SDK di aplikasi Desktop.
- Terapkan ulang `server/firestore.rules` di Firebase Console agar izin membuat dan menyelesaikan sesi lembur aktif.


## Pembaruan Smart Attendance v1.2.0
- Form izin tidak masuk memakai pengisian nama otomatis, tanggal mulai–sampai melalui kalender, dan alasan; tanpa foto/lampiran.
- Form izin terlambat berada di atas form tidak masuk, mengisi identitas otomatis, meminta alasan, jam mulai izin (HH:MM), dan foto dari kamera atau galeri.
- Aturan UI absensi masuk: 07.55 ke bawah normal; 07.56–07.59 peringatan ringan; 08.00–08.05 peringatan terlambat; 08.06–08.30 dinonaktifkan; mulai 08.31 hanya jika izin terlambat hari itu disetujui HRD dan waktu yang disetujui telah tercapai.
- Waktu transaksi absensi tetap menggunakan `FieldValue.serverTimestamp()` dari Firestore. Pemeriksaan rentang jam di antarmuka Android masih memakai jam perangkat; untuk penegakan anti-manipulasi penuh, aturan waktu perlu dipindahkan ke Cloud Function/server sebelum produksi.
- Foto izin terlambat disimpan privat di Supabase Storage pada folder `late_permissions/`; Firestore hanya menyimpan path foto.
