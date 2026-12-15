"""Logika murni (tanpa GUI) agar mudah diuji."""
import datetime as dt
from zoneinfo import ZoneInfo

WIB = ZoneInfo("Asia/Jakarta")
DEFAULT_OFFICE = {
    "lat": -7.050674, "lng": 110.632633, "radiusM": 100.0, "maxAccuracyM": 50.0,
    "faceThreshold": 0.65, "spoofThreshold": 0.20, "hrContact": "kabib.belgindo@gmail.com",
}


def to_wib(ts):
    if ts is None:
        return None
    if ts.tzinfo is None:
        ts = ts.replace(tzinfo=dt.timezone.utc)
    return ts.astimezone(WIB)


def hhmm(ts):
    t = to_wib(ts)
    return t.strftime("%H:%M") if t else ""


def late_minutes(ts, work_start="08:00"):
    """Terlambat bila menit masuk > jam mulai (08:00 pas = tepat waktu)."""
    t = to_wib(ts)
    if t is None:
        return 0
    h, m = map(int, work_start.split(":"))
    diff = (t.hour * 60 + t.minute) - (h * 60 + m)
    return diff if diff > 0 else 0


def entry_flags(entry, office, tolerance_s=120):
    """Catatan untuk HRD dari satu entri checkIn/checkOut."""
    if not entry:
        return []
    flags = []
    ts, ct = entry.get("ts"), entry.get("clientTime")
    if ts is not None and ct:
        server_ms = to_wib(ts).timestamp() * 1000
        if abs(server_ms - ct) > tolerance_s * 1000:
            flags.append("jam HP tidak sinkron")
    if (entry.get("faceScore") or 1) < office["faceThreshold"]:
        flags.append("kecocokan wajah rendah")
    if (entry.get("spoofScore") or 0) > office["spoofThreshold"]:
        flags.append("dicurigai spoof")
    if (entry.get("distanceM") or 0) > office["radiusM"]:
        flags.append("di luar radius")
    return flags


def prev_months_to_clean(folders, today):
    """Folder bulan (YYYY-MM) yang boleh dihapus: sebelum bulan berjalan, dan hanya mulai tanggal 10."""
    if today.day < 10:
        return []
    cur = today.strftime("%Y-%m")
    return sorted(f for f in folders if len(f) == 7 and f < cur)
