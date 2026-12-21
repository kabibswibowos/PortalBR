-- Bucket absensi wajib PRIVATE. Jalankan di Supabase SQL Editor.
insert into storage.buckets (id, name, public)
values ('absensi', 'absensi', false)
on conflict (id) do update set public = false;

-- Hapus seluruh policy anon lama yang berpotensi memberi akses upload/read.
drop policy if exists "absensi anon insert" on storage.objects;
drop policy if exists "attendance anon insert" on storage.objects;
drop policy if exists "absensi public read" on storage.objects;
drop policy if exists "attendance public read" on storage.objects;

-- Semua operasi upload, download, signed URL, dan penghapusan dokumen sensitif
-- dilakukan Cloud Functions / Desktop HR tepercaya dengan service-role key.
-- Jangan menambahkan service-role key ke APK atau aplikasi klien.
