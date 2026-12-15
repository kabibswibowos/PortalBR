"""Absensi Belgindo - Aplikasi Desktop HRD (CustomTkinter + Firebase Admin + Supabase)."""
import datetime as dt
import io
import json
import os
import sys
import webbrowser
from tkinter import filedialog, messagebox, ttk

import customtkinter as ctk
import firebase_admin
from firebase_admin import credentials, firestore
from PIL import Image

from logic import DEFAULT_OFFICE, WIB, entry_flags, hhmm, late_minutes
from supa import Supa

BASE = os.path.dirname(os.path.abspath(sys.argv[0] if getattr(sys, "frozen", False) else __file__))


def load_config():
    p = os.path.join(BASE, "config.json")
    if not os.path.exists(p):
        messagebox.showerror("Konfigurasi", f"config.json tidak ditemukan di:\n{BASE}\n\nSalin config.example.json dan isi.")
        sys.exit(1)
    return json.load(open(p, encoding="utf-8"))


def table(parent, cols, widths=None, height=14):
    f = ctk.CTkFrame(parent)
    t = ttk.Treeview(f, columns=cols, show="headings", height=height)
    for i, c in enumerate(cols):
        t.heading(c, text=c)
        t.column(c, width=(widths[i] if widths else 110), anchor="w")
    sb = ttk.Scrollbar(f, orient="vertical", command=t.yview)
    t.configure(yscrollcommand=sb.set)
    t.pack(side="left", fill="both", expand=True)
    sb.pack(side="right", fill="y")
    return f, t


