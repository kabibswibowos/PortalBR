import datetime as dt
from logic import late_minutes, entry_flags, prev_months_to_clean, DEFAULT_OFFICE, WIB

def utc(h, m, s=0):  # waktu WIB -> UTC
    return dt.datetime(2026, 12, 14, h, m, s, tzinfo=WIB).astimezone(dt.timezone.utc)

def test_late():
    assert late_minutes(utc(8, 0, 45)) == 0      # 08:00:45 masih tepat waktu
    assert late_minutes(utc(7, 40)) == 0
    assert late_minutes(utc(8, 1)) == 1
    assert late_minutes(utc(9, 15)) == 75

def test_clean():
    f = ["2026-09", "2026-10", "2026-11", "2026-12", "x"]
    assert prev_months_to_clean(f, dt.date(2026, 12, 9)) == []
    assert prev_months_to_clean(f, dt.date(2026, 12, 10)) == ["2026-09", "2026-10", "2026-11"]

def test_flags():
    now = utc(8, 0)
    e = {"ts": now, "clientTime": now.timestamp() * 1000 + 600000, "faceScore": 0.5, "spoofScore": 0.3, "distanceM": 150}
    fl = entry_flags(e, DEFAULT_OFFICE)
    assert len(fl) == 4
