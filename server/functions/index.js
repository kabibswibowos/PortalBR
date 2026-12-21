'use strict';

const { initializeApp } = require('firebase-admin/app');
const { getFirestore, FieldValue } = require('firebase-admin/firestore');
const { onCall, HttpsError } = require('firebase-functions/v2/https');
const { onSchedule } = require('firebase-functions/v2/scheduler');
const admin = require('firebase-admin');
const { defineSecret } = require('firebase-functions/params');
const { createClient } = require('@supabase/supabase-js');
const { randomUUID, createHash } = require('node:crypto');

initializeApp();
const db = getFirestore();
const SUPABASE_URL = defineSecret('SUPABASE_URL');
const SUPABASE_SERVICE_ROLE_KEY = defineSecret('SUPABASE_SERVICE_ROLE_KEY');
const BUCKET = 'absensi';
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
function weekdayOf(parts) {
  return new Date(`${parts.year}-${parts.month}-${parts.day}T12:00:00+07:00`).getUTCDay();
}
function normalizeShiftLabel(value) {
  const v = String(value || 'normal').trim().toLowerCase().replace(/[ _-]/g, '');
  if (['shift1', '1', 'pagi'].includes(v)) return 'shift1';
  if (['shift2', '2', 'siang', 'sore'].includes(v)) return 'shift2';
  return 'normal';
}
async function resolveDailySchedule(uid, employee, parts) {
  const date = `${parts.year}-${parts.month}-${parts.day}`;
  const weekday = weekdayOf(parts);
  const label = normalizeShiftLabel(employee.shiftLabel || employee.shift || employee.scheduleType);
  const normalStart = employee.workStart || '08:00';
  const normalEnd = employee.workEnd || '16:00';
  const isoWeekday = weekday === 0 ? 7 : weekday;
  const configuredDays = Array.isArray(employee.workDays || employee.workingDays) ? (employee.workDays || employee.workingDays).map(Number).filter(n => n >= 1 && n <= 7) : [];
  const workDay = weekday !== 0 && (configuredDays.length === 0 || configuredDays.includes(isoWeekday));
  if (!workDay) return { date, label, startTime: normalStart, endTime: normalEnd, workDay: false };
  if (label === 'shift1' || label === 'shift2') {
    const pair = weekday === 6
      ? (label === 'shift1' ? ['06:00', '11:30'] : ['11:30', '16:00'])
      : (label === 'shift1' ? ['06:00', '14:00'] : ['14:00', '22:00']);
    return { date, label, startTime: pair[0], endTime: pair[1], workDay: true };
  }
  return { date, label: 'normal', startTime: normalStart,
    endTime: weekday === 5 ? '16:30' : weekday === 6 ? '13:00' : normalEnd, workDay: true };
}
function normalizeTeamPart(value) {
  return String(value || '').normalize('NFKC').trim().toLocaleLowerCase('id-ID').split(/\s+/).filter(Boolean).join(' ');
}
function teamGroupKey(position, workArea, division = '') {
  const parts = [normalizeTeamPart(position), normalizeTeamPart(workArea)];
  if (normalizeTeamPart(division)) parts.push(normalizeTeamPart(division));
  return createHash('sha256').update(parts.join('\x1f')).digest('hex');
}
function jakartaDateTime(date, time) {
  const [y, m, d] = date.split('-').map(Number);
  const [hh, mm] = time.split(':').map(Number);
  return new Date(Date.UTC(y, m - 1, d, hh - 7, mm, 0, 0));
}
function distanceMeters(lat1, lon1, lat2, lon2) {
  const rad = x => x * Math.PI / 180;
  const p1 = rad(lat1), p2 = rad(lat2);
  const dp = rad(lat2 - lat1), dl = rad(lon2 - lon1);
  const a = Math.sin(dp / 2) ** 2 + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) ** 2;
  return 6371000 * 2 * Math.asin(Math.sqrt(a));
}


async function requireHr(request) {
  if (!request.auth) throw new HttpsError('unauthenticated', 'Silakan login terlebih dahulu.');
  const snap = await db.collection('hr_admins').doc(request.auth.uid).get();
  if (!snap.exists || snap.get('active') !== true) {
    throw new HttpsError('permission-denied', 'Akun tidak memiliki hak HR/Admin aktif.');
  }
  return request.auth.uid;
}

function headers() {
  const key = SUPABASE_SERVICE_ROLE_KEY.value();
  return { apikey: key, Authorization: `Bearer ${key}`, 'Content-Type': 'application/json' };
}

async function deleteStorageObjects(paths) {
  const clean = [...new Set(paths.filter(p => typeof p === 'string' && p.trim()).map(p => p.replace(/^\/+/, '')))];
  for (let i = 0; i < clean.length; i += 100) {
    const response = await fetch(`${SUPABASE_URL.value()}/storage/v1/object/${BUCKET}`, {
      method: 'DELETE', headers: headers(), body: JSON.stringify({ prefixes: clean.slice(i, i + 100) })
    });
    if (!response.ok) throw new Error(`Supabase Storage delete gagal (${response.status}): ${await response.text()}`);
  }
  return clean.length;
}

async function listStorage(prefix) {
  const out = []; let offset = 0;
  while (true) {
    const response = await fetch(`${SUPABASE_URL.value()}/storage/v1/object/list/${BUCKET}`, {
      method: 'POST', headers: headers(),
      body: JSON.stringify({ prefix, limit: 100, offset, sortBy: { column: 'name', order: 'asc' } })
    });
    if (!response.ok) throw new Error(`Supabase Storage list gagal (${response.status}): ${await response.text()}`);
    const items = await response.json(); out.push(...items);
    if (items.length < 100) return out;
    offset += 100;
  }
}

