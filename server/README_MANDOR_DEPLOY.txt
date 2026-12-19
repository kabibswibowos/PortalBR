PENERAPAN FITUR MANDOR / KOORDINATOR — FIREBASE

1. Pastikan Firebase Cloud Messaging aktif pada project Firebase yang sama dengan APK.
2. Buka terminal pada folder Employee-Android/server.
3. Jalankan:

   cd functions
   npm install
   cd ..
   firebase deploy --only functions

   Perintah tersebut menerapkan callable dan trigger baru sekaligus fungsi lama yang berada pada folder functions.

4. Tidak ada perubahan Firestore Rules untuk fitur Mandor ini. Data token perangkat, hasil verifikasi, dan riwayat penugasan hanya ditulis melalui Cloud Functions atau Desktop HR dengan Admin SDK.
5. Setelah Desktop HR diperbarui, HR buka tab Karyawan, pilih karyawan aktif, centang "Akun ini adalah Mandor / Koordinator", lalu simpan. Setelah itu pilih karyawan anak buah dan tetapkan Mandor langsungnya.
6. Mandor perlu login ke APK versi 1.4.0 setidaknya sekali dan mengizinkan notifikasi agar token FCM perangkatnya terdaftar.

CATATAN PENTING
- Push notification pengajuan dikirim ketika dokumen pengajuan berhasil dibuat oleh submitPermissionRequest. Notifikasi tidak berarti HR telah menyetujui pengajuan.
- Cuti muncul sebagai cuti berlaku pada daftar tim saat tanggal cuti berjalan dan statusnya sudah approved oleh HR.
- Lembur tetap dimulai/diakhiri melalui mekanisme absensi lembur karyawan yang sudah ada. Mandor mendapat notifikasi mulai/selesai dan wajib mengonfirmasi lembur yang selesai.
- Jika token FCM belum terdaftar, izin notifikasi ditolak, perangkat offline, atau layanan push tertunda, Mandor tetap dapat melihat status terbaru dengan membuka menu Anak Buah dan memuat ulang.
