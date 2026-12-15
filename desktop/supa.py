"""Klien Supabase Storage (memakai kunci secret, hanya di komputer HRD)."""
import requests


class Supa:
    def __init__(self, url, key, bucket):
        self.url, self.bucket = url.rstrip("/"), bucket
        self.h = {"apikey": key}
        if key.startswith("eyJ"):          # kunci legacy (JWT) juga dikirim sebagai Bearer
            self.h["Authorization"] = f"Bearer {key}"

    def get(self, path):
        r = requests.get(f"{self.url}/storage/v1/object/authenticated/{self.bucket}/{path}", headers=self.h, timeout=30)
        r.raise_for_status()
        return r.content

    def list(self, prefix):
        """Mengembalikan [(nama, is_folder)] untuk satu level di bawah prefix."""
        out, offset = [], 0
        while True:
            r = requests.post(f"{self.url}/storage/v1/object/list/{self.bucket}", headers=self.h, timeout=30,
                              json={"prefix": prefix, "limit": 100, "offset": offset,
                                    "sortBy": {"column": "name", "order": "asc"}})
            r.raise_for_status()
            items = r.json()
            out += [(i["name"], i.get("id") is None) for i in items]
            if len(items) < 100:
                return out
            offset += 100

    def delete(self, paths):
        for i in range(0, len(paths), 100):
            r = requests.delete(f"{self.url}/storage/v1/object/{self.bucket}", headers=self.h, timeout=60,
                                json={"prefixes": paths[i:i + 100]})
            r.raise_for_status()
        return len(paths)

    def cleanup(self, today, roots=("attendance", "attempts")):
        """Hapus foto absen bulan-bulan sebelumnya. Folder master/ TIDAK disentuh."""
        from logic import prev_months_to_clean
        deleted = 0
        for root in roots:
            folders = [n for n, is_f in self.list(root) if is_f]
            for m in prev_months_to_clean(folders, today):
                files = [f"{root}/{m}/{n}" for n, is_f in self.list(f"{root}/{m}") if not is_f]
                deleted += self.delete(files) if files else 0
        return deleted
