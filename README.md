# Source Android — Belgindo Attend

Buka `android/` di Android Studio. Source Kotlin, resource, dan model `FaceAntiSpoofing.tflite`/`MobileFaceNet.tflite` berada di project tersebut. `google-services.json` tersedia di `android/app/`.

Gradle Wrapper tidak ada di source GitHub pemilik dan tidak wajib bila memakai Gradle terpasang yang kompatibel. Konfigurasi menggunakan Android Gradle Plugin 8.13; sinkronkan project di Android Studio atau jalankan `gradle assembleDebug` dari folder `android/` setelah SDK Android tersedia.

Terapkan `server/firestore.rules` ke Firebase sebelum menguji flow terbaru. Jalur awal: formulir + KTP, undangan interview, pendaftaran wajah setelah HR membuka gate dua jam, lalu aktivasi HR. Credential service-account dan Supabase secret tidak boleh berada di Android source. Panduan lengkap ada di `../README.md`.
