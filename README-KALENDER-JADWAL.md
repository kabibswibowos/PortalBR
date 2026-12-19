# Kalender Indonesia & Jadwal Kerja Karyawan

APK membaca data kalender dari koleksi Firestore `holidays` yang dikelola Desktop HR. Struktur dokumen yang dipakai:

- `date`: tanggal ISO `YYYY-MM-DD`
- `name`: nama libur
- `type`: `national` atau `joint_leave`

Untuk menampilkan hari kerja personal, dokumen `employees/{uid}` dapat memiliki:

- `workStart`: jam mulai, mis. `08:00`
- `workEnd`: jam selesai, mis. `16:00`
- `workDays`: array angka ISO weekday (`1` Senin sampai `7` Minggu), mis. `[1,2,3,4,5]`

Jika `workDays` belum ada, APK tidak mengarang pola hari kerja; layar akan menampilkan bahwa rincian hari kerja belum tersedia. Field ini harus diisi HR melalui pengaturan data karyawan agar kalender 14 hari dapat membedakan hari kerja dan non-kerja.

Tambahkan rule baca koleksi `holidays` dari `FIRESTORE-HOLIDAYS-RULES.txt` Desktop HR ke Firestore Rules yang sedang digunakan. Jangan menimpa rules lain.

Cuti bersama pada perusahaan swasta tetap mengikuti kebijakan perusahaan. Kalender hanya informasi dan tidak otomatis mengubah absensi atau lembur.
