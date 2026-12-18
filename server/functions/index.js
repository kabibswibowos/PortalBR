'use strict';

const { initializeApp } = require('firebase-admin/app');
const { getFirestore, FieldValue } = require('firebase-admin/firestore');
const { onCall, HttpsError } = require('firebase-functions/v2/https');
const { defineSecret } = require('firebase-functions/params');
const { createClient } = require('@supabase/supabase-js');
const { randomUUID } = require('node:crypto');

initializeApp();
const db = getFirestore();
const SUPABASE_URL = defineSecret('SUPABASE_URL');
const SUPABASE_SERVICE_ROLE_KEY = defineSecret('SUPABASE_SERVICE_ROLE_KEY');
const ZONE = 'Asia/Jakarta';

function fail(code, message) { throw new HttpsError(code, message); }
function finite(v) { return typeof v === 'number' && Number.isFinite(v); }
function localParts(date = new Date()) {
  const parts = new Intl.DateTimeFormat('en-GB', {
    timeZone: ZONE, year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', hourCycle: 'h23'
  }).formatToParts(date);
  return Object.fromEntries(parts.map(p => [p.type, p.value]));
}
function timeMinutes(value) {
  if (typeof value !== 'string' || !/^([01]\d|2[0-3]):[0-5]\d$/.test(value)) return null;
  const [h, m] = value.split(':').map(Number);
  return h * 60 + m;
}
function distanceMeters(lat1, lon1, lat2, lon2) {
  const rad = x => x * Math.PI / 180;
  const p1 = rad(lat1), p2 = rad(lat2);
  const dp = rad(lat2 - lat1), dl = rad(lon2 - lon1);
  const a = Math.sin(dp / 2) ** 2 + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) ** 2;
  return 6371000 * 2 * Math.asin(Math.sqrt(a));
}


exports.cleanupUnreferencedPhoto = onCall({
  region: 'asia-southeast1',
  timeoutSeconds: 30,
  secrets: [SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY]
}, async request => {
  if (!request.auth) fail('unauthenticated', 'Silakan login kembali.');
  const uid = request.auth.uid;
  const path = request.data?.path;
  if (typeof path !== 'string' || path.length > 512
      || !(path.startsWith(`ktp/${uid}_`) || path.startsWith(`master/${uid}_`))
      || !path.endsWith('.jpg')) {
    fail('invalid-argument', 'Referensi foto tidak valid.');
  }
  const employeeSnap = await db.collection('employees').doc(uid).get();
  const employee = employeeSnap.exists ? employeeSnap.data() : {};
  if (employee.ktpPhoto === path || employee.masterPhoto === path) {
    return { ok: true, deleted: false, referenced: true };
  }
  const supabase = createClient(SUPABASE_URL.value(), SUPABASE_SERVICE_ROLE_KEY.value(), {
    auth: { persistSession: false, autoRefreshToken: false }
  });
  const { error } = await supabase.storage.from('absensi').remove([path]);
  if (error) {
    console.error('Unreferenced photo cleanup failed', path, error.message);
    fail('internal', 'Foto sementara belum dapat dibersihkan.');
  }
  return { ok: true, deleted: true };
});

