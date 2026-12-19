# Belgindo Attend 1.3.2

- Memindahkan akses absensi ke ikon ketiga (tengah) pada menu navigasi bawah lima item: Beranda, Riwayat, ABSEN, Pengajuan, Profil.
- Menghapus tombol absensi besar dari konten halaman Beranda; alur masuk/pulang tetap memanggil fungsi absensi yang sama.
- Jika respons server setelah pengiriman absensi gagal/ambigu, aplikasi memeriksa dokumen absensi hari ini langsung dari Firestore SERVER terlebih dahulu.
- Jika catatan sudah ada, waktu tersimpan ditampilkan dan riwayat diperbarui sehingga pengguna tidak diarahkan mengirim ulang.
- Jika belum tersimpan, kode error dan pesan dari Cloud Functions ditampilkan agar penyebab seperti GPS, radius kantor, perangkat, jadwal, atau verifikasi wajah dapat diketahui.
- Tidak mengubah batas GPS, radius kantor, ambang wajah, payload, callable `submitAttendance`, konfigurasi Firebase, Firestore Rules, Supabase, atau backend.
- Fitur rekrutmen, konfirmasi interview, profil, ID karyawan, dan QR tetap dipertahankan.

### Perbaikan verifikasi wajah dan pesan kamera
- Membuat deteksi wajah lebih toleran terhadap wajah yang tampak lebih kecil di kamera; helm terbuka tidak menjadi alasan untuk meminta pengguna melepas helm selama fitur wajah utama tetap terlihat.
- Menyederhanakan pesan kegagalan pengambilan gambar menjadi "Pengambilan gambar gagal, wajah kurang jelas.".
- Menyederhanakan pesan pencahayaan menjadi "Cahaya terlalu gelap, coba pindah ke tempat yang lebih terang.".
- Menampilkan pesan kegagalan kamera dan anti-spoof sebagai snackbar mengambang tanpa menampilkan nilai skor atau ambang.
- Tetap mempertahankan pemeriksaan liveness, pencocokan wajah, anti-spoof, dan alur unggah foto setelah verifikasi lolos.
- Memperbaiki cakupan variabel karyawan pada blok penanganan error `onCaptured` agar tidak lagi merujuk variabel lokal dari dalam blok `try`.

### Perbaikan lanjutan
- Pembacaan profil karyawan tetap mengutamakan Firestore server, lalu memakai dokumen cache lokal jika server tidak dapat dijangkau.
- Kegagalan membaca data Firestore tidak lagi diarahkan ke layar Login; sesi Firebase yang masih aktif dipertahankan dan pesan pembaruan data ditampilkan.
- Snackbar kegagalan pengambilan/verifikasi wajah diposisikan di tengah layar.