async function cleanupOldPhotos(today = new Date()) {
  const jakarta = new Date(today.toLocaleString('en-US', { timeZone: 'Asia/Jakarta' }));
  if (jakarta.getDate() < 10) return 0;
  const current = `${jakarta.getFullYear()}-${String(jakarta.getMonth() + 1).padStart(2, '0')}`;
  let deleted = 0;
  for (const root of ['attendance', 'attempts']) {
    const folders = (await listStorage(root)).filter(x => x.id == null).map(x => x.name)
      .filter(x => /^\d{4}-\d{2}$/.test(x) && x < current).sort();
    for (const month of folders) {
      const files = (await listStorage(`${root}/${month}`)).filter(x => x.id != null)
        .map(x => `${root}/${month}/${x.name}`);
      deleted += await deleteStorageObjects(files);
    }
  }
  await db.collection('config').doc('cleanup').set({
    lastRun: current, deleted, at: admin.firestore.FieldValue.serverTimestamp()
  }, { merge: true });
  return deleted;
}


// Pelamar menjawab melalui respondToInterview pada backend/functions.

// Pelamar hanya dapat mengonfirmasi undangan miliknya sendiri.
exports.respondToInterview = onCall({ region: 'asia-southeast1' }, async request => {
  if (!request.auth) fail('unauthenticated', 'Silakan login terlebih dahulu.');
  const response = String(request.data?.response || '');
  if (!['attending', 'cannot_attend'].includes(response)) fail('invalid-argument', 'Jawaban interview tidak valid.');
  const ref = db.collection('employees').doc(request.auth.uid);
  await db.runTransaction(async tx => {
    const snap = await tx.get(ref);
    if (!snap.exists) fail('not-found', 'Pendaftaran tidak ditemukan.');
    const d = snap.data();
    if (d.status !== 'invited' || !d.interviewAt) fail('failed-precondition', 'Tidak ada undangan interview aktif.');
    if (d.interviewAt.toMillis() < Date.now() - 24 * 60 * 60 * 1000) fail('failed-precondition', 'Jadwal interview sudah lewat. Hubungi HR.');
    tx.update(ref, { interviewResponse: response, interviewRespondedAt: FieldValue.serverTimestamp(),
      faceEnrollmentUntil: FieldValue.delete() });
  });
  return { ok: true, response };
});

// Upload dokumen privat dilakukan server; kunci service-role tidak pernah berada di APK.
exports.uploadEmployeeFile = onCall({
  region: 'asia-southeast1', timeoutSeconds: 60, memory: '512MiB',
  secrets: [SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY]
}, async request => {
  if (!request.auth) fail('unauthenticated', 'Silakan login kembali.');
  const uid = request.auth.uid;
  const d = request.data || {};
  const path = typeof d.path === 'string' ? d.path : '';
  const contentType = String(d.contentType || '');
  const encoded = typeof d.fileBase64 === 'string' ? d.fileBase64 : '';
  const allowedPath = new RegExp(`^(?:ktp|master)/${uid}_[A-Za-z0-9-]+\\.jpg$`).test(path)
    || new RegExp(`^(?:absences|late_permissions)/\\d{4}-\\d{2}/${uid}_[A-Za-z0-9-]+\\.jpg$`).test(path);
  if (!allowedPath || contentType !== 'image/jpeg' || !encoded || encoded.length > 2_900_000)
    fail('invalid-argument', 'Path atau format dokumen tidak valid.');
  const bytes = Buffer.from(encoded, 'base64');
  if (!bytes.length || bytes.length > 2 * 1024 * 1024 || bytes[0] !== 0xff || bytes[1] !== 0xd8 || bytes[2] !== 0xff)
    fail('invalid-argument', 'File harus JPEG dan maksimal 2 MB.');
  const employeeSnap = await db.collection('employees').doc(uid).get();
  const prefix = path.split('/')[0];
  if (prefix === 'ktp' && employeeSnap.exists) fail('failed-precondition', 'Dokumen KTP hanya dapat diunggah saat pendaftaran awal.');
  if (prefix === 'master' && (!employeeSnap.exists || employeeSnap.get('status') !== 'invited'))
    fail('permission-denied', 'Pendaftaran wajah belum dibuka HR.');
  if (['absences', 'late_permissions'].includes(prefix) && (!employeeSnap.exists || employeeSnap.get('status') !== 'active'))
    fail('permission-denied', 'Hanya karyawan aktif yang dapat mengunggah lampiran.');
  const supabase = createClient(SUPABASE_URL.value(), SUPABASE_SERVICE_ROLE_KEY.value(), {
    auth: { persistSession: false, autoRefreshToken: false }
  });
  const { error } = await supabase.storage.from(BUCKET).upload(path, bytes, {
    contentType: 'image/jpeg', upsert: false
  });
  if (error) { console.error('Private employee upload failed', error.message); fail('internal', 'Dokumen gagal disimpan.'); }
  return { ok: true, path };
});

exports.getMyMasterPhotoUrl = onCall({
  region: 'asia-southeast1', secrets: [SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY]
}, async request => {
  if (!request.auth) fail('unauthenticated', 'Silakan login kembali.');
  const uid = request.auth.uid;
  const snap = await db.collection('employees').doc(uid).get();
  const path = snap.exists ? String(snap.get('masterPhoto') || '') : '';
  if (!path.startsWith(`master/${uid}_`) || !path.endsWith('.jpg'))
    fail('not-found', 'Foto profil belum tersedia.');
  const supabase = createClient(SUPABASE_URL.value(), SUPABASE_SERVICE_ROLE_KEY.value(), {
    auth: { persistSession: false, autoRefreshToken: false }
  });
  const { data, error } = await supabase.storage.from(BUCKET).createSignedUrl(path, 3600);
  if (error || !data?.signedUrl) fail('internal', 'Foto profil belum dapat ditampilkan.');
  return { url: data.signedUrl, expiresIn: 3600 };
});

