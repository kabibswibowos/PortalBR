'use strict';

const { initializeApp } = require('firebase-admin/app');
const { getFirestore, FieldValue } = require('firebase-admin/firestore');
const { onCall, HttpsError } = require('firebase-functions/v2/https');
const { onSchedule } = require('firebase-functions/v2/scheduler');
const { onDocumentCreated, onDocumentUpdated } = require('firebase-functions/v2/firestore');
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
  await deleteStorageObjects([snap.get('masterPhoto'), `master/${uid}.jpg`]);
  await ref.delete(); // Riwayat absensi Firestore sengaja tidak dihapus.
  return { ok: true };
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


// Pengajuan izin/cuti: satu permintaan aktif per karyawan per tanggal.
// Semua pembuatan dilakukan di server agar beberapa ketukan/permintaan paralel
// tidak menghasilkan dokumen persetujuan ganda.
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
    const photo = typeof d.photo === 'string' && d.photo.length <= 512 ? d.photo : null;
    payload = { uid, name: employee.name || '', position: employee.position || '', date,
      reason, requestedTime, allowedTime: null, status: 'pending', photo,
      ts: FieldValue.serverTimestamp() };
  } else {
    const endDate = String(d.endDate || date);
    const category = String(d.category || '');
    if (!/^\d{4}-\d{2}-\d{2}$/.test(endDate) || endDate < date)
      fail('invalid-argument', 'Rentang tanggal pengajuan tidak valid.');
    if (!['Tidak Masuk', 'Cuti'].includes(category)) fail('invalid-argument', 'Kategori pengajuan tidak valid.');
    const certificate = typeof d.certificate === 'string' && d.certificate.length <= 512 ? d.certificate : null;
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


// --- Koordinator/Mandor: token notifikasi, daftar tim, verifikasi lapangan ---
exports.registerManagerDeviceToken = onCall({ region: 'asia-southeast1' }, async request => {
  if (!request.auth) fail('unauthenticated', 'Silakan login kembali.');
  const token = String(request.data?.token || '');
  if (!token || token.length > 4096) fail('invalid-argument', 'Token perangkat tidak valid.');
  const emp = await db.collection('employees').doc(request.auth.uid).get();
  if (!emp.exists || emp.get('status') !== 'active') fail('permission-denied', 'Akun karyawan belum aktif.');
  await db.collection('employee_devices').doc(request.auth.uid).set({
    uid: request.auth.uid, fcmToken: token, updatedAt: FieldValue.serverTimestamp()
  }, { merge: true });
  return { ok: true };
});

exports.unregisterManagerDeviceToken = onCall({ region: 'asia-southeast1' }, async request => {
  if (!request.auth) fail('unauthenticated', 'Silakan login kembali.');
  const ref = db.collection('employee_devices').doc(request.auth.uid);
  const snap = await ref.get();
  if (snap.exists && (!request.data?.token || snap.get('fcmToken') === request.data.token)) await ref.delete();
  return { ok: true };
});


function teamGroupKey(employee) {
  const norm = value => String(value || '').normalize('NFKC').trim().toLocaleLowerCase('id-ID').replace(/\s+/g, ' ');
  return createHash('sha256').update(`${norm(employee.position)}\u001f${norm(employee.workArea || employee.jobSection || employee.subPosition || employee.section || employee.department)}`).digest('hex');
}
async function teamCoordinatorFor(employee) {
  const key = teamGroupKey(employee);
  const all = await db.collection('employees').where('status', '==', 'active').get();
  const match = all.docs.find(doc => doc.get('isCoordinator') === true && teamGroupKey(doc.data()) === key);
  return match || null;
}

async function requireCoordinator(uid) {
  const snap = await db.collection('employees').doc(uid).get();
  if (!snap.exists || snap.get('status') !== 'active' || snap.get('isCoordinator') !== true)
    fail('permission-denied', 'Akun ini tidak memiliki hak Koordinator/Mandor aktif.');
  return snap.data();
}

exports.getManagerTeam = onCall({ region: 'asia-southeast1', timeoutSeconds: 30 }, async request => {
  if (!request.auth) fail('unauthenticated', 'Silakan login kembali.');
  const managerUid = request.auth.uid;
  await requireCoordinator(managerUid);
  const today = localParts();
  const date = `${today.year}-${today.month}-${today.day}`;
  const managerSnap = await db.collection('employees').doc(managerUid).get();
  const groupKey = teamGroupKey(managerSnap.data() || {});
  const allEmployees = await db.collection('employees').where('status', '==', 'active').get();
  const members = allEmployees.docs.filter(doc => doc.id !== managerUid && doc.get('isCoordinator') !== true && teamGroupKey(doc.data()) === groupKey);
  const rows = await Promise.all(members.map(async doc => {
    const e = doc.data();
    const attendance = await db.collection('attendance').doc(`${doc.id}_${date.replace(/-/g, '')}`).get();
    const [late, absence, verification] = await Promise.all([
      db.collection('late_permissions').where('uid', '==', doc.id).get(),
      db.collection('absences').where('uid', '==', doc.id).get(),
      db.collection('team_verifications').doc(`${doc.id}_${date.replace(/-/g, '')}`).get()
    ]);
    const lateRequest = late.docs.map(x => x.data()).find(x => x.date === date && (x.status === 'pending' || x.status === 'approved'));
    const todayAbsences = absence.docs.map(x => x.data()).filter(x =>
      String(x.startDate || x.date || '') <= date && String(x.endDate || x.date || '') >= date);
    const approvedLeave = todayAbsences.find(x => x.status === 'approved' && x.category === 'Cuti');
    const pendingAbsence = todayAbsences.find(x => x.status === 'pending');
    const overtimeRows = await db.collection('overtimes').where('uid', '==', doc.id).limit(30).get();
    const overtime = overtimeRows.docs.find(x => x.get('status') === 'active')
      || overtimeRows.docs.filter(x => x.get('status') === 'completed' && x.get('managerConfirmed') !== true)
        .sort((a, b) => String(b.get('date') || '').localeCompare(String(a.get('date') || '')))[0]
      || overtimeRows.docs.sort((a, b) => String(b.get('date') || '').localeCompare(String(a.get('date') || '')))[0] || null;
    const a = attendance.exists ? attendance.data() : {};
    const v = verification.exists ? verification.data() : {};
    return {
      uid: doc.id, name: e.name || '', position: e.position || '', employeeId: e.employeeId || '',
      workStart: e.workStart || '08:00', workEnd: e.workEnd || '16:00',
      checkInAt: a.checkIn?.ts?.toMillis?.() || null, checkOutAt: a.checkOut?.ts?.toMillis?.() || null,
      lateRequestStatus: lateRequest?.status || '', pendingAbsenceStatus: pendingAbsence?.status || '',
      pendingAbsenceCategory: pendingAbsence?.category || '', approvedLeave: !!approvedLeave,
      leaveCategory: approvedLeave?.category || '', verificationStatus: v.status || 'unverified',
      verificationNote: v.note || '', verifiedAt: v.verifiedAt?.toMillis?.() || null,
      overtimeId: overtime ? overtime.id : '',
      overtimeStatus: overtime ? (overtime.get('status') || '') : '',
      overtimeManagerConfirmed: overtime ? overtime.get('managerConfirmed') === true : false
    };
  }));
  return { date, members: rows };
});

exports.verifyTeamPresence = onCall({ region: 'asia-southeast1', timeoutSeconds: 30 }, async request => {
  if (!request.auth) fail('unauthenticated', 'Silakan login kembali.');
  const managerUid = request.auth.uid;
  await requireCoordinator(managerUid);
  const employeeUid = String(request.data?.employeeUid || '');
  const status = String(request.data?.status || '');
  const note = String(request.data?.note || '').trim().slice(0, 500);
  if (!employeeUid || !['present', 'not_found', 'excused'].includes(status)) fail('invalid-argument', 'Data pemeriksaan tidak valid.');
  const emp = await db.collection('employees').doc(employeeUid).get();
  const manager = await db.collection('employees').doc(managerUid).get();
  if (!emp.exists || !manager.exists || teamGroupKey(emp.data()) !== teamGroupKey(manager.data())) fail('permission-denied', 'Karyawan bukan anggota bagian/posisi Anda.');
  const p = localParts();
  const date = `${p.year}-${p.month}-${p.day}`;
  const summaryRef = db.collection('team_verifications').doc(`${employeeUid}_${date.replace(/-/g, '')}`);
  const batch = db.batch();
  batch.set(summaryRef, { employeeUid, managerUid, date, status, note, verifiedAt: FieldValue.serverTimestamp() }, { merge: true });
  batch.set(summaryRef.collection('events').doc(), { employeeUid, managerUid, date, status, note, at: FieldValue.serverTimestamp() });
  await batch.commit();
  return { ok: true, date, status };
});

exports.confirmTeamOvertime = onCall({ region: 'asia-southeast1', timeoutSeconds: 30 }, async request => {
  if (!request.auth) fail('unauthenticated', 'Silakan login kembali.');
  const managerUid = request.auth.uid;
  await requireCoordinator(managerUid);
  const overtimeId = String(request.data?.overtimeId || '');
  if (!overtimeId || overtimeId.length > 180) fail('invalid-argument', 'ID lembur tidak valid.');
  const ref = db.collection('overtimes').doc(overtimeId);
  await db.runTransaction(async tx => {
    const snap = await tx.get(ref);
    if (!snap.exists || snap.get('status') !== 'completed') fail('failed-precondition', 'Lembur belum selesai atau tidak ditemukan.');
    const employeeRef = db.collection('employees').doc(String(snap.get('uid') || ''));
    const employeeSnap = await tx.get(employeeRef);
    const managerSnap = await tx.get(db.collection('employees').doc(managerUid));
    if (!employeeSnap.exists || !managerSnap.exists || teamGroupKey(employeeSnap.data()) !== teamGroupKey(managerSnap.data())) fail('permission-denied', 'Lembur bukan milik anak buah Anda.');
    tx.update(ref, { managerConfirmed: true, managerConfirmedBy: managerUid, managerConfirmedAt: FieldValue.serverTimestamp() });
  });
  return { ok: true };
});

async function notifyManagerForPermission(snap, kind) {
  const d = snap.data() || {};
  const employeeUid = String(d.uid || '');
  if (!employeeUid) return;
  const employee = await db.collection('employees').doc(employeeUid).get();
  const managerSnap = await teamCoordinatorFor(employee.data() || {});
  const managerUid = managerSnap?.id;
  if (!managerUid) return;
  const tokenDoc = await db.collection('employee_devices').doc(managerUid).get();
  const token = tokenDoc.get('fcmToken');
  if (!token) return;
  const title = kind === 'late' ? 'Pengajuan terlambat anak buah' : 'Pengajuan tidak masuk/cuti anak buah';
  const category = d.category ? ` (${d.category})` : '';
  const body = `${d.name || employee.get('name') || 'Karyawan'} mengajukan${category}. Tanggal: ${d.date || d.startDate || '-'}. Menunggu keputusan HR.`;
  try {
    await admin.messaging().send({ token, notification: { title, body }, data: {
      type: 'permission_request', employeeUid, requestType: kind,
      requestId: snap.id, date: String(d.date || d.startDate || '')
    }, android: { priority: 'high', notification: { channelId: 'hr_attendance' } } });
  } catch (err) {
    console.error('FCM manager notification failed', managerUid, err?.message || err);
  }
}

exports.notifyManagerLateRequest = onDocumentCreated({ document: 'late_permissions/{requestId}', region: 'asia-southeast1' }, async event => {
  if (event.data) await notifyManagerForPermission(event.data, 'late');
});
exports.notifyManagerAbsenceRequest = onDocumentCreated({ document: 'absences/{requestId}', region: 'asia-southeast1' }, async event => {
  if (event.data) await notifyManagerForPermission(event.data, 'absence');
});


async function notifyManagerOvertime(snap, phase) {
  const d = snap.data() || {};
  const employeeUid = String(d.uid || '');
  if (!employeeUid) return;
  const employee = await db.collection('employees').doc(employeeUid).get();
  const managerSnap = await teamCoordinatorFor(employee.data() || {});
  const managerUid = managerSnap?.id;
  if (!managerUid) return;
  const tokenDoc = await db.collection('employee_devices').doc(managerUid).get();
  const token = tokenDoc.get('fcmToken');
  if (!token) return;
  const title = phase === 'started' ? 'Anak buah memulai lembur' : 'Anak buah menyelesaikan lembur';
  const body = `${d.name || employee.get('name') || 'Karyawan'} · ${d.date || '-'} · ${d.reason || 'Tanpa keterangan'}`;
  try { await admin.messaging().send({ token, notification: { title, body }, data: { type: 'overtime', employeeUid, phase, date: String(d.date || '') }, android: { priority: 'high', notification: { channelId: 'hr_attendance' } } }); }
  catch (err) { console.error('FCM overtime notification failed', managerUid, err?.message || err); }
}
exports.notifyManagerOvertimeStarted = onDocumentCreated({ document: 'overtimes/{overtimeId}', region: 'asia-southeast1' }, async event => {
  if (event.data && event.data.get('status') === 'active') await notifyManagerOvertime(event.data, 'started');
});
exports.notifyManagerOvertimeFinished = onDocumentUpdated({ document: 'overtimes/{overtimeId}', region: 'asia-southeast1' }, async event => {
  if (event.data?.after?.get('status') === 'completed' && event.data.before?.get('status') !== 'completed')
    await notifyManagerOvertime(event.data.after, 'completed');
});