class App(ctk.CTk):
    def __init__(self):
        super().__init__()
        self.title("Absensi Belgindo - HRD")
        self.geometry("1180x700")
        ctk.set_appearance_mode("light")
        self.cfg = load_config()
        cred_path = self.cfg["service_account"]
        if not os.path.isabs(cred_path):
            cred_path = os.path.join(BASE, cred_path)
        firebase_admin.initialize_app(credentials.Certificate(cred_path))
        self.db = firestore.client()
        self.supa = Supa(self.cfg["supabase_url"], self.cfg["supabase_secret_key"], self.cfg.get("bucket", "absensi"))
        self.employees = {}
        self.records = {}
        self.attempt_docs = {}
        self.office = dict(DEFAULT_OFFICE)
        self._photo_refs = []

        self.status = ctk.CTkLabel(self, text="", anchor="w")
        self.status.pack(side="bottom", fill="x", padx=10, pady=4)
        self.tabs = ctk.CTkTabview(self)
        self.tabs.pack(fill="both", expand=True, padx=10, pady=(10, 0))
        for n in ("Ringkasan", "Karyawan", "Kehadiran", "Percobaan Gagal", "Pengaturan", "Pemeliharaan"):
            self.tabs.add(n)
        self.load_office()
        self.build_summary()
        self.build_employees()
        self.build_attendance()
        self.build_attempts()
        self.build_settings()
        self.build_maint()
        self.refresh_employees()
        self.refresh_summary()
        self.after(1500, self.auto_cleanup)

    # ---------- util ----------
    def say(self, text):
        self.status.configure(text=text)
        self.update_idletasks()

    def load_office(self):
        d = self.db.collection("config").document("office").get()
        if d.exists:
            self.office.update(d.to_dict())
        else:  # pertama kali: tulis nilai awal (kantor Kabib)
            self.db.collection("config").document("office").set(self.office)

    def show_photo(self, path, title):
        if not path:
            messagebox.showinfo("Foto", "Tidak ada foto.")
            return
        try:
            img = Image.open(io.BytesIO(self.supa.get(path)))
        except Exception as e:
            messagebox.showwarning("Foto", f"Foto tidak tersedia (mungkin sudah dihapus otomatis).\n\n{e}")
            return
        img.thumbnail((520, 620))
        w = ctk.CTkToplevel(self)
        w.title(title)
        ci = ctk.CTkImage(img, size=img.size)
        self._photo_refs.append(ci)
        ctk.CTkLabel(w, image=ci, text="").pack(padx=10, pady=10)
        w.after(100, w.lift)

    # ---------- Ringkasan ----------
    def build_summary(self):
        t = self.tabs.tab("Ringkasan")
        top = ctk.CTkFrame(t)
        top.pack(fill="x", pady=6)
        self.lbl_sum = ctk.CTkLabel(top, text="", font=("Segoe UI", 16, "bold"))
        self.lbl_sum.pack(side="left", padx=10)
        ctk.CTkButton(top, text="Muat ulang", command=self.refresh_summary).pack(side="right", padx=10)
        f, self.tv_sum = table(t, ("Nama", "Jabatan", "Masuk", "Pulang", "Telat (mnt)", "Catatan"), [200, 150, 80, 80, 90, 380], 18)
        f.pack(fill="both", expand=True)

    def refresh_summary(self):
        today = dt.datetime.now(WIB).date().isoformat()
        recs = {d.get("uid"): d.to_dict() for d in self.db.collection("attendance").where("date", "==", today).stream()}
        self.tv_sum.delete(*self.tv_sum.get_children())
        hadir = telat = 0
        belum = []
        for uid, e in self.employees.items():
            if e.get("status") != "active":
                continue
            r = recs.get(uid)
            if not r or not r.get("checkIn"):
                belum.append(e.get("name", uid))
                continue
            hadir += 1
            late = late_minutes(r["checkIn"]["ts"], e.get("workStart", "08:00"))
            telat += 1 if late else 0
            fl = entry_flags(r["checkIn"], self.office) + entry_flags(r.get("checkOut"), self.office)
            self.tv_sum.insert("", "end", values=(e.get("name"), e.get("position"), hhmm(r["checkIn"]["ts"]),
                               hhmm((r.get("checkOut") or {}).get("ts")), late or "", ", ".join(fl)))
        self.lbl_sum.configure(text=f"Hari ini {today}: hadir {hadir} | terlambat {telat} | belum absen {len(belum)}"
                                    + (f"  ({', '.join(belum)})" if belum else ""))

    # ---------- Karyawan ----------
    def build_employees(self):
        t = self.tabs.tab("Karyawan")
        left = ctk.CTkFrame(t)
        left.pack(side="left", fill="both", expand=True, padx=(0, 8))
        f, self.tv_emp = table(left, ("Nama", "Email", "Jabatan", "Status", "Jam kerja", "Perangkat"), [160, 200, 110, 80, 100, 90], 20)
        f.pack(fill="both", expand=True)
        self.tv_emp.bind("<<TreeviewSelect>>", self.on_emp_select)
        right = ctk.CTkFrame(t, width=360)
        right.pack(side="right", fill="y")
        self.lbl_photo = ctk.CTkLabel(right, text="(foto master)", width=200, height=200)
        self.lbl_photo.pack(pady=6)
        self.lbl_emp = ctk.CTkLabel(right, text="Pilih karyawan", justify="left", wraplength=330)
        self.lbl_emp.pack(padx=8)
        self.e_pos = ctk.CTkEntry(right, placeholder_text="Jabatan (mis. IT Support)")
        self.e_pos.pack(fill="x", padx=12, pady=4)
        row = ctk.CTkFrame(right)
        row.pack(fill="x", padx=12)
        self.e_start = ctk.CTkEntry(row, width=90, placeholder_text="08:00")
        self.e_end = ctk.CTkEntry(row, width=90, placeholder_text="16:00")
        ctk.CTkLabel(row, text="Masuk").pack(side="left", padx=2)
        self.e_start.pack(side="left", padx=2)
        ctk.CTkLabel(row, text="Pulang").pack(side="left", padx=2)
        self.e_end.pack(side="left", padx=2)
        self.cb_status = ctk.CTkOptionMenu(right, values=["active", "pending", "inactive"])
        self.cb_status.pack(fill="x", padx=12, pady=4)
        ctk.CTkButton(right, text="Simpan", command=self.save_employee).pack(fill="x", padx=12, pady=3)
        ctk.CTkButton(right, text="Reset perangkat (ganti HP)", command=self.reset_device, fg_color="#b8860b").pack(fill="x", padx=12, pady=3)
        ctk.CTkButton(right, text="Hapus data & daftar ulang wajah", command=self.reset_face, fg_color="#b22222").pack(fill="x", padx=12, pady=3)
        ctk.CTkButton(right, text="Muat ulang daftar", command=self.refresh_employees).pack(fill="x", padx=12, pady=3)
        self.sel_uid = None

    def refresh_employees(self):
        self.employees = {d.id: d.to_dict() for d in self.db.collection("employees").stream()}
        self.tv_emp.delete(*self.tv_emp.get_children())
        for uid, e in sorted(self.employees.items(), key=lambda x: x[1].get("name", "")):
            self.tv_emp.insert("", "end", iid=uid, values=(
                e.get("name"), e.get("email"), e.get("position") or "(kosong)", e.get("status"),
                f'{e.get("workStart", "")}-{e.get("workEnd", "")}', "terikat" if e.get("deviceId") else "bebas"))
        self.say(f"{len(self.employees)} karyawan dimuat.")

    def on_emp_select(self, _=None):
        sel = self.tv_emp.selection()
        if not sel:
            return
        self.sel_uid = sel[0]
        e = self.employees[self.sel_uid]
        self.lbl_emp.configure(text=f'{e.get("name")}\n{e.get("email")}\nHP: {e.get("phone")}\nAlamat: {e.get("address")}\nLahir: {e.get("birthDate")}')
        for w, v in ((self.e_pos, e.get("position", "")), (self.e_start, e.get("workStart", "08:00")), (self.e_end, e.get("workEnd", "16:00"))):
            w.delete(0, "end")
            w.insert(0, v)
        self.cb_status.set(e.get("status", "pending"))
        try:
            img = Image.open(io.BytesIO(self.supa.get(e.get("masterPhoto", f"master/{self.sel_uid}.jpg"))))
            img.thumbnail((200, 200))
            ci = ctk.CTkImage(img, size=img.size)
            self._photo_refs.append(ci)
            self.lbl_photo.configure(image=ci, text="")
        except Exception:
            self.lbl_photo.configure(image=None, text="(foto master tidak tersedia)")

    def save_employee(self):
        if not self.sel_uid:
            return
        pos, st = self.e_pos.get().strip(), self.cb_status.get()
        ws, we = self.e_start.get().strip(), self.e_end.get().strip()
        try:
            dt.datetime.strptime(ws, "%H:%M"); dt.datetime.strptime(we, "%H:%M")
        except ValueError:
            messagebox.showerror("Jam kerja", "Format jam harus HH:MM, mis. 08:00")
            return
        if pos and st == "pending":
            st = "active"  # jabatan diisi = karyawan diaktifkan
        if st == "active" and not pos:
            messagebox.showerror("Jabatan", "Isi jabatan sebelum mengaktifkan.")
            return
        self.db.collection("employees").document(self.sel_uid).update(
            {"position": pos, "status": st, "workStart": ws, "workEnd": we})
        self.refresh_employees()
        self.tv_emp.selection_set(self.sel_uid)
        self.say("Tersimpan.")

    def reset_device(self):
        if self.sel_uid and messagebox.askyesno("Reset perangkat", "Karyawan boleh mengikat HP baru pada absen berikutnya. Lanjutkan?"):
            self.db.collection("employees").document(self.sel_uid).update({"deviceId": ""})
            self.refresh_employees()

    def reset_face(self):
        if not self.sel_uid:
            return
        if messagebox.askyesno("Hapus data", "Data karyawan & foto master dihapus; karyawan mendaftar ulang (jabatan perlu diisi lagi).\nRiwayat kehadiran TETAP ada. Lanjutkan?"):
            e = self.employees[self.sel_uid]
            try:
                self.supa.delete([e.get("masterPhoto", f"master/{self.sel_uid}.jpg")])
            except Exception:
                pass
            self.db.collection("employees").document(self.sel_uid).delete()
            self.sel_uid = None
            self.refresh_employees()

    # ---------- Kehadiran ----------
    def build_attendance(self):
        t = self.tabs.tab("Kehadiran")
        bar = ctk.CTkFrame(t)
        bar.pack(fill="x", pady=4)
        today = dt.datetime.now(WIB).date()
        self.a_from = ctk.CTkEntry(bar, width=110)
        self.a_to = ctk.CTkEntry(bar, width=110)
        self.a_from.insert(0, today.replace(day=1).isoformat())
        self.a_to.insert(0, today.isoformat())
        for w, txt in ((None, "Dari"), (self.a_from, None), (None, "s/d"), (self.a_to, None)):
            if txt:
                ctk.CTkLabel(bar, text=txt).pack(side="left", padx=4)
            else:
                w.pack(side="left", padx=2)
        ctk.CTkButton(bar, text="Tampilkan", width=90, command=self.load_attendance).pack(side="left", padx=6)
        ctk.CTkButton(bar, text="Ekspor Excel", width=100, command=self.export_excel).pack(side="left", padx=2)
        ctk.CTkButton(bar, text="Foto masuk", width=90, command=lambda: self.photo_of("checkIn")).pack(side="right", padx=2)
        ctk.CTkButton(bar, text="Foto pulang", width=90, command=lambda: self.photo_of("checkOut")).pack(side="right", padx=2)
        ctk.CTkButton(bar, text="Peta masuk", width=90, command=lambda: self.map_of("checkIn")).pack(side="right", padx=2)
        cols = ("Tanggal", "Nama", "Jabatan", "Masuk", "Pulang", "Telat (mnt)", "Jarak (m)", "Skor wajah", "Catatan")
        f, self.tv_att = table(t, cols, [90, 170, 110, 60, 60, 80, 70, 80, 360], 20)
        f.pack(fill="both", expand=True)

    def load_attendance(self):
        a, b = self.a_from.get().strip(), self.a_to.get().strip()
        self.tv_att.delete(*self.tv_att.get_children())
        self.records = {}
        docs = self.db.collection("attendance").where("date", ">=", a).where("date", "<=", b).stream()
        rows = sorted((d for d in docs), key=lambda d: (d.get("date"), d.get("name") or ""))
        for d in rows:
            r = d.to_dict()
            e = self.employees.get(r.get("uid"), {})
            ci, co = r.get("checkIn"), r.get("checkOut")
            late = late_minutes(ci["ts"], e.get("workStart", "08:00")) if ci else 0
            fl = entry_flags(ci, self.office) + [f"pulang: {x}" for x in entry_flags(co, self.office)]
            self.records[d.id] = r
            self.tv_att.insert("", "end", iid=d.id, values=(
                r.get("date"), r.get("name"), e.get("position", ""), hhmm(ci["ts"]) if ci else "",
                hhmm(co["ts"]) if co else "", late or "", round(ci.get("distanceM", 0)) if ci else "",
                round(ci.get("faceScore", 0), 2) if ci else "", ", ".join(fl)))
        self.say(f"{len(rows)} catatan kehadiran.")

    def _sel_rec(self):
        sel = self.tv_att.selection()
        return self.records.get(sel[0]) if sel else None

    def photo_of(self, which):
        r = self._sel_rec()
        if r:
            self.show_photo((r.get(which) or {}).get("photo"), f'{r.get("name")} - {r.get("date")}')

    def map_of(self, which):
        r = self._sel_rec()
        if r and r.get(which):
            webbrowser.open(f'https://www.google.com/maps?q={r[which]["lat"]},{r[which]["lng"]}')

    def export_excel(self):
        from openpyxl import Workbook
        p = filedialog.asksaveasfilename(defaultextension=".xlsx", filetypes=[("Excel", "*.xlsx")],
                                         initialfile=f"kehadiran_{self.a_from.get()}_{self.a_to.get()}.xlsx")
        if not p:
            return
        wb = Workbook()
        ws = wb.active
        ws.title = "Kehadiran"
        cols = [self.tv_att.heading(c)["text"] for c in self.tv_att["columns"]]
        ws.append(cols)
        for iid in self.tv_att.get_children():
            ws.append(list(self.tv_att.item(iid)["values"]))
        wb.save(p)
        messagebox.showinfo("Ekspor", f"Tersimpan:\n{p}")

    # ---------- Percobaan gagal ----------
    def build_attempts(self):
        t = self.tabs.tab("Percobaan Gagal")
        bar = ctk.CTkFrame(t)
        bar.pack(fill="x", pady=4)
        ctk.CTkButton(bar, text="Muat 100 terbaru", command=self.load_attempts).pack(side="left", padx=6)
        ctk.CTkButton(bar, text="Lihat foto", command=self.attempt_photo).pack(side="left", padx=6)
        f, self.tv_att2 = table(t, ("Waktu", "Nama", "Jenis", "Alasan", "Skor wajah", "Skor spoof"), [130, 160, 80, 520, 80, 80], 20)
        f.pack(fill="both", expand=True)

    def load_attempts(self):
        self.tv_att2.delete(*self.tv_att2.get_children())
        self.attempt_docs = {}
        docs = self.db.collection("attempts").order_by("ts", direction=firestore.Query.DESCENDING).limit(100).stream()
        for d in docs:
            r = d.to_dict()
            e = self.employees.get(r.get("uid"), {})
            self.attempt_docs[d.id] = r
            ts = r.get("ts")
            self.tv_att2.insert("", "end", iid=d.id, values=(
                (ts.astimezone(WIB).strftime("%Y-%m-%d %H:%M") if ts else ""), e.get("name", r.get("uid")),
                r.get("type"), r.get("reason"), round(r.get("faceScore", 0), 2), round(r.get("spoofScore", 0), 2)))

    def attempt_photo(self):
        sel = self.tv_att2.selection()
        if sel:
            self.show_photo(self.attempt_docs[sel[0]].get("photo"), "Percobaan gagal")

    # ---------- Pengaturan ----------
    def build_settings(self):
        t = self.tabs.tab("Pengaturan")
        self.set_entries = {}
        labels = [("lat", "Latitude kantor"), ("lng", "Longitude kantor"), ("radiusM", "Radius absen (meter)"),
                  ("maxAccuracyM", "Akurasi GPS maksimal (meter)"),
                  ("faceThreshold", "Ambang kecocokan wajah (0-1, naik = lebih ketat)"),
                  ("spoofThreshold", "Ambang spoof (turun = lebih ketat)"), ("hrContact", "Kontak HR")]
        for k, lab in labels:
            r = ctk.CTkFrame(t)
            r.pack(fill="x", pady=3, padx=10)
            ctk.CTkLabel(r, text=lab, width=340, anchor="w").pack(side="left")
            e = ctk.CTkEntry(r, width=280)
            e.insert(0, str(self.office.get(k, "")))
            e.pack(side="left")
            self.set_entries[k] = e
        ctk.CTkButton(t, text="Simpan pengaturan", command=self.save_settings).pack(pady=12)
        ctk.CTkLabel(t, text="Aturan keterlambatan: masuk setelah jam mulai = terlambat (hanya peringatan di aplikasi karyawan; denda dibahas HRD).",
                     wraplength=900, justify="left").pack(padx=10)

    def save_settings(self):
        d = {}
        try:
            for k, e in self.set_entries.items():
                v = e.get().strip()
                d[k] = v if k == "hrContact" else float(v)
        except ValueError:
            messagebox.showerror("Pengaturan", "Nilai angka tidak valid.")
            return
        self.db.collection("config").document("office").set(d)
        self.office.update(d)
        self.say("Pengaturan tersimpan.")

    # ---------- Pemeliharaan ----------
    def build_maint(self):
        t = self.tabs.tab("Pemeliharaan")
        ctk.CTkLabel(t, wraplength=900, justify="left", text=(
            "Penghapusan foto: pada/setelah tanggal 10 tiap bulan, semua foto absen & percobaan gagal dari bulan SEBELUMNYA dihapus dari Supabase.\n"
            "Foto master pendaftaran tidak pernah dihapus. Riwayat kehadiran di Firebase tetap selamanya.\n"
            "Pembersihan berjalan otomatis saat aplikasi ini dibuka (sekali per bulan).")).pack(padx=10, pady=10, anchor="w")
        self.lbl_clean = ctk.CTkLabel(t, text="")
        self.lbl_clean.pack(padx=10, anchor="w")
        ctk.CTkButton(t, text="Jalankan pembersihan sekarang (hanya bila tanggal ≥ 10)", command=lambda: self.run_cleanup(True)).pack(padx=10, pady=10, anchor="w")

    def auto_cleanup(self):
        self.run_cleanup(False)

    def run_cleanup(self, manual):
        today = dt.datetime.now(WIB).date()
        ref = self.db.collection("config").document("cleanup")
        last = (ref.get().to_dict() or {}).get("lastRun", "")
        cur = today.strftime("%Y-%m")
        self.lbl_clean.configure(text=f"Pembersihan terakhir: {last or 'belum pernah'}")
        if today.day < 10:
            if manual:
                messagebox.showinfo("Pembersihan", "Belum tanggal 10.")
            return
        if last == cur and not manual:
            return
        try:
            self.say("Menghapus foto bulan lalu...")
            n = self.supa.cleanup(today)
            ref.set({"lastRun": cur, "deleted": n, "at": firestore.SERVER_TIMESTAMP})
            self.lbl_clean.configure(text=f"Pembersihan terakhir: {cur} ({n} foto dihapus)")
            self.say(f"Pembersihan selesai: {n} foto dihapus.")
        except Exception as e:
            self.say(f"Pembersihan gagal: {e}")
            if manual:
                messagebox.showerror("Pembersihan", str(e))


if __name__ == "__main__":
    App().mainloop()