exports.cleanupUnreferencedPhoto = onCall({
  region: 'asia-southeast1',
  timeoutSeconds: 30,
  secrets: [SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY]
}, async request => {
  if (!request.auth) fail('unauthenticated', 'Silakan login kembali.');
  const uid = request.auth.uid;
  const path = request.data?.path;
  const ownPath = typeof path === 'string' && path.length <= 512 && path.endsWith('.jpg') && (
    path.startsWith(`ktp/${uid}_`) || path.startsWith(`master/${uid}_`) ||
    new RegExp(`^(?:absences|late_permissions)/\\d{4}-\\d{2}/${uid}_[A-Za-z0-9-]+\\.jpg$`).test(path)
  );
  if (!ownPath) fail('invalid-argument', 'Referensi foto tidak valid.');
  const employeeSnap = await db.collection('employees').doc(uid).get();
  const employee = employeeSnap.exists ? employeeSnap.data() : {};
  if (employee.ktpPhoto === path || employee.masterPhoto === path) return { ok: true, deleted: false, referenced: true };
  const collectionName = path.startsWith('absences/') ? 'absences' : path.startsWith('late_permissions/') ? 'late_permissions' : null;
  if (collectionName) {
    const field = collectionName === 'absences' ? 'certificate' : 'photo';
    const refs = await db.collection(collectionName).where('uid', '==', uid).where(field, '==', path).limit(1).get();
    if (!refs.empty) return { ok: true, deleted: false, referenced: true };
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
  // Geofence hanya untuk absen masuk. Absen pulang tetap merekam GPS dan
  // memeriksa akurasi, tetapi tidak boleh gagal hanya karena karyawan sudah di luar kantor.
  if (type === 'checkIn' && distance > radius) fail('permission-denied', `Lokasi berada ${Math.round(distance)} m dari kantor, di luar radius ${Math.round(radius)} m.`);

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
  let dailySchedule = await resolveDailySchedule(uid, employee, parts);
  if (!dailySchedule.workDay && type === 'checkIn') fail('failed-precondition', 'Hari ini merupakan hari libur. Absensi masuk tidak tersedia.');

  if (typeof d.requestId !== 'string' || !/^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(d.requestId)) {
    fail('invalid-argument', 'Identitas permintaan absensi tidak valid.');
  }

  const attendanceId = `${uid}_${dateKey}`;
  const attendanceRef = db.collection('attendance').doc(attendanceId);
  const before = await attendanceRef.get();
  if (type === 'checkOut' && before.exists) {
    const savedSchedule = before.get('schedule');
    if (savedSchedule && savedSchedule.startTime && savedSchedule.endTime) {
      dailySchedule = {
        date, label: normalizeShiftLabel(savedSchedule.label),
        startTime: savedSchedule.startTime, endTime: savedSchedule.endTime,
        workDay: savedSchedule.workDay !== false
      };
    }
  }
  const priorEntry = before.get(type);
  if (priorEntry && priorEntry.requestId === d.requestId && priorEntry.ts) {
    return { ok: true, date, type, timestampMillis: priorEntry.ts.toMillis(), distanceM: priorEntry.distanceM || 0, replay: true };
  }
  if (type === 'checkIn' && before.exists && before.get('checkIn')) fail('already-exists', 'Anda sudah absen masuk hari ini.');
  if (type === 'checkOut' && (!before.exists || !before.get('checkIn'))) fail('failed-precondition', 'Anda belum absen masuk hari ini.');
  if (type === 'checkOut' && before.get('checkOut')) fail('already-exists', 'Anda sudah absen pulang hari ini.');

  let overtimeRef = null;
  let approvedOvertime = null;
  if (type === 'checkOut') {
    const dailyWorkEnd = dailySchedule.endTime;
    const workEnd = timeMinutes(dailyWorkEnd);
    if (workEnd === null) fail('failed-precondition', 'Jadwal pulang karyawan belum valid. Hubungi HR.');
    if (minute < workEnd) {
      const early = await db.collection('absences').where('uid', '==', uid)
        .where('date', '==', date).where('status', '==', 'approved').limit(20).get();
      const allowed = early.docs.some(doc => {
        const row = doc.data();
        return String(row.category || '').toLowerCase() === 'izin pulang lebih cepat'
          || String(row.type || '').toLowerCase() === 'izin pulang lebih cepat';
      });
      if (!allowed) fail('permission-denied', `Absen pulang sebelum pukul ${dailyWorkEnd} memerlukan persetujuan HRD untuk Izin Pulang Lebih Cepat.`);
    }
    overtimeRef = db.collection('overtimes').doc(`${uid}_${dateKey}`);
    const overtimeSnap = await overtimeRef.get();
    if (overtimeSnap.exists && ['approved', 'hr_pending', 'hr_confirmed'].includes(overtimeSnap.get('status'))) {
      approvedOvertime = overtimeSnap.data();
      const endMinute = timeMinutes(approvedOvertime.endTime || '');
      if (endMinute === null) fail('failed-precondition', 'Jam selesai lembur belum valid. Hubungi Mandor/HR.');
      if (minute < endMinute - 5) fail('failed-precondition', `Absen pulang lembur baru aktif 5 menit sebelum pukul ${approvedOvertime.endTime} WIB.`);
    }
  }

  if (type === 'checkIn') {
    // Jendela kebijakan lama digeser mengikuti jam masuk jadwal aktif.
    const shiftStartMinute = timeMinutes(dailySchedule.startTime);
    if (shiftStartMinute === null) fail('failed-precondition', 'Jadwal masuk karyawan belum valid. Hubungi HR.');
    const blockedFrom = shiftStartMinute + 6;
    const permissionFrom = shiftStartMinute + 31;
    if (minute >= blockedFrom && minute < permissionFrom) {
      const last = permissionFrom - 1;
      fail('failed-precondition', `Absensi masuk dinonaktifkan ${dailySchedule.startTime}–${String(Math.floor(last / 60)).padStart(2,'0')}:${String(last % 60).padStart(2,'0')} WIB.`);
    }
    if (minute >= permissionFrom) {
      const permissions = await db.collection('late_permissions')
        .where('uid', '==', uid).where('date', '==', date).where('status', '==', 'approved').limit(10).get();
      const allowed = permissions.docs.map(doc => {
        const data = doc.data();
        return timeMinutes(data.allowedTime || data.requestedTime);
      }).filter(v => v !== null);
      if (!allowed.some(v => minute >= v)) {
        fail('permission-denied', `Absensi setelah batas keterlambatan jadwal (${dailySchedule.startTime}) memerlukan izin terlambat HRD yang disetujui.`);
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
    validation: 'server-v2',
    scheduleStart: dailySchedule.startTime, scheduleEnd: dailySchedule.endTime, scheduleLabel: dailySchedule.label
  };

  try {
    const transactionResult = await db.runTransaction(async tx => {
      const latestEmployee = await tx.get(employeeRef);
      const current = await tx.get(attendanceRef);
      const overtimeCurrent = (type === 'checkOut' && overtimeRef) ? await tx.get(overtimeRef) : null;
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
          schedule: { label: dailySchedule.label, startTime: dailySchedule.startTime, endTime: dailySchedule.endTime, workDay: dailySchedule.workDay },
          checkIn: entry
        }, { merge: true });
      } else {
        if (!current.exists || !current.get('checkIn')) throw new Error('MISSING_CHECK_IN');
        if (current.get('checkOut')) throw new Error('ALREADY_CHECKED_OUT');
        tx.update(attendanceRef, { checkOut: entry });
        if (overtimeCurrent && overtimeCurrent.exists && ['approved', 'hr_pending', 'hr_confirmed'].includes(overtimeCurrent.get('status'))) {
          const standalone = ['hr_pending', 'hr_confirmed'].includes(overtimeCurrent.get('status'));
          const alreadyHrConfirmed = overtimeCurrent.get('status') === 'hr_confirmed';
          const approvedEndMinute = timeMinutes(overtimeCurrent.get('endTime') || '');
          if (approvedEndMinute === null || minute < approvedEndMinute - 5) throw new Error('OVERTIME_TOO_EARLY');
          tx.update(overtimeRef, { endAt: FieldValue.serverTimestamp(), status: standalone ? (alreadyHrConfirmed ? 'completed_hr_confirmed' : 'completed_pending_hr') : 'completed', attendanceId });
        } else if (approvedOvertime) {
          throw new Error('OVERTIME_STATE_CHANGED');
        }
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
    if (error.message === 'OVERTIME_STATE_CHANGED') fail('aborted', 'Status lembur berubah saat absensi diproses. Muat ulang lalu coba lagi.');
    if (error.message === 'OVERTIME_TOO_EARLY') fail('failed-precondition', 'Absen pulang lembur baru aktif 5 menit sebelum jam selesai yang disetujui Mandor.');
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


// ===== HR Portal: alur rekrutmen, aktivasi, ID karyawan, dan retensi =====
exports.scheduleInterview = onCall({ region: 'asia-southeast1' }, async request => {
  await requireHr(request);
  const uid = String(request.data?.uid || '');
  const millis = Number(request.data?.interviewAtMillis);
  const note = String(request.data?.note || '').trim();
  if (!uid || !Number.isFinite(millis) || millis <= Date.now() || !note)
    throw new HttpsError('invalid-argument', 'UID, jadwal masa depan, dan lokasi/catatan wajib diisi.');
  const ref = db.collection('employees').doc(uid);
  const snap = await ref.get();
  if (!snap.exists) throw new HttpsError('not-found', 'Data pendaftar tidak ditemukan.');
  const status = snap.get('status');
  const response = snap.get('interviewResponse');
  if (!(status === 'pending' || (status === 'invited' && response === 'cannot_attend')))
    throw new HttpsError('failed-precondition', 'Pendaftar harus pending atau meminta penjadwalan ulang.');
  await ref.update({ status: 'invited', interviewAt: admin.firestore.Timestamp.fromMillis(millis),
    interviewNote: note, interviewResponse: 'pending', interviewRespondedAt: admin.firestore.FieldValue.delete(),
    faceEnrollmentUntil: admin.firestore.FieldValue.delete() });
  return { ok: true };
});

exports.openFaceEnrollment = onCall({ region: 'asia-southeast1' }, async request => {
  await requireHr(request);
  const uid = String(request.data?.uid || '');
  if (!uid) throw new HttpsError('invalid-argument', 'UID pendaftar wajib diisi.');
  const ref = db.collection('employees').doc(uid);
  const until = await db.runTransaction(async tx => {
    const snap = await tx.get(ref);
    if (!snap.exists) throw new HttpsError('not-found', 'Data pendaftar tidak ditemukan.');
    const d = snap.data();
    if (d.status !== 'invited' || d.interviewResponse !== 'attending')
      throw new HttpsError('failed-precondition', 'Pendaftar harus mengonfirmasi hadir terlebih dahulu.');
    if (!d.interviewAt || d.interviewAt.toMillis() > Date.now())
      throw new HttpsError('failed-precondition', 'Pendaftaran wajah hanya dapat dibuka saat jadwal interview tiba.');
    if (d.faceEmbedding || d.masterPhoto || d.faceRegisteredAt)
      throw new HttpsError('already-exists', 'Data wajah sudah tersedia.');
    const expires = admin.firestore.Timestamp.fromMillis(Date.now() + 2 * 60 * 60 * 1000);
    tx.update(ref, { faceEnrollmentUntil: expires });
    return expires.toMillis();
  });
  return { ok: true, faceEnrollmentUntilMillis: until };
});

exports.activateApplicant = onCall({ region: 'asia-southeast1' }, async request => {
  await requireHr(request);
  const uid = String(request.data?.uid || '');
  const position = String(request.data?.position || '').trim();
  const workArea = String(request.data?.workArea || '').trim();
  const workStart = String(request.data?.workStart || '');
  const workEnd = String(request.data?.workEnd || '');
  const validTime = v => /^(?:[01]\d|2[0-3]):[0-5]\d$/.test(v);
  if (!uid || !position || !validTime(workStart) || !validTime(workEnd))
    throw new HttpsError('invalid-argument', 'Jabatan, area kerja, dan jam kerja HH:mm wajib diisi.');
  const ref = db.collection('employees').doc(uid);
  await db.runTransaction(async tx => {
    const snap = await tx.get(ref);
    if (!snap.exists) throw new HttpsError('not-found', 'Data pendaftar tidak ditemukan.');
    const d = snap.data();
    if (d.status !== 'face_ready' || !d.faceEmbedding || !d.masterPhoto)
      throw new HttpsError('failed-precondition', 'Aktivasi hanya setelah wajah berhasil diregistrasi.');
    tx.update(ref, { status: 'active', position, workArea, workStart, workEnd,
      faceEnrollmentUntil: admin.firestore.FieldValue.delete(), activatedAt: admin.firestore.FieldValue.serverTimestamp(),
      activatedBy: request.auth.uid });
  });
  return { ok: true };
});

exports.createEmployeeId = onCall({ region: 'asia-southeast1', maxInstances: 10 }, async request => {
  await requireHr(request);
  const uid = String(request.data?.uid || '');
  if (!uid || uid.length > 128) throw new HttpsError('invalid-argument', 'UID karyawan tidak valid.');
  const crypto = require('node:crypto');
  const employeeRef = db.collection('employees').doc(uid);
  for (let attempt = 0; attempt < 100; attempt++) {
    const result = await db.runTransaction(async tx => {
      const empSnap = await tx.get(employeeRef);
      if (!empSnap.exists) throw new HttpsError('not-found', 'Data karyawan tidak ditemukan.');
      const emp = empSnap.data();
      if (emp.employeeId) return { employeeId: emp.employeeId, created: false };
      const letters = String(emp.position || '').toUpperCase().replace(/[^A-Z]/g, '').slice(0, 2);
      if (letters.length !== 2) throw new HttpsError('failed-precondition', 'Jabatan harus memiliki minimal dua huruf.');
      if (emp.status !== 'active') throw new HttpsError('failed-precondition', 'ID hanya dapat dibuat untuk karyawan aktif.');
      const employeeId = `BR${letters}-${String(crypto.randomInt(0, 1000000)).padStart(6, '0')}`;
      const registryRef = db.collection('employee_ids').doc(employeeId);
      const registry = await tx.get(registryRef);
      if (registry.exists) return { collision: true };
      tx.create(registryRef, { uid, employeeId, createdAt: admin.firestore.FieldValue.serverTimestamp(), createdBy: request.auth.uid });
      tx.update(employeeRef, { employeeId, employeeIdCreatedAt: admin.firestore.FieldValue.serverTimestamp(), employeeIdCreatedBy: request.auth.uid });
      return { employeeId, created: true };
    });
    if (!result.collision) return { ok: true, ...result };
  }
  throw new HttpsError('resource-exhausted', 'Tidak berhasil mendapatkan nomor ID unik. Coba kembali.');
});

exports.rejectApplicant = onCall({ secrets: [SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY], region: 'asia-southeast1' }, async request => {
  await requireHr(request);
  const uid = String(request.data?.uid || '');
  if (!uid) throw new HttpsError('invalid-argument', 'UID pendaftar wajib diisi.');
  const ref = db.collection('employees').doc(uid);
  const snap = await ref.get();
  if (!snap.exists) throw new HttpsError('not-found', 'Data pendaftar tidak ditemukan.');
  const data = snap.data();
  if (data.status !== 'pending') throw new HttpsError('failed-precondition', 'Hanya pendaftar pending yang dapat ditolak.');
  const paths = [data.ktpPhoto, data.masterPhoto, `master/${uid}.jpg`].filter(Boolean);
  await deleteStorageObjects(paths);
  // Hapus seluruh data pendaftaran; tidak membuat tombstone atau menyimpan data pribadi.
  await ref.delete();
  return { ok: true };
});

exports.resetEmployeeFace = onCall({ secrets: [SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY], region: 'asia-southeast1' }, async request => {
  await requireHr(request);
  const uid = String(request.data?.uid || '');
  if (!uid) throw new HttpsError('invalid-argument', 'UID karyawan wajib diisi.');
  const ref = db.collection('employees').doc(uid);
  const snap = await ref.get();
  if (!snap.exists) throw new HttpsError('not-found', 'Data karyawan tidak ditemukan.');
  const masterPhoto = snap.get('masterPhoto');
  await ref.update({
    status: 'invited', faceEmbedding: FieldValue.delete(), masterPhoto: FieldValue.delete(),
    faceConsentAt: FieldValue.delete(), faceConsentVersion: FieldValue.delete(),
    faceRegisteredAt: FieldValue.delete(), spoofScoreAtRegister: FieldValue.delete()
  });
  if (masterPhoto) await deleteStorageObjects([masterPhoto]);
  return { ok: true, profilePreserved: true };
});

exports.purgeOldPhotos = onSchedule({
  schedule: '0 2 10 * *', timeZone: 'Asia/Jakarta', region: 'asia-southeast1',
  secrets: [SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY]
}, async () => { await cleanupOldPhotos(); });

exports.runPhotoPurgeNow = onCall({ secrets: [SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY], region: 'asia-southeast1' }, async request => {
  await requireHr(request);
  const deleted = await cleanupOldPhotos();
  return { deleted };
});


// Token FCM Mandor disimpan pada profil akun agar pengajuan baru dapat diberitahukan walau aplikasi tidak sedang terbuka.
exports.registerManagerDeviceToken = onCall({ region: 'asia-southeast1' }, async request => {
  if (!request.auth) fail('unauthenticated', 'Silakan login terlebih dahulu.');
  const token = String(request.data?.token || '').trim();
  if (!token || token.length > 4096) fail('invalid-argument', 'Token perangkat tidak valid.');
  const ref = db.collection('employees').doc(request.auth.uid);
  const snap = await ref.get();
  if (!snap.exists || snap.get('status') !== 'active' || snap.get('isCoordinator') !== true)
    fail('permission-denied', 'Pendaftaran notifikasi hanya untuk Mandor aktif.');
  await ref.set({ managerFcmToken: token, managerFcmTokenUpdatedAt: FieldValue.serverTimestamp() }, { merge: true });
  return { ok: true };
});

// Pengajuan lembur: anggota tim menunggu Mandor; karyawan mandiri langsung tercatat untuk HR.
exports.submitOvertimeRequest = onCall({ region: 'asia-southeast1', timeoutSeconds: 30 }, async request => {
  if (!request.auth) fail('unauthenticated', 'Silakan login kembali.');
  const uid = request.auth.uid;
  const reason = String(request.data?.reason || '').trim();
  const endTime = String(request.data?.endTime || '').trim();
  if (!reason) fail('invalid-argument', 'Pekerjaan wajib diisi.');
  const endMinute = timeMinutes(endTime);
  if (endMinute === null) fail('invalid-argument', 'Jam selesai lembur harus HH:mm.');
  const empSnap = await db.collection('employees').doc(uid).get();
  if (!empSnap.exists || empSnap.get('status') !== 'active') fail('permission-denied', 'Akun karyawan belum aktif.');
  const emp = empSnap.data();
  const parts = localParts();
  let dailySchedule = await resolveDailySchedule(uid, emp, parts);
  const todayKey = `${parts.year}${parts.month}${parts.day}`;
  const todayAttendance = await db.collection('attendance').doc(`${uid}_${todayKey}`).get();
  const savedSchedule = todayAttendance.exists ? todayAttendance.get('schedule') : null;
  if (savedSchedule && savedSchedule.startTime && savedSchedule.endTime) {
    dailySchedule = {
      date: `${parts.year}-${parts.month}-${parts.day}`,
      label: normalizeShiftLabel(savedSchedule.label),
      startTime: savedSchedule.startTime, endTime: savedSchedule.endTime,
      workDay: savedSchedule.workDay !== false
    };
  }
  if (!dailySchedule.workDay) fail('failed-precondition', 'Hari ini merupakan hari libur. Pengajuan lembur tidak tersedia.');
  const dailyWorkEnd = dailySchedule.endTime;
  const workEnd = timeMinutes(dailyWorkEnd);
  if (workEnd === null || endMinute <= workEnd) fail('invalid-argument', 'Jam selesai lembur harus setelah jadwal pulang.');
  const date = `${parts.year}-${parts.month}-${parts.day}`;
  const minute = Number(parts.hour) * 60 + Number(parts.minute);
  if (minute < workEnd) fail('failed-precondition', `Pengajuan lembur baru tersedia setelah jadwal pulang pukul ${dailyWorkEnd}.`);
  const division = emp.division || emp.divisionName || '';
  const groupKey = teamGroupKey(emp.position, emp.workArea || emp.jobSection, division);
  const groupSnap = await db.collection('team_groups').doc(groupKey).get();
  let coordinatorUid = groupSnap.exists ? String(groupSnap.get('coordinatorUid') || '') : '';
  if (coordinatorUid) {
    const managerSnap = await db.collection('employees').doc(coordinatorUid).get();
    if (!managerSnap.exists || managerSnap.get('status') !== 'active' || managerSnap.get('isCoordinator') !== true) coordinatorUid = '';
  }
  // Mandor yang mengajukan lembur sendiri diperlakukan sebagai karyawan mandiri.
  if (coordinatorUid === uid) coordinatorUid = '';
  const hasManager = Boolean(coordinatorUid);
  const id = `${uid}_${date.replace(/-/g, '')}`;
  const ref = db.collection('overtimes').doc(id);
  const initialStatus = hasManager ? 'pending' : 'hr_pending';
  await db.runTransaction(async tx => {
    const [old, latestAttendance] = await Promise.all([tx.get(ref), tx.get(db.collection('attendance').doc(`${uid}_${todayKey}`))]);
    if (latestAttendance.exists && latestAttendance.get('checkOut'))
      throw new HttpsError('failed-precondition', 'Anda sudah absen pulang. Pengajuan lembur tidak dapat dibuat.');
    if (old.exists && ['pending', 'approved', 'active', 'hr_pending', 'completed_pending_hr'].includes(old.get('status')))
      throw new HttpsError('already-exists', 'Pengajuan/sesi lembur hari ini sudah ada.');
    tx.set(ref, {
      uid, name: emp.name || '', position: emp.position || '', workArea: emp.workArea || emp.jobSection || '',
      division: String(division || ''), teamGroupKey: groupKey, managerUid: coordinatorUid,
      approvalRoute: hasManager ? 'mandor' : 'hr_standalone',
      date, reason, endTime, status: initialStatus,
      requestedAt: FieldValue.serverTimestamp(),
      startAt: hasManager ? null : FieldValue.serverTimestamp(), endAt: null,
      createdAt: FieldValue.serverTimestamp()
    });
  });
  if (hasManager) {
    try {
      const managerSnap = await db.collection('employees').doc(coordinatorUid).get();
      const token = managerSnap.get('managerFcmToken');
      if (token) await admin.messaging().send({
        token,
        notification: { title: 'Pengajuan lembur tim', body: `${emp.name || 'Karyawan'} mengajukan lembur sampai ${endTime}.` },
        data: { type: 'overtime_request', overtimeId: id, date }
      });
    } catch (err) { console.error('Mandor overtime notification failed', err.message); }
  }
  return { ok: true, status: initialStatus, managerUid: coordinatorUid, date, endTime };
});

// Mandor hanya menerima permintaan dari kelompok yang benar-benar ditugaskan kepadanya.
exports.getMyMandorOvertimes = onCall({ region: 'asia-southeast1' }, async request => {
  if (!request.auth) fail('unauthenticated', 'Silakan login terlebih dahulu.');
  const uid = request.auth.uid;
  const emp = await db.collection('employees').doc(uid).get();
  if (!emp.exists || emp.get('status') !== 'active' || emp.get('isCoordinator') !== true)
    fail('permission-denied', 'Akun ini bukan Mandor/Koordinator aktif.');
  const snap = await db.collection('overtimes').where('managerUid', '==', uid).where('status', '==', 'pending').limit(200).get();
  return { rows: snap.docs.map(doc => ({ ...doc.data(), _id: doc.id })) };
});

exports.reviewOvertimeRequest = onCall({ region: 'asia-southeast1', timeoutSeconds: 30 }, async request => {
  if (!request.auth) fail('unauthenticated', 'Silakan login terlebih dahulu.');
  const uid = request.auth.uid;
  const id = String(request.data?.id || '').trim();
  const decision = String(request.data?.decision || '').trim();
  if (!id || !['approved', 'rejected'].includes(decision)) fail('invalid-argument', 'Pengajuan atau keputusan tidak valid.');
  const manager = await db.collection('employees').doc(uid).get();
  if (!manager.exists || manager.get('status') !== 'active' || manager.get('isCoordinator') !== true)
    fail('permission-denied', 'Hanya Mandor/Koordinator aktif yang dapat memberi keputusan.');
  const ref = db.collection('overtimes').doc(id);
  await db.runTransaction(async tx => {
    const snap = await tx.get(ref);
    if (!snap.exists || snap.get('managerUid') !== uid) throw new HttpsError('permission-denied', 'Pengajuan ini bukan tanggung jawab Anda.');
    if (snap.get('status') !== 'pending') throw new HttpsError('failed-precondition', 'Pengajuan sudah diproses.');
    const employeeRef = db.collection('employees').doc(String(snap.get('uid') || ''));
    const employeeSnap = await tx.get(employeeRef);
    if (!employeeSnap.exists || employeeSnap.get('status') !== 'active')
      throw new HttpsError('failed-precondition', 'Status karyawan pengaju sudah berubah.');
    const dateKey = String(snap.get('date') || '').replace(/-/g, '');
    const attendanceSnap = await tx.get(db.collection('attendance').doc(`${snap.get('uid')}_${dateKey}`));
    if (attendanceSnap.exists && attendanceSnap.get('checkOut'))
      throw new HttpsError('failed-precondition', 'Karyawan sudah absen pulang. Pengajuan lembur tidak dapat disetujui.');
    const division = employeeSnap.get('division') || employeeSnap.get('divisionName') || '';
    const groupKey = teamGroupKey(employeeSnap.get('position'), employeeSnap.get('workArea') || employeeSnap.get('jobSection'), division);
    if (groupKey !== snap.get('teamGroupKey')) throw new HttpsError('failed-precondition', 'Kelompok kerja karyawan sudah berubah. Muat ulang pengajuan.');
    const groupSnap = await tx.get(db.collection('team_groups').doc(groupKey));
    if (!groupSnap.exists || groupSnap.get('coordinatorUid') !== uid) throw new HttpsError('permission-denied', 'Anda bukan lagi Mandor aktif kelompok kerja ini.');
    const updates = { status: decision, reviewedAt: FieldValue.serverTimestamp(), reviewedBy: uid };
    if (decision === 'approved') {
      updates.startAt = FieldValue.serverTimestamp();
      updates.scheduledEndAt = admin.firestore.Timestamp.fromDate(jakartaDateTime(snap.get('date'), snap.get('endTime')));
    }
    tx.update(ref, updates);
  });
  return { ok: true, status: decision };
});

exports.submitPermissionRequest = onCall({ region: 'asia-southeast1', timeoutSeconds: 30, maxInstances: 30 }, async request => {
  if (!request.auth) fail('unauthenticated', 'Silakan login kembali.');
  const uid = request.auth.uid;
  const d = request.data || {};
  const type = String(d.type || '');
  const date = String(d.date || '');
  const reason = String(d.reason || '').trim();
  if (!['late', 'absence'].includes(type)) fail('invalid-argument', 'Jenis pengajuan tidak valid.');
  if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) fail('invalid-argument', 'Tanggal pengajuan tidak valid.');
  if (!reason || reason.length > 2000) fail('invalid-argument', 'Alasan wajib diisi (maksimal 2.000 karakter).');
  const employeeRef = db.collection('employees').doc(uid);
  const lockRef = db.collection('permission_request_locks').doc(`${uid}_${date.replace(/-/g, '')}`);
  const employeeSnap = await employeeRef.get();
  if (!employeeSnap.exists || employeeSnap.get('status') !== 'active')
    fail('permission-denied', 'Hanya karyawan aktif yang dapat mengajukan izin.');
  const employee = employeeSnap.data();

  let payload;
  if (type === 'late') {
    const requestedTime = String(d.requestedTime || '');
    if (timeMinutes(requestedTime) == null) fail('invalid-argument', 'Waktu yang diminta tidak valid.');
    const photo = d.photo == null ? null : String(d.photo);
    if (photo && !new RegExp(`^late_permissions/\\d{4}-\\d{2}/${uid}_[A-Za-z0-9-]+\\.jpg$`).test(photo)) fail('invalid-argument', 'Path lampiran keterlambatan tidak valid.');
    payload = { uid, name: employee.name || '', position: employee.position || '', date,
      reason, requestedTime, allowedTime: null, status: 'pending', photo,
      ts: FieldValue.serverTimestamp() };
  } else {
    const endDate = String(d.endDate || date);
    const category = String(d.category || '');
    if (!/^\d{4}-\d{2}-\d{2}$/.test(endDate) || endDate < date)
      fail('invalid-argument', 'Rentang tanggal pengajuan tidak valid.');
    if (!['Tidak Masuk', 'Cuti', 'Izin Pulang Lebih Cepat'].includes(category)) fail('invalid-argument', 'Kategori pengajuan tidak valid.');
    if (category === 'Izin Pulang Lebih Cepat' && endDate !== date) fail('invalid-argument', 'Izin pulang lebih cepat hanya berlaku untuk satu tanggal.');
    const certificate = d.certificate == null ? null : String(d.certificate);
    if (certificate && !new RegExp(`^absences/\\d{4}-\\d{2}/${uid}_[A-Za-z0-9-]+\\.jpg$`).test(certificate)) fail('invalid-argument', 'Path lampiran izin tidak valid.');
    payload = { uid, name: employee.name || '', date, startDate: date, endDate,
      reason, category, status: 'pending', ts: FieldValue.serverTimestamp() };
    if (certificate) payload.certificate = certificate;
  }

  const collectionName = type === 'late' ? 'late_permissions' : 'absences';
  const requestRef = db.collection(collectionName).doc();
  await db.runTransaction(async tx => {
    const lockSnap = await tx.get(lockRef);
    if (lockSnap.exists && lockSnap.get('status') === 'pending') {
      // Sinkronkan juga keputusan dari Desktop HR versi lama yang belum memperbarui lock.
      const oldCollection = lockSnap.get('collection');
      const oldRequestId = lockSnap.get('requestId');
      if (typeof oldCollection === 'string' && typeof oldRequestId === 'string') {
        const oldRequest = await tx.get(db.collection(oldCollection).doc(oldRequestId));
        if (oldRequest.exists && oldRequest.get('status') === 'pending')
          fail('already-exists', 'Pengajuan izin pada tanggal ini masih menunggu persetujuan HR. Anda tidak dapat mengirim pengajuan kedua.');
      } else {
        fail('already-exists', 'Pengajuan izin pada tanggal ini masih menunggu persetujuan HR. Anda tidak dapat mengirim pengajuan kedua.');
      }
    }

    // Cegah duplikasi dari versi aplikasi lama yang masih memakai ID bertimestamp.
    const [oldLate, oldAbsences] = await Promise.all([
      tx.get(db.collection('late_permissions').where('uid', '==', uid)),
      tx.get(db.collection('absences').where('uid', '==', uid))
    ]);
    const requestEndDate = type === 'absence' ? payload.endDate : date;
    const pendingLate = oldLate.docs.some(x => x.get('status') === 'pending'
      && String(x.get('date') || '') >= date && String(x.get('date') || '') <= requestEndDate);
    const pendingAbsence = oldAbsences.docs.some(x => {
      if (x.get('status') !== 'pending') return false;
      const oldStart = x.get('startDate') || x.get('date') || '';
      const oldEnd = x.get('endDate') || x.get('date') || oldStart;
      return String(oldStart) <= requestEndDate && String(oldEnd) >= date;
    });
    if (pendingLate || pendingAbsence)
      fail('already-exists', 'Masih ada pengajuan izin pada tanggal ini yang menunggu persetujuan HR.');

    tx.create(requestRef, payload);
    tx.set(lockRef, { uid, date, status: 'pending', requestType: type,
      collection: collectionName, requestId: requestRef.id,
      createdAt: FieldValue.serverTimestamp(), updatedAt: FieldValue.serverTimestamp() });
  });
  return { ok: true, requestId: requestRef.id, status: 'pending' };
});