exports.submitAttendance = onCall({
  region: 'asia-southeast1',
  timeoutSeconds: 120,
  memory: '512MiB',
  maxInstances: 20,
  secrets: [SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY]
}, async request => {
  if (!request.auth) fail('unauthenticated', 'Silakan login kembali.');
  const uid = request.auth.uid;
  const d = request.data || {};
  const type = d.type;
  if (type !== 'checkIn' && type !== 'checkOut') fail('invalid-argument', 'Jenis absensi tidak valid.');

  const employeeRef = db.collection('employees').doc(uid);
  const [employeeSnap, officeSnap] = await Promise.all([
    employeeRef.get(), db.collection('config').doc('office').get()
  ]);
  if (!employeeSnap.exists) fail('permission-denied', 'Data karyawan tidak ditemukan.');
  const employee = employeeSnap.data();
  if (employee.status !== 'active' || !employee.position) fail('permission-denied', 'Akun karyawan belum aktif.');

  if (typeof d.deviceId !== 'string' || !d.deviceId || d.deviceId.length > 256
      || (employee.deviceId && d.deviceId !== employee.deviceId)) {
    fail('permission-denied', 'Perangkat tidak sesuai dengan perangkat yang terdaftar. Hubungi HR.');
  }

  if (!officeSnap.exists) fail('failed-precondition', 'Konfigurasi kantor belum tersedia. Hubungi HR.');
  const office = officeSnap.data();
  const officeLat = Number(office.lat ?? -7.050674);
  const officeLng = Number(office.lng ?? 110.632633);
  const radius = Number(office.radiusM ?? 100);
  const maxAccuracy = Number(office.maxAccuracyM ?? 50);
  const faceThreshold = Number(office.faceThreshold ?? 0.65);
  const spoofThreshold = Number(office.spoofThreshold ?? 1.0);
  if (![officeLat, officeLng, radius, maxAccuracy, faceThreshold, spoofThreshold].every(Number.isFinite)
      || officeLat < -90 || officeLat > 90 || officeLng < -180 || officeLng > 180
      || radius <= 0 || maxAccuracy <= 0) {
    fail('failed-precondition', 'Konfigurasi lokasi atau verifikasi kantor belum benar. Hubungi HR.');
  }

  if (![d.lat, d.lng, d.accuracy, d.faceScore, d.spoofScore, d.startSimilarity, d.clientTime, d.locationAgeMs, d.locationTimeMillis].every(finite)) {
    fail('invalid-argument', 'Data lokasi atau verifikasi wajah tidak valid.');
  }
  if (d.lat < -90 || d.lat > 90 || d.lng < -180 || d.lng > 180 || d.accuracy <= 0
      || d.faceScore < -1 || d.faceScore > 1 || d.spoofScore < 0 || d.startSimilarity < -1 || d.startSimilarity > 1) {
    fail('invalid-argument', 'Koordinat, akurasi GPS, atau skor wajah tidak valid.');
  }
  if (d.locationAgeMs < 0 || d.locationAgeMs > 120_000 || Math.abs(Date.now() - d.locationTimeMillis) > 180_000) fail('failed-precondition', 'Data lokasi sudah kedaluwarsa. Ambil lokasi kembali.');
  if (d.accuracy > maxAccuracy) fail('failed-precondition', `Akurasi GPS rendah (${Math.round(d.accuracy)} m). Coba lagi di area terbuka.`);
  const distance = distanceMeters(d.lat, d.lng, officeLat, officeLng);
  if (distance > radius) fail('permission-denied', `Lokasi berada ${Math.round(distance)} m dari kantor, di luar radius ${Math.round(radius)} m.`);

  // Pemeriksaan skor ini merupakan pemeriksaan konsistensi server atas hasil Android.
  // Untuk anti-tamper lebih kuat, aktifkan Firebase App Check/Play Integrity dan audit model.
  if (d.startSimilarity < 0.5) fail('permission-denied', 'Verifikasi wajah tidak konsisten. Silakan ulangi.');
  if (d.spoofScore > spoofThreshold) fail('permission-denied', 'Gambar wajah terdeteksi tidak asli. Gunakan wajah langsung.');
  if (d.faceScore < faceThreshold) fail('permission-denied', 'Wajah tidak cocok dengan data terdaftar.');

  const now = new Date();
  const parts = localParts(now);
  const date = `${parts.year}-${parts.month}-${parts.day}`;
  const dateKey = `${parts.year}${parts.month}${parts.day}`;
  const minute = Number(parts.hour) * 60 + Number(parts.minute);

  if (typeof d.requestId !== 'string' || !/^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(d.requestId)) {
    fail('invalid-argument', 'Identitas permintaan absensi tidak valid.');
  }

  const attendanceId = `${uid}_${dateKey}`;
  const attendanceRef = db.collection('attendance').doc(attendanceId);
  const before = await attendanceRef.get();
  const priorEntry = before.get(type);
  if (priorEntry && priorEntry.requestId === d.requestId && priorEntry.ts) {
    return { ok: true, date, type, timestampMillis: priorEntry.ts.toMillis(), distanceM: priorEntry.distanceM || 0, replay: true };
  }
  if (type === 'checkIn' && before.exists && before.get('checkIn')) fail('already-exists', 'Anda sudah absen masuk hari ini.');
  if (type === 'checkOut' && (!before.exists || !before.get('checkIn'))) fail('failed-precondition', 'Anda belum absen masuk hari ini.');
  if (type === 'checkOut' && before.get('checkOut')) fail('already-exists', 'Anda sudah absen pulang hari ini.');

  if (type === 'checkIn') {
    // Pertahankan kebijakan yang sudah ada di aplikasi: blok 08.06–08.30;
    // setelah 08.30 wajib memiliki izin terlambat yang sudah disetujui HR.
    if (minute >= 486 && minute <= 510) {
      fail('failed-precondition', 'Absensi masuk dinonaktifkan pukul 08.06–08.30 WIB.');
    }
    if (minute >= 511) {
      const permissions = await db.collection('late_permissions')
        .where('uid', '==', uid).where('date', '==', date).where('status', '==', 'approved').limit(10).get();
      const allowed = permissions.docs.map(doc => {
        const data = doc.data();
        return timeMinutes(data.allowedTime || data.requestedTime);
      }).filter(v => v !== null);
      if (!allowed.some(v => minute >= v)) {
        fail('permission-denied', 'Absensi setelah pukul 08.30 hanya dapat dilakukan sesuai waktu izin terlambat yang disetujui HRD.');
      }
    }
  }

  if (typeof d.photoBase64 !== 'string' || !d.photoBase64 || d.photoBase64.length > 2_900_000) {
    fail('invalid-argument', 'Foto absensi kosong atau terlalu besar.');
  }
  const photo = Buffer.from(d.photoBase64, 'base64');
  if (!photo.length || photo.length > 2 * 1024 * 1024) fail('invalid-argument', 'Ukuran foto absensi tidak valid.');
  // Pastikan payload benar-benar JPEG, bukan konten arbitrer.
  if (photo[0] !== 0xff || photo[1] !== 0xd8 || photo[2] !== 0xff) fail('invalid-argument', 'Format foto harus JPEG.');


  const supabase = createClient(SUPABASE_URL.value(), SUPABASE_SERVICE_ROLE_KEY.value(), {
    auth: { persistSession: false, autoRefreshToken: false }
  });
  const suffix = randomUUID();
  const kind = type === 'checkIn' ? 'in' : 'out';
  const photoPath = `attendance/${date.slice(0, 7)}/${uid}_${dateKey}_${kind}_${suffix}.jpg`;
  const { error: uploadError } = await supabase.storage.from('absensi').upload(photoPath, photo, {
    contentType: 'image/jpeg', upsert: false
  });
  if (uploadError) {
    console.error('Attendance photo upload failed', uploadError.message);
    fail('internal', 'Foto absensi gagal disimpan. Tidak ada catatan absensi yang dibuat. Silakan coba lagi.');
  }

  const entry = {
    ts: FieldValue.serverTimestamp(),
    clientTime: Math.trunc(d.clientTime),
    locationTimeMillis: Math.trunc(d.locationTimeMillis),
    requestId: d.requestId,
    lat: d.lat, lng: d.lng, accuracy: d.accuracy,
    distanceM: Math.round(distance * 100) / 100,
    faceScore: d.faceScore, spoofScore: d.spoofScore,
    startSimilarity: d.startSimilarity,
    photo: photoPath, deviceId: d.deviceId,
    validation: 'server-v1'
  };

  try {
    const transactionResult = await db.runTransaction(async tx => {
      const latestEmployee = await tx.get(employeeRef);
      const current = await tx.get(attendanceRef);
      if (!latestEmployee.exists || latestEmployee.get('status') !== 'active' || !latestEmployee.get('position')) {
        throw new Error('EMPLOYEE_NOT_ACTIVE');
      }
      const registeredDevice = latestEmployee.get('deviceId') || '';
      if (registeredDevice && registeredDevice !== d.deviceId) throw new Error('DEVICE_CHANGED');
      const currentEntry = current.get(type);
      if (currentEntry && currentEntry.requestId === d.requestId) return { duplicate: true };
      if (type === 'checkIn') {
        if (current.exists && current.get('checkIn')) throw new Error('ALREADY_CHECKED_IN');
        tx.set(attendanceRef, {
          uid, name: employee.name || '', date,
          checkIn: entry
        }, { merge: true });
      } else {
        if (!current.exists || !current.get('checkIn')) throw new Error('MISSING_CHECK_IN');
        if (current.get('checkOut')) throw new Error('ALREADY_CHECKED_OUT');
        tx.update(attendanceRef, { checkOut: entry });
      }
      if (!registeredDevice) tx.update(employeeRef, { deviceId: d.deviceId, deviceBoundAt: FieldValue.serverTimestamp() });
      return { duplicate: false };
    });
    if (transactionResult?.duplicate) {
      const { error: removeError } = await supabase.storage.from('absensi').remove([photoPath]);
      if (removeError) console.error('Duplicate request photo cleanup failed', photoPath, removeError.message);
    }
  } catch (error) {
    // Foto yang sudah terunggah dibersihkan bila transaksi ditolak/gagal.
    const { error: removeError } = await supabase.storage.from('absensi').remove([photoPath]);
    if (removeError) console.error('Orphan attendance photo cleanup failed', photoPath, removeError.message);
    if (error.message === 'EMPLOYEE_NOT_ACTIVE') fail('permission-denied', 'Status akun berubah. Hubungi HR.');
    if (error.message === 'DEVICE_CHANGED') fail('permission-denied', 'Perangkat berubah selama proses absensi. Hubungi HR.');
    if (error.message === 'ALREADY_CHECKED_IN') fail('already-exists', 'Anda sudah absen masuk hari ini.');
    if (error.message === 'MISSING_CHECK_IN') fail('failed-precondition', 'Anda belum absen masuk hari ini.');
    if (error.message === 'ALREADY_CHECKED_OUT') fail('already-exists', 'Anda sudah absen pulang hari ini.');
    console.error('Attendance Firestore transaction failed', error);
    fail('internal', 'Data absensi gagal disimpan. Foto sementara dibersihkan; silakan coba lagi.');
  }

  const saved = await attendanceRef.get();
  const timestamp = saved.get(`${type}.ts`);
  if (!timestamp) fail('internal', 'Absensi tersimpan tetapi waktu server belum dapat dibaca. Periksa riwayat sebelum mencoba ulang.');
  return {
    ok: true,
    date,
    type,
    timestampMillis: timestamp.toMillis(),
    distanceM: Math.round(distance * 100) / 100
  };
});
