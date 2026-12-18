PENERAPAN BACKEND ABSENSI KARYAWAN (WAJIB SEBELUM APK DIPAKAI)

Perubahan utama:
- Android tidak lagi menulis attendance langsung ke Firestore.
- Android tidak lagi mengunggah foto attendance memakai publishable key.
- Cloud Functions cleanupUnreferencedPhoto dan submitAttendance menangani pembersihan foto pendaftaran yang tidak direferensikan serta absensi. Perangkat kosong diikat atomik dalam transaksi absensi yang berhasil.
- submitAttendance memeriksa akun aktif, perangkat, koordinat, akurasi GPS,
  radius kantor, ambang skor wajah/liveness, waktu server WIB, izin terlambat, dan absensi ganda.
- Foto attendance diunggah oleh Cloud Function memakai Supabase service-role key yang disimpan
  sebagai Secret. Jika transaksi Firestore gagal, Function mencoba menghapus foto sementara.
- Firestore Rules menolak semua create/update/delete attendance dari klien.
- Penolakan verifikasi wajah tetap hanya ditampilkan di aplikasi; tidak mengirim foto dan tidak
  membuat dokumen attempts/riwayat percobaan.

A. Siapkan Firebase Cloud Functions
1. Pastikan project Firebase absensi-cc4d3 memakai paket Blaze (Cloud Functions memerlukan billing).
2. Instal Node.js 22 dan Firebase CLI pada komputer Anda.
3. Buka terminal pada folder Android/server.
4. Jalankan: npm --prefix functions install
5. Simpan Supabase Project URL dan SERVICE ROLE KEY sebagai Secret Functions:
   firebase functions:secrets:set SUPABASE_URL
   Masukkan: https://hxklalphvqoogynlsgks.supabase.co
   firebase functions:secrets:set SUPABASE_SERVICE_ROLE_KEY
   Masukkan service_role/secret key dari Supabase Dashboard > Project Settings > API.
   JANGAN masukkan service_role key ke Android, GitHub, atau file source.
6. Deploy seluruh Cloud Functions (termasuk cleanupUnreferencedPhoto):
   firebase deploy --only functions

B. Terapkan Firestore Rules
1. Firebase Console > Firestore Database > Rules.
2. Ganti dengan isi file firestore.rules dari paket ini.
3. Klik Publish.
   Penting: setelah aturan ini diterapkan, versi APK lama yang masih menulis attendance langsung
   akan ditolak. Deploy backend dan pasang APK baru sebagai satu rangkaian pembaruan.

C. Terapkan Supabase Storage policy
1. Supabase Dashboard > SQL Editor.
2. Jalankan seluruh isi supabase_setup.sql dari paket ini.
3. Pastikan bucket absensi tetap PRIVATE.
4. Pastikan tidak ada policy lain yang memberi role anon/authenticated hak INSERT ke folder
   attendance/. Foto absensi sekarang hanya boleh diunggah backend dengan service-role key.

D. Build APK
- Buka Android/android di Android Studio atau gunakan GitHub Actions.
- Dependency Firebase Functions sudah ditambahkan.
- Pastikan aplikasi dapat login ke Firebase project absensi-cc4d3.
- Jangan membangun/mendistribusikan APK baru sebelum Function, Rules, dan SQL di atas diterapkan.

Catatan keamanan dan batasan yang perlu diketahui:
- Backend menghitung ulang jarak dari koordinat yang dikirim Android, tetapi koordinat GPS dan
  skor face/liveness masih berasal dari perangkat. Cloud Function tidak menjalankan ulang model
  wajah di server. Klien yang dimodifikasi masih dapat memalsukan nilai tersebut. Untuk tingkat
  anti-tamper lebih kuat, aktifkan Firebase App Check dengan Play Integrity dan rencanakan validasi
  biometrik di lingkungan server/attested device sebelum menganggap skor klien sebagai bukti kuat.
- Device ID Android juga bukan identitas perangkat yang tidak dapat dipalsukan.
- Bila proses server terputus mendadak setelah upload foto tetapi sebelum transaksi Firestore,
  Function membersihkan foto pada kegagalan yang tertangkap. Gangguan proses yang mematikan
  instance secara paksa pada celah tersebut masih dapat meninggalkan foto yatim; perlu audit
  retensi berkala di Supabase.
- Kebijakan jam masuk mengikuti aturan aplikasi sebelumnya: 08.06–08.30 ditolak; mulai 08.31
  harus memiliki izin terlambat HR yang disetujui dan waktu yang diizinkan sudah tercapai.
- Waktu absensi resmi dan tanggal dokumen ditentukan server dalam zona Asia/Jakarta.
- Foto KTP/master memakai nama unik. Jika penulisan profil Firestore gagal, Android meminta cleanupUnreferencedPhoto; Function hanya menghapus file jika tidak sedang direferensikan oleh dokumen employees.
- requestId deterministik per karyawan/jenis/tanggal dipakai untuk mengembalikan hasil yang sama ketika callable diulang setelah respons jaringan hilang. Foto duplikat yang terlanjur diunggah pada race akan dibersihkan.

JANGAN hapus/menimpa data Firestore lama. Function memakai ID dokumen attendance yang sama:
{uid}_{YYYYMMDD}; struktur checkIn/checkOut tetap dipertahankan agar riwayat HR tetap kompatibel.


FITUR ID KARYAWAN v1.3.0
- Cloud Function createEmployeeId dideploy dari proyek HR Portal (folder HR-Portal-BR/functions), bukan dari folder fungsi aplikasi karyawan.
- Hanya akun hr_admins/{uid} dengan active=true yang dapat membuat ID.
- ID memakai dua huruf pertama jabatan setelah karakter non-huruf diabaikan, lalu enam digit acak.
- Registry employee_ids tidak boleh dapat ditulis/dibaca langsung oleh klien.
- HR Android dan HR Desktop menggunakan registry employee_ids yang sama.
