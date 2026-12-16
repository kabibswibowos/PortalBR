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
