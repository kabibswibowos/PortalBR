BACKEND TERPADU HR PORTAL BR + ABSENSI KARYAWAN

Paket ini memuat satu sumber Cloud Functions terpadu untuk tiga aplikasi:
- APK Karyawan
- APK HR
- HR Desktop

Fitur yang ditangani backend:
- cleanupUnreferencedPhoto dan submitAttendance (alur absensi yang sudah ada)
- respondToInterview (konfirmasi hadir / tidak dapat hadir oleh pelamar)
- scheduleInterview (HR menerima dan menjadwalkan interview, termasuk jadwal ulang)
- openFaceEnrollment (hanya setelah pelamar menyatakan hadir dan waktu interview telah tiba)
- rejectApplicant (menghapus dokumen pendaftaran dan foto KTP/wajah dari Storage; tidak membuat tombstone)
- activateApplicant (hanya setelah wajah terdaftar; HR menetapkan jabatan dan jam kerja)
- createEmployeeId (ID unik BR + dua huruf jabatan + enam digit acak)
- resetEmployeeFace, purgeOldPhotos, runPhotoPurgeNow

PENTING — TIDAK ADA KONFIGURASI EMAIL BARU
Email interview belum diaktifkan. Aplikasi karyawan menampilkan jadwal yang dibuat HR dan pelamar mengonfirmasi melalui tombol di aplikasi. HR tetap dapat memakai cara pemberitahuan manual yang sudah tersedia.

PENERAPAN BACKEND
1. Secret SUPABASE_URL dan SUPABASE_SERVICE_ROLE_KEY sudah merupakan secret yang dipakai backend absensi versi sebelumnya. Tidak ada secret email atau konfigurasi baru yang diperlukan.
2. Dari folder Android/server jalankan:
   npm --prefix functions install
   firebase deploy --only functions
3. Backend ini menggunakan project Firebase yang sudah ditautkan pada .firebaserc.
4. Jangan deploy folder functions di dalam paket HR secara terpisah. Sumber terpadu yang resmi untuk deployment adalah Android/server/functions/index.js agar tidak ada nama Cloud Function yang ganda.

ALUR REKRUTMEN
1. Pelamar mengirim formulir; status pending.
2. HR menerima dan mengisi jadwal/lokasi interview; status invited.
3. Pelamar memilih Saya akan hadir atau Tidak dapat hadir. Jika tidak dapat hadir, HR dapat menjadwalkan ulang.
4. HR hanya dapat membuka pendaftaran wajah jika pelamar mengonfirmasi hadir dan waktu interview telah tiba menurut waktu server.
5. Pendaftaran wajah berhasil mengubah status menjadi face_ready.
6. HR menetapkan jabatan, area kerja, jam masuk, dan jam pulang, lalu mengaktifkan akun.
7. Setelah aktif, HR dapat membuat ID karyawan melalui fungsi createEmployeeId.
8. Jika HR menolak saat status pending, foto KTP/wajah dan dokumen employees/{uid} dihapus. Tidak ada data pribadi atau tombstone penolakan yang disimpan; pelamar dapat mendaftar ulang memakai akun Google yang sama.

Waktu interview disimpan sebagai Firestore Timestamp. APK HR dan Desktop menampilkan/menginput waktu lokal WIB (Asia/Jakarta); pemeriksaan pembukaan pendaftaran wajah dilakukan kembali oleh Cloud Functions memakai waktu server.

CATATAN BUILD
- Sumber Android berada di folder Android/android.
- APK tidak dibangun dalam sesi revisi ini. Build perlu dijalankan melalui Android Studio atau GitHub Actions setelah backend dideploy.
- Firestore Rules dan Supabase SQL lama tidak diubah oleh revisi ini. Face enrollment tetap mengikuti aturan yang sudah ada: HR membuka faceEnrollmentUntil, lalu aplikasi pelamar mengirim data wajah.


PEMBARUAN 1.3.3 - PENGAJUAN IZIN
--------------------------------
Sebelum APK karyawan 1.3.3 dipasang, deploy callable dan Firestore Rules:

  firebase deploy --only functions:submitPermissionRequest,firestore:rules

Pengajuan tidak masuk/cuti dan datang terlambat sekarang dibuat melalui callable
submitPermissionRequest. Callable menggunakan transaksi dan dokumen pengunci
permission_request_locks agar satu karyawan tidak dapat memiliki lebih dari satu
pengajuan aktif pada tanggal yang sama sebelum HR menyetujui/menolak pengajuan.
Rules menolak pembuatan dokumen pengajuan langsung dari APK lama/baru.
