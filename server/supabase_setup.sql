-- Jalankan di Supabase Dashboard > SQL Editor.
-- 1) Buat bucket PRIVATE bernama "absensi" (Storage > New bucket, jangan centang Public)
--    atau jalankan baris di bawah:
insert into storage.buckets (id, name, public)
values ('absensi', 'absensi', false)
on conflict (id) do nothing;

-- 2) Aplikasi Android (kunci publishable / role anon) hanya boleh MENAMBAH file,
--    tidak boleh membaca, menimpa, atau menghapus.
drop policy if exists "absensi anon insert" on storage.objects;
create policy "absensi anon insert"
on storage.objects for insert to anon
with check (bucket_id = 'absensi'
            and (name like 'master/%' or name like 'attendance/%' or name like 'late-permissions/%'));

-- Foto percobaan gagal tidak lagi diunggah. Catatan gagal hanya disimpan di Firestore.
-- Membaca & menghapus foto dilakukan aplikasi desktop HRD memakai kunci SECRET (service role),
-- yang melewati RLS. Kunci itu TIDAK boleh dimasukkan ke aplikasi Android.
