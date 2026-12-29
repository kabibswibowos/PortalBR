package com.belgindo.portal

import android.Manifest
import android.app.Activity
import android.app.DatePickerDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Api.init(applicationContext)
        PushMessaging.initialize(applicationContext)
        // Biarkan Android menangani inset sistem. Konten Compose tidak boleh menggambar
        // di bawah jam, ikon sinyal, baterai, maupun navigation bar.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            window.statusBarColor = android.graphics.Color.rgb(248, 247, 242)
            window.navigationBarColor = android.graphics.Color.rgb(248, 247, 242)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        setContent {
            MaterialTheme(
                colorScheme = lightColorScheme(
                    primary = Teal, onPrimary = androidx.compose.ui.graphics.Color.White,
                    secondary = Navy, onSecondary = androidx.compose.ui.graphics.Color.White,
                    tertiary = androidx.compose.ui.graphics.Color(0xFF3B82A0),
                    background = Warm, onBackground = Ink,
                    surface = androidx.compose.ui.graphics.Color.White, onSurface = Ink,
                    surfaceVariant = androidx.compose.ui.graphics.Color(0xFFEDF3F6),
                    onSurfaceVariant = Muted, outline = Line,
                    surfaceContainerLowest = androidx.compose.ui.graphics.Color.White, surfaceContainerLow = Warm, surfaceContainer = androidx.compose.ui.graphics.Color.White,
                    surfaceContainerHigh = Warm, surfaceContainerHighest = androidx.compose.ui.graphics.Color.White, surfaceTint = Teal
                ),
                shapes = Shapes(
                    small = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                    medium = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
                    large = androidx.compose.foundation.shape.RoundedCornerShape(24.dp)
                )
            ) { Surface(Modifier.fillMaxSize().statusBarsPadding(), color = Warm) { AppRoot(this) } }
        }
    }
}

private enum class Mode { REGISTER, CHECK_IN, CHECK_OUT }
private data class PendingLocation(
    val location: android.location.Location,
    val distanceM: Double
)
private sealed interface Screen {
    data object Loading : Screen
    data object Login : Screen
    data object Register : Screen
    data class Pending(val emp: Employee) : Screen
    data class Invited(val emp: Employee) : Screen
    data class FaceReady(val emp: Employee) : Screen
    data class Rejected(val rejection: RegistrationRejection) : Screen
    data class Home(val emp: Employee) : Screen
}

private fun needed(): Array<String> = buildList {
    add(Manifest.permission.CAMERA); add(Manifest.permission.ACCESS_FINE_LOCATION); add(Manifest.permission.ACCESS_COARSE_LOCATION)
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()

private fun hasCore(ctx: Context) = listOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION)
    .all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }

@Composable
private fun AppRoot(activity: Activity) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val engine = remember { FaceEngine(ctx) }
    var guard by remember { mutableStateOf(SecurityGuard.check(ctx)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { guard = SecurityGuard.check(ctx) }
    LaunchedEffect(Unit) { while (true) { delay(3000); guard = SecurityGuard.check(ctx) } }

    var permsOk by remember { mutableStateOf(hasCore(ctx)) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permsOk = hasCore(ctx) }
    LaunchedEffect(Unit) { if (!permsOk) permLauncher.launch(needed()) }

    if (!guard.ok) {
        Centered("Aplikasi Tidak Dapat Berjalan", guard.message()) {
            OutlinedButton({
                scope.launch {
                    // Ambil lokasi baru: hanya hasil lokasi valid non-mock yang dapat
                    // menghapus latch mock dari pemeriksaan sebelumnya.
                    runCatching { Geo.currentLocation(ctx) }
                    guard = SecurityGuard.check(ctx)
                }
            }) { Text("Periksa lagi") }
        }
        return
    }
    if (!permsOk) { Centered("Izin Diperlukan", "Aplikasi membutuhkan izin Kamera dan Lokasi untuk absensi.") { Button({ permLauncher.launch(needed()) }) { Text("Berikan izin") } }; return }

    var screen by remember { mutableStateOf<Screen>(Screen.Loading) }
    var office by remember { mutableStateOf(OfficeConfig()) }
    var capture by remember { mutableStateOf<Mode?>(null) }
    var busy by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var floatingNotice by remember { mutableStateOf<String?>(null) }
    val floatingSnackbar = remember { SnackbarHostState() }
    LaunchedEffect(floatingNotice) {
        val message = floatingNotice
        if (message != null) {
            floatingSnackbar.showSnackbar(message, withDismissAction = true, duration = SnackbarDuration.Long)
            floatingNotice = null
        }
    }
    var today by remember { mutableStateOf<DocumentSnapshot?>(null) }
    var history by remember { mutableStateOf<List<DayRecord>>(emptyList()) }
    var permissionHistory by remember { mutableStateOf<List<PermissionRecord>>(emptyList()) }
    var overtimeHistory by remember { mutableStateOf<List<OvertimeRecord>>(emptyList()) }
    var overtimeToday by remember { mutableStateOf<DocumentSnapshot?>(null) }
    var pendingLoc by remember { mutableStateOf<PendingLocation?>(null) }
    var draft by remember { mutableStateOf(Draft()) }
    var showFaceConsent by remember { mutableStateOf(false) }
    var ktpRaw by remember { mutableStateOf("") }
    var ktpImage by remember { mutableStateOf<Bitmap?>(null) }
    var ktpBusy by remember { mutableStateOf(false) }
    var ktpWarnings by remember { mutableStateOf<List<String>>(emptyList()) }

    fun onKtpPicked(bmp: Bitmap) = scope.launch {
        ktpBusy = true
        try {
            val res = KtpScanner.scan(bmp)
            val k = res.data
            ktpImage = res.upright
            ktpWarnings = k.warnings
            // isi dari KTP hanya untuk bagian yang terbaca; yang tidak terbaca dibiarkan seperti sebelumnya
            ktpRaw = res.rawText
            // KTP menjadi sumber utama: kolom yang terbaca MENIMPA isian sebelumnya
            draft = draft.copy(
                nik = k.nik.ifBlank { draft.nik },
                name = if (k.name.isNotBlank()) NameFmt.title(k.name) else draft.name,
                birthPlace = k.birthPlace.ifBlank { draft.birthPlace },
                birth = if (k.birthDate.isNotBlank()) k.birthDate.replace('-', '/') else draft.birth,
                gender = k.gender.ifBlank { draft.gender },
                address = k.addressBlock().ifBlank { draft.address },
                nikConfirmed = false
            )
        } catch (e: Exception) {
            ktpImage = bmp
            ktpWarnings = listOf("Gagal membaca KTP otomatis (${e.message}). Isi data secara manual.")
        } finally { ktpBusy = false }
    }

    suspend fun loadHome(emp: Employee) {
        try {
            today = Repo.today(emp.uid)
            Reminders.syncFromServer(ctx, today?.get("checkIn") != null, today?.get("checkOut") != null)
            history = Repo.history(emp.uid, emp)
            permissionHistory = Repo.permissionHistory(emp.uid)
            overtimeHistory = Repo.overtimeHistory(emp.uid)
            overtimeToday = Repo.activeOvertime(emp.uid)
        } catch (_: Exception) { }
    }

    suspend fun refresh() {
        if (refreshing) return
        refreshing = true
        try {
            val u = Repo.loadUser()
            if (u == null) { screen = Screen.Login; return }
            try {
                // Satu request bootstrap mengambil profil, konfigurasi kantor,
                // dan status penolakan agar ON_RESUME tidak menggandakan request.
                val (e, officeConfig, rejection) = Repo.bootstrap(u.uid)
                office = officeConfig
                Reminders.setUid(ctx, u.uid)
                when {
                    rejection != null -> screen = Screen.Rejected(rejection)
                    e == null -> { draft = draft.copy(name = draft.name.ifBlank { u.displayName ?: "" }); screen = Screen.Register }
                    e.status == "pending" -> screen = Screen.Pending(e)
                    e.status == "invited" -> screen = Screen.Invited(e)
                    e.status == "face_ready" -> screen = Screen.FaceReady(e)
                    !e.active -> screen = Screen.Pending(e)
                    else -> { Reminders.saveSchedule(ctx, e.workStart, e.workEnd, e.shiftLabel, e.workDays); PushMessaging.sync(ctx); loadHome(e); screen = Screen.Home(e) }
                }
            } catch (e: Exception) {
                // Kegagalan baca server bukan kegagalan autentikasi.
                notice = "Gagal memperbarui data dari server: ${e.message ?: "periksa koneksi internet lalu coba muat ulang."}"
            }
        } finally {
            refreshing = false
        }
    }
    LaunchedEffect(Unit) { refresh() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { scope.launch { refresh() } }
    LaunchedEffect(screen) {
        if (screen is Screen.Pending || screen is Screen.Invited || screen is Screen.FaceReady || screen is Screen.Rejected) {
            while (true) {
                delay(15_000)
                if (screen is Screen.Pending || screen is Screen.Invited || screen is Screen.FaceReady || screen is Screen.Rejected) refresh()
                else break
            }
        } else if (screen is Screen.Home) {
            // Sinkronkan ID/QR yang diterbitkan HR Desktop tanpa menunggu aplikasi dibuka ulang.
            while (true) {
                delay(20_000)
                val current = screen as? Screen.Home ?: break
                val latest = runCatching { Repo.employee(current.emp.uid) }.getOrNull()
                if (latest != null && latest.employeeId != current.emp.employeeId) {
                    screen = Screen.Home(latest)
                }
            }
        }
    }

    fun androidId() = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID) ?: ""

    fun signOut() = scope.launch {
        try { PushMessaging.unregister(ctx) } catch (_: Exception) { }
        try { Repo.signOut() } catch (_: Exception) { }
        try { CredentialManager.create(ctx).clearCredentialState(ClearCredentialStateRequest()) } catch (_: Exception) { }
        Reminders.clear(ctx); Reminders.setUid(ctx, null)
        screen = Screen.Login
    }

    fun googleSignIn() = scope.launch {
        busy = true
        try {
            Repo.googleSignIn(activity as androidx.activity.ComponentActivity)
            while (refreshing) delay(100)
            refresh()
        } catch (e: Exception) { notice = "Login Google gagal: ${e.message}" }
        busy = false
    }

    fun submitRegistration() = scope.launch {
        val u = Repo.user ?: return@launch
        val ktp = ktpImage
        if (ktp == null) { notice = "Foto KTP belum ada. Kembali ke formulir dan pilih atau ambil foto KTP."; return@launch }
        busy = true
        try {
                        Repo.createEmployee(u.uid, mapOf(
                "name" to NameFmt.title(draft.name.trim()), "email" to (u.email ?: ""), "phone" to draft.phone.trim(),
                "address" to draft.address.trim(), "birthDate" to (validBirth(draft.birth) ?: draft.birth.trim()),
                "nik" to draft.nik.trim(), "birthPlace" to draft.birthPlace.trim(), "gender" to draft.gender,
                "nikConfirmedMismatch" to draft.nikConfirmed,
                "education" to mapOf("level" to draft.educationLevel.trim(), "schoolName" to draft.schoolName.trim(), "schoolCity" to draft.schoolCity.trim(), "graduationYear" to draft.graduationYear.trim()),
                "workHistory" to listOf(
                    mapOf("company" to draft.work1Company.trim(), "position" to draft.work1Position.trim(), "duration" to draft.work1Duration.trim(), "exitYear" to draft.work1ExitYear.trim(), "reason" to draft.work1Reason.trim()),
                    mapOf("company" to draft.work2Company.trim(), "position" to draft.work2Position.trim(), "duration" to draft.work2Duration.trim(), "exitYear" to draft.work2ExitYear.trim(), "reason" to draft.work2Reason.trim()),
                    mapOf("company" to draft.work3Company.trim(), "position" to draft.work3Position.trim(), "duration" to draft.work3Duration.trim(), "exitYear" to draft.work3ExitYear.trim(), "reason" to draft.work3Reason.trim())
                ).filter { row -> row.values.any { it.toString().isNotBlank() } },
                "registrationConsent" to draft.registrationConsent,
                "ktpBase64" to android.util.Base64.encodeToString(PhotoStorage.toJpeg(ktp, 1280, 80), android.util.Base64.NO_WRAP), "position" to "", "status" to "pending",
                "workStart" to "08:00", "workEnd" to "16:00", "deviceId" to androidId()
            ))
            ktpImage = null
            ktpRaw = ""
            draft = Draft()
            refresh()
            notice = "Pendaftaran berhasil dikirim untuk diperiksa HR. Belum ada data biometrik wajah yang diambil. Tunggu kabar HR mengenai tahap selanjutnya."
        } catch (e: Exception) {
            notice = "Pendaftaran gagal dikirim. Silakan periksa koneksi dan coba kembali."
        } finally { busy = false }
    }

    fun confirmFaceConsent() = scope.launch {
        showFaceConsent = false
        val uid = Repo.user?.uid ?: return@launch
        busy = true
        try {
            val latest = Repo.employee(uid)
            val until = latest?.faceEnrollmentUntil?.toDate()?.time ?: 0L
            if (latest?.status == "invited" && until > System.currentTimeMillis()) {
                capture = Mode.REGISTER
            } else {
                notice = "Jendela pendaftaran wajah dari HR tidak lagi aktif. Hubungi HR untuk membuka kembali."
                refresh()
            }
        } catch (e: Exception) { notice = "Gagal memeriksa undangan: ${e.message}" }
        finally { busy = false }
    }

    fun startAttendance(mode: Mode, emp: Employee) = scope.launch {
        // Status masuk/pulang dan jam kerja diputuskan backend memakai tanggal/waktu server.
        // Pemeriksaan lokal hanya untuk tampilan; tidak dipakai sebagai keputusan akhir.
        if (emp.deviceId.isNotBlank() && emp.deviceId != androidId()) { notice = "Akun ini terdaftar pada perangkat lain. Hubungi HR (${office.hrContact}) untuk memindahkan perangkat."; return@launch }
        busy = true
        try {
            // office sudah diambil bersama profil melalui Repo.bootstrap() saat refresh/login.
            val loc = Geo.currentLocation(ctx)
            guard = SecurityGuard.check(ctx)
            if (!guard.ok) return@launch
            if (loc == null) { notice = "Lokasi belum tersedia. Pastikan GPS aktif lalu coba lagi."; return@launch }
            val locationAgeMs = ((android.os.SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1_000_000L).coerceAtLeast(0L)
            if (locationAgeMs > 120_000L) { notice = "Data lokasi sudah terlalu lama. Ambil lokasi kembali lalu coba lagi."; return@launch }
            if (!loc.hasAccuracy() || !loc.accuracy.isFinite() || loc.accuracy <= 0f) { notice = "Akurasi GPS belum tersedia. Coba lagi di area terbuka."; return@launch }
            if (loc.hasAccuracy() && loc.accuracy > office.maxAccuracyM) {
                notice = "Akurasi GPS rendah (${loc.accuracy.roundToInt()} m). Pindah ke area terbuka lalu coba lagi."; return@launch
            }
            val dist = Geo.distanceM(loc.latitude, loc.longitude, office.lat, office.lng)
            // Absen pulang boleh dilakukan setelah karyawan meninggalkan area kantor.
            // GPS tetap direkam dan diperiksa akurasi serta kesegarannya.
            if (mode == Mode.CHECK_IN && dist > office.radiusM) {
                notice = "Anda berada ${dist.roundToInt()} m dari kantor. Absen masuk hanya bisa dalam radius ${office.radiusM.roundToInt()} m."; return@launch
            }
            pendingLoc = PendingLocation(loc, dist)
            capture = mode
        } catch (e: Exception) { notice = "Gagal mengambil lokasi: ${e.message}" } finally { busy = false }
    }

    fun onCaptured(mode: Mode, r: CaptureResult) = scope.launch {
        capture = null
        busy = true
        val homeEmp = (screen as? Screen.Home)?.emp
        try {
            val u = Repo.user ?: return@launch
            if (mode == Mode.REGISTER) {
                val minPair = r.embeddings.flatMapIndexed { i, a -> r.embeddings.drop(i + 1).map { FaceEngine.cosine(a, it) } }.minOrNull() ?: 1f
                when {
                    r.startSimilarity < 0.5f || minPair < 0.7f -> floatingNotice = "Pengambilan gambar gagal, wajah kurang jelas."
                    else -> {
                        val current = Repo.employee(u.uid)
                        val gate = current?.faceEnrollmentUntil?.toDate()?.time ?: 0L
                        if (current?.status != "invited" || gate <= System.currentTimeMillis()) {
                            notice = "Masa pendaftaran wajah dari HR sudah berakhir atau belum dibuka. Periksa kembali status undangan."
                            refresh()
                        } else {
                            val masterJpeg = PhotoStorage.toJpeg(r.photo)
                            val masterBase64 = android.util.Base64.encodeToString(masterJpeg, android.util.Base64.NO_WRAP)
                            Repo.registerFace(u.uid, r.embeddings.flatMap { it.toList() }, masterBase64, r.spoofScore.toDouble())
                            refresh()
                            notice = "Pendaftaran wajah berhasil. Silakan kembali/temui HR untuk penetapan jabatan dan aktivasi akun."
                        }
                    }
                }
                return@launch
            }
            val s = screen as? Screen.Home ?: return@launch
            val emp = s.emp
            val type = if (mode == Mode.CHECK_IN) "checkIn" else "checkOut"
            val pending = pendingLoc ?: return@launch
            val loc = pending.location
            val locationAgeMs = ((android.os.SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1_000_000L).coerceAtLeast(0L)
            if (locationAgeMs > 120_000L) {
                pendingLoc = null
                notice = "Data lokasi sudah kedaluwarsa saat verifikasi wajah. Silakan ulangi absensi agar lokasi diperbarui."
                return@launch
            }
            // Data biometrik kosong/rusak tidak boleh membuat aplikasi crash.
            if (r.embeddings.isEmpty() || emp.face.isEmpty() || emp.face.any { it.size != Employee.DIM }) {
                floatingNotice = "Data wajah belum lengkap atau rusak. Hubungi HR untuk memperbarui pendaftaran wajah."
                return@launch
            }
            val best = r.embeddings.maxOfOrNull { e ->
                if (e.size != Employee.DIM) -1f else emp.face.maxOfOrNull { FaceEngine.cosine(e, it) } ?: -1f
            } ?: -1f
            val jenisLog = if (mode == Mode.CHECK_IN) "Absen masuk" else "Absen pulang"
            fun catat(pesan: String) = AbsenLog.add(ctx, u.uid, jenisLog, pesan, r.spoofScore.toDouble(), best.toDouble())
            val fail: String? = when {
                r.spoofScore > office.spoofThreshold -> "Pengambilan gambar gagal, wajah kurang jelas."
                r.startSimilarity < 0.5f -> "Pengambilan gambar gagal, wajah kurang jelas."
                best < office.faceThreshold -> "Pengambilan gambar gagal, wajah kurang jelas."
                else -> null
            }
            if (fail != null) {
                // Verifikasi ditolak: tampilkan alasan saja. Foto tidak diunggah
                // dan tidak dibuatkan dokumen riwayat percobaan.
                val sebab = when {
                    r.spoofScore > office.spoofThreshold -> "skor spoof di atas ambang"
                    r.startSimilarity < 0.5f -> "wajah berubah selama verifikasi"
                    else -> "kemiripan wajah di bawah ambang"
                }
                catat("Ditolak di HP, tidak dikirim: $sebab.")
                floatingNotice = fail
                return@launch
            }
            // Foto hanya dikirim setelah verifikasi wajah lolos. Backend memvalidasi ulang
            // akun, perangkat, GPS, jadwal, skor, dan status absensi sebelum menyimpan foto/data.
            // Perangkat kosong akan diikat backend secara atomik hanya jika absensi berhasil.
            val jpeg = PhotoStorage.toJpeg(r.photo)
            catat("Verifikasi lolos, mengirim ke server…")
            val ts = Repo.submitAttendance(
                type = type,
                emp = emp,
                lat = loc.latitude,
                lng = loc.longitude,
                accuracy = loc.accuracy.toDouble(),
                locationAgeMs = locationAgeMs,
                locationTimeMillis = loc.time,
                faceScore = best.toDouble(),
                spoofScore = r.spoofScore.toDouble(),
                startSimilarity = r.startSimilarity.toDouble(),
                deviceId = androidId(),
                photoJpeg = jpeg,
                faceCrop = r.faceCrop
            )
            pendingLoc = null
            catat("Berhasil: tersimpan di server pukul ${Repo.fmt(ts)}.")
            Reminders.markDone(ctx, type)
            loadHome((screen as? Screen.Home)?.emp ?: emp)
            notice = if (mode == Mode.CHECK_IN) {
                val late = Repo.lateMinutes(ts, WorkSchedule.startTime(LocalDate.now(Config.ZONE), emp.workStart, emp.shiftLabel))
                when (Repo.lastLateLevel) {
                    "ringan" -> "Absen masuk tercatat pukul ${Repo.fmt(ts)}.\n\nPERINGATAN RINGAN: Anda absen setelah bel masuk. Mohon tiba dan absen sebelum bel berbunyi."
                    "berat" -> "Absen masuk tercatat pukul ${Repo.fmt(ts)}.\n\nPERINGATAN BERAT: Anda terlambat $late menit."
                    "berat_menunggu_hr" -> "Absen masuk tercatat pukul ${Repo.fmt(ts)}.\n\nAnda terlambat $late menit. Absen ini menunggu persetujuan HR. Ajukan Izin Terlambat."
                    "tanpa_izin" -> "Absen masuk tercatat pukul ${Repo.fmt(ts)}.\n\nIzin terlambat ditolak HR. Tercatat terlambat tanpa izin."
                    "disetujui_hr" -> "Absen masuk tercatat pukul ${Repo.fmt(ts)}.\n\nIzin keterlambatan Anda telah disetujui HR."
                    else -> "Absen masuk tercatat pukul ${Repo.fmt(ts)}. Tepat waktu. Terima kasih!"
                }
            } else "Absen pulang tercatat pukul ${Repo.fmt(ts)}. Sampai jumpa!"
        } catch (e: Exception) {
            if (mode == Mode.REGISTER) {
                notice = "Pendaftaran wajah gagal: ${e.message ?: "silakan coba kembali."}"
            } else if (homeEmp != null) {
                // Periksa SERVER beberapa kali: unggahan lambat bisa selesai setelah HP menyerah.
                var latest: DocumentSnapshot? = null
                val field = if (mode == Mode.CHECK_IN) "checkIn.ts" else "checkOut.ts"
                val jenisLog = if (mode == Mode.CHECK_IN) "Absen masuk" else "Absen pulang"
                AbsenLog.add(ctx, homeEmp.uid, jenisLog, "Kirim bermasalah: ${e.javaClass.simpleName}: ${e.message}")
                for (percobaan in 1..(if (e is ApiError) 1 else 4)) {
                    if (percobaan > 1) delay(4000)
                    latest = try { Repo.todayServer(homeEmp.uid) } catch (_: Exception) { latest }
                    if (latest?.getTimestamp(field) != null) break
                }
                val savedAt = when (mode) {
                    Mode.CHECK_IN -> latest?.getTimestamp("checkIn.ts")
                    Mode.CHECK_OUT -> latest?.getTimestamp("checkOut.ts")
                    else -> null
                }
                AbsenLog.add(ctx, homeEmp.uid, jenisLog, when {
                    savedAt != null -> "Dicek ulang: sudah tersimpan pukul ${Repo.fmt(savedAt)}."
                    latest == null -> "Dicek ulang: server tidak dapat dihubungi, status belum pasti."
                    else -> "Dicek ulang: belum tercatat di server."
                })
                if (latest != null) today = latest
                if (savedAt != null) {
                    notice = if (mode == Mode.CHECK_IN) {
                        "Absen masuk ternyata sudah tersimpan pukul ${Repo.fmt(savedAt)}. Riwayat telah diperbarui."
                    } else {
                        "Absen pulang ternyata sudah tersimpan pukul ${Repo.fmt(savedAt)}. Riwayat telah diperbarui."
                    }
                    try { history = Repo.history(homeEmp.uid, homeEmp) } catch (_: Exception) { }
                } else {
                    notice = when (e) {
                        is ApiError -> e.message ?: "Absensi ditolak oleh server."
                        else -> "Status absensi belum pasti: kiriman bermasalah dan server belum menunjukkan absen tersimpan. Tunggu sebentar, lalu cek di tab Riwayat (log hari ini) sebelum mencoba lagi."
                    }
                }
            } else {
                notice = "Verifikasi gagal: ${e.message ?: "silakan coba kembali."}"
            }
        } finally {
            if (!r.photo.isRecycled) r.photo.recycle()
            busy = false
        }
    }

    // ---------- Tampilan ----------
    val cap = capture
    if (cap != null) {
        FaceCaptureScreen(
            engine = engine,
            samples = if (cap == Mode.REGISTER) 3 else 1,
            challenges = remember(cap) {
                if (cap == Mode.REGISTER) listOf(LivenessAnalyzer.Challenge.NOD, listOf(LivenessAnalyzer.Challenge.BLINK, LivenessAnalyzer.Challenge.SMILE).random())
                else listOf(LivenessAnalyzer.Challenge.NOD)
            },
            title = if (cap == Mode.REGISTER) "Pendaftaran Wajah" else if (cap == Mode.CHECK_IN) "Absen Masuk" else "Absen Pulang",
            onResult = { onCaptured(cap, it) },
            onCancel = { capture = null }
        )
        return
    }

    Box(Modifier.fillMaxSize()) {
        when (val s = screen) {
            Screen.Loading -> Column(
                Modifier.fillMaxSize().background(Warm).padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Image(painter = painterResource(id = R.drawable.portal_br_logo), contentDescription = "Logo PT Belgindo Raya", modifier = Modifier.size(112.dp), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
                Spacer(Modifier.height(18.dp))
                Text("Aplikasi Portal", color = Navy, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("PT. Belgindo Raya", color = Muted, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(22.dp))
                CircularProgressIndicator(color = Teal)
            }
            Screen.Login -> LoginScreen(busy = busy, onLogin = { googleSignIn() })
            Screen.Register -> RegisterForm(draft, { draft = it }, ktpImage, ktpBusy, ktpWarnings, ktpRaw, { b -> onKtpPicked(b) },
                onSubmit = { submitRegistration() }, onLogout = { signOut() })
            is Screen.Pending -> PendingScreen(contact = office.hrContact, busy = busy,
                onRefresh = { scope.launch { busy = true; refresh(); busy = false } }, onLogout = { signOut() },
                onCancel = { scope.launch {
                    busy = true
                    try { Repo.cancelRegistration(); notice = "Pendaftaran dibatalkan. Data diri dan foto KTP telah dihapus." }
                    catch (e: Exception) { notice = "Gagal membatalkan: ${e.message}" }
                    finally { refresh(); busy = false }
                } })
            is Screen.Invited -> if (showFaceConsent) AgreementScreen(office.hrContact,
                onAccept = { confirmFaceConsent() }, onBack = { showFaceConsent = false })
            else InvitationScreen(s.emp, office.hrContact, busy,
                onEnroll = { showFaceConsent = true },
                onCancel = { scope.launch {
                    busy = true
                    try { Repo.cancelRegistration(); notice = "Pendaftaran dibatalkan. Data diri dan foto KTP telah dihapus." }
                    catch (e: Exception) { notice = "Gagal membatalkan: ${e.message}" }
                    finally { refresh(); busy = false }
                } },
                onRespond = { response, reason -> scope.launch {
                    busy = true
                    try { Repo.respondToInterview(response, reason); refresh(); notice = if (response == "attending") "Konfirmasi hadir berhasil dikirim kepada HR." else "Konfirmasi tidak dapat hadir berhasil dikirim. HR dapat menjadwalkan ulang." }
                    catch (e: Exception) { notice = "Gagal mengirim konfirmasi: ${e.message}" }
                    finally { busy = false }
                } },
                onRefresh = { scope.launch { busy = true; refresh(); busy = false } }, onLogout = { signOut() })
            is Screen.FaceReady -> FaceReadyScreen(office.hrContact, busy,
                onRefresh = { scope.launch { busy = true; refresh(); busy = false } }, onLogout = { signOut() })
            is Screen.Rejected -> RejectedScreen(s.rejection, busy,
                onRefresh = { scope.launch { busy = true; refresh(); busy = false } }, onLogout = { signOut() })
            is Screen.Home -> HomeScreen(s.emp, office, today, history, permissionHistory, overtimeHistory, overtimeToday,
                onIn = { startAttendance(Mode.CHECK_IN, s.emp) }, onOut = { startAttendance(Mode.CHECK_OUT, s.emp) },
                onStartOvertime = { reason, endTime -> scope.launch {
                    busy = true
                    try { val otStatus = Repo.startOvertime(s.emp, reason, endTime); loadHome(s.emp); notice = if (otStatus == "hr_pending") "Pengajuan lembur tercatat. Tidak ada Mandor untuk kelompok Anda; HR akan memeriksa kemudian." else "Pengajuan lembur dikirim ke Mandor kelompok Anda." }
                    catch (e: Exception) { notice = "Gagal mengajukan lembur: ${e.message}" }
                    finally { busy = false }
                } },
                onRequest = { category, leaveType, startDate, endDate, reason, requestedTime, photos -> scope.launch {
                    busy = true
                    val uploadedIds = mutableListOf<String>()
                    try {
                        val folder = if (category == "Datang Terlambat") "late_permissions" else "absences"
                        val month = LocalDate.now(Config.ZONE).toString().take(7)
                        val ids = photos.mapIndexed { i, bytes ->
                            val path = "$folder/$month/${s.emp.uid}_${System.currentTimeMillis()}_$i.jpg"
                            val fileId = PhotoStorage.uploadDocument(path, bytes, "image/jpeg")
                            uploadedIds += fileId
                            fileId
                        }
                        if (category == "Datang Terlambat") {
                            Repo.submitLatePermission(s.emp.uid, s.emp, startDate, reason, requestedTime ?: "", ids.firstOrNull(), ids)
                            notice = "Pengajuan datang terlambat berhasil dikirim dan menunggu pemeriksaan HRD."
                        } else {
                            Repo.submitAbsence(s.emp.uid, s.emp, startDate, endDate, reason, category, ids.firstOrNull(), requestedTime, leaveType, ids)
                            notice = if (category == "Cuti") "Pengajuan $leaveType berhasil dikirim dan menunggu pemeriksaan HRD." else "Pengajuan $category berhasil dikirim dan menunggu pemeriksaan HRD."
                        }
                        loadHome(s.emp)
                    } catch (e: Exception) {
                        uploadedIds.forEach { fileId -> runCatching { Repo.cleanupUnreferencedPhoto(fileId) } }
                        notice = "Pengajuan gagal dikirim: ${e.message}"
                    } finally { busy = false }
                } },
                onCorrection = { date, type, time, reason ->
                    Repo.requestAttendanceCorrection(date, type, time, reason)
                    loadHome(s.emp)
                },
                onLogout = { signOut() },
                onRefresh = { scope.launch { refresh() } })
        }
        if (busy) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        SnackbarHost(
            hostState = floatingSnackbar,
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .widthIn(max = 440.dp)
                .padding(horizontal = 24.dp)
        )
    }
    notice?.let { AlertDialog(onDismissRequest = { notice = null }, confirmButton = { TextButton({ notice = null }) { Text("OK") } }, text = { Text(it) }) }
}

/** Terima 17-08-1990, 17/08/1990, atau 1990-08-17; kembalikan yyyy-MM-dd atau null. */
internal fun normBirth(s: String): String? {
    val t = s.trim().replace('/', '-').replace('.', '-')
    val a = Regex("""(\d{4})-(\d{1,2})-(\d{1,2})""").matchEntire(t)
    val b = Regex("""(\d{1,2})-(\d{1,2})-(\d{4})""").matchEntire(t)
    val (y, m, d) = when {
        a != null -> a.destructured.let { Triple(it.component1(), it.component2(), it.component3()) }
        b != null -> b.destructured.let { Triple(it.component3(), it.component2(), it.component1()) }
        else -> return null
    }
    return try { java.time.LocalDate.of(y.toInt(), m.toInt(), d.toInt()).toString() } catch (e: Exception) { null }
}


internal fun ageFromBirth(value: String, today: LocalDate = LocalDate.now(Config.ZONE)): Int? {
    val iso = normBirth(value) ?: return null
    return runCatching {
        val born = LocalDate.parse(iso)
        if (born.isAfter(today)) null else java.time.Period.between(born, today).years
    }.getOrNull()
}

internal val Navy = androidx.compose.ui.graphics.Color(0xFF102A43)
internal val Ink = androidx.compose.ui.graphics.Color(0xFF243B53)
internal val Muted = androidx.compose.ui.graphics.Color(0xFF627D98)
internal val Teal = androidx.compose.ui.graphics.Color(0xFF168C83)
internal val TealPale = androidx.compose.ui.graphics.Color(0xFFE7F5F2)
internal val Warm = androidx.compose.ui.graphics.Color(0xFFF7F5F0)
internal val Line = androidx.compose.ui.graphics.Color(0xFFE3E8EE)
internal val AmberPale = androidx.compose.ui.graphics.Color(0xFFFFF4D6)

@Composable
private fun FeatureArtwork(
    resourceId: Int,
    modifier: Modifier = Modifier,
    description: String? = null
) {
    Image(
        painter = painterResource(resourceId),
        contentDescription = description,
        contentScale = ContentScale.Fit,
        modifier = modifier
    )
}

@Composable
internal fun BrandHeader(subtitle: String = "ABSENSI KARYAWAN", modifier: Modifier = Modifier.fillMaxWidth()) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
    ) {
        Surface(
            color = androidx.compose.ui.graphics.Color.White,
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            shadowElevation = 2.dp,
            modifier = Modifier.size(50.dp)
        ) {
            FeatureArtwork(R.drawable.portal_br_logo, Modifier.padding(4.dp), "Portal BR")
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Portal BR", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
            Text(subtitle, color = Muted, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun CompactPageHeader(
    title: String,
    artwork: Int,
    onCalendar: () -> Unit,
    onHelp: () -> Unit,
    extraAction: (@Composable () -> Unit)? = null
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        FeatureArtwork(artwork, Modifier.size(42.dp), title)
        Text(
            title,
            modifier = Modifier.weight(1f),
            color = Navy,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1
        )
        extraAction?.invoke()
        IconButton(onClick = onCalendar, modifier = Modifier.size(38.dp)) {
            FeatureArtwork(R.drawable.calendar_schedule, Modifier.size(28.dp), "Kalender")
        }
        IconButton(onClick = onHelp, modifier = Modifier.size(38.dp)) {
            FeatureArtwork(R.drawable.help_center, Modifier.size(28.dp), "Bantuan")
        }
    }
}

@Composable
internal fun PageShell(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().background(Warm).verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        content = content
    )
}

@Composable
private fun LoginScreen(busy: Boolean, onLogin: () -> Unit) {
    PageShell {
        BrandHeader()
        Spacer(Modifier.height(18.dp))
        Text("Selamat datang kembali.", color = Navy, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold, lineHeight = MaterialTheme.typography.headlineMedium.lineHeight)
        Text("Mulai hari kerja dengan tenang. Kelola kehadiran dan informasi karyawan dalam satu tempat.", color = Muted, style = MaterialTheme.typography.bodyLarge)
        Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Masuk ke akun", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("Gunakan akun Google perusahaan atau akun Google yang akan didaftarkan.", color = Muted)
                Button(onClick = onLogin, enabled = !busy, modifier = Modifier.fillMaxWidth().height(54.dp), colors = ButtonDefaults.buttonColors(containerColor = Teal), shape = androidx.compose.foundation.shape.RoundedCornerShape(13.dp)) {
                    Text(if (busy) "Menghubungkan..." else "Masuk dengan Google", fontWeight = FontWeight.Bold)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(color = TealPale, shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)) { Text("✓", Modifier.padding(horizontal = 9.dp, vertical = 5.dp), color = Teal, fontWeight = FontWeight.Bold) }
                    Text("Data pendaftaran dan kehadiran tersinkron dengan sistem perusahaan.", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("AREA KERJA TERVERIFIKASI", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                Text("Lokasi dan identitas diperiksa sebelum absensi", color = Navy, fontWeight = FontWeight.SemiBold)
                Text("Pastikan kamera dan GPS perangkat aktif ketika melakukan pendaftaran maupun absensi.", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        Text("BELGINDO RAYA  •  SISTEM KEHADIRAN", color = Muted, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}

@Composable
private fun PendingScreen(contact: String, busy: Boolean, onRefresh: () -> Unit, onLogout: () -> Unit, onCancel: () -> Unit) {
    var confirmCancel by remember { mutableStateOf(false) }
    if (confirmCancel) AlertDialog(onDismissRequest = { confirmCancel = false },
        title = { Text("Batalkan pendaftaran?") },
        text = { Text("Data diri dan foto KTP Anda akan dihapus. Untuk melamar lagi, Anda harus mengisi formulir dari awal.") },
        confirmButton = { TextButton({ confirmCancel = false; onCancel() }) { Text("Ya, batalkan") } },
        dismissButton = { TextButton({ confirmCancel = false }) { Text("Tidak") } })
    CandidateStatusPage("MENUNGGU", "Pendaftaran diterima", "Data diri dan foto KTP sudah dikirim untuk diperiksa HR. Pada tahap ini belum diambil foto wajah atau data biometrik.", contact, busy, onRefresh, onLogout, artwork = R.drawable.hourglass) {
        Text("HR akan menghubungi Anda jika mengundang interview. Periksa status kembali nanti; aplikasi juga memperbarui status otomatis saat tetap terbuka.", color = Muted)
        OutlinedButton(onClick = { confirmCancel = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text("Batal", color = androidx.compose.ui.graphics.Color(0xFFB42318))
        }
    }
}

@Composable
private fun InvitationScreen(emp: Employee, contact: String, busy: Boolean, onEnroll: () -> Unit, onRespond: (String, String) -> Unit, onCancel: () -> Unit, onRefresh: () -> Unit, onLogout: () -> Unit) {
    var showDecline by remember { mutableStateOf(false) }
    var reason by remember { mutableStateOf("") }
    if (showDecline) AlertDialog(onDismissRequest = { showDecline = false },
        title = { Text("Tidak dapat hadir") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Tulis alasan Anda untuk dibaca HR, misalnya ada keadaan darurat.")
                OutlinedTextField(value = reason, onValueChange = { reason = it.take(500) }, label = { Text("Alasan") },
                    minLines = 3, modifier = Modifier.fillMaxWidth())
                Button(onClick = { showDecline = false; onRespond("cannot_attend", reason.trim()) },
                    enabled = reason.trim().length >= 5, modifier = Modifier.fillMaxWidth()) { Text("Minta jadwal ulang") }
                OutlinedButton(onClick = { showDecline = false; onCancel() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Batalkan pendaftaran", color = androidx.compose.ui.graphics.Color(0xFFB42318))
                }
                Text("Membatalkan akan menghapus data diri dan foto KTP Anda.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton({ showDecline = false }) { Text("Kembali") } })
    val until = emp.faceEnrollmentUntil?.toDate()?.time ?: 0L
    val gateOpen = until > System.currentTimeMillis()
    CandidateStatusPage("UNDANGAN INTERVIEW", "Anda diundang", "${invitationLabel(emp)}\n\nPersiapkan diri dan hadir sesuai jadwal yang diberikan HR.", contact, busy, onRefresh, onLogout, artwork = R.drawable.holiday_calendar) {
        HorizontalDivider(color = Line)
        when (emp.interviewResponse) {
            "attending" -> Text("Konfirmasi: Anda menyatakan akan hadir.", color = Teal, fontWeight = FontWeight.SemiBold)
            "cannot_attend" -> Text("Konfirmasi: Anda tidak dapat hadir. Menunggu jadwal ulang dari HR.", color = Muted, fontWeight = FontWeight.SemiBold)
            else -> {
                Text("Mohon konfirmasi kehadiran Anda agar HR dapat membuka pendaftaran wajah saat jadwal interview.", color = Muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onRespond("attending", "") }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("Saya akan hadir") }
                    OutlinedButton(onClick = { showDecline = true }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("Tidak dapat hadir") }
                }
            }
        }
        Text(if (gateOpen) "Pendaftaran wajah dibuka HR hingga ${formatLocalDateTime(emp.faceEnrollmentUntil)}." else "Pendaftaran wajah belum dibuka HR atau jendela dua jamnya sudah berakhir.", color = Muted)
        if (gateOpen && emp.interviewResponse == "attending") Button(onEnroll, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp), colors = ButtonDefaults.buttonColors(containerColor = Teal), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) { Text("Lanjut ke persetujuan dan pendaftaran wajah", fontWeight = FontWeight.Bold) }
        else Text("Jika jendela pendaftaran telah berakhir, hubungi HR untuk membukanya kembali.", color = Ink, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun FaceReadyScreen(contact: String, busy: Boolean, onRefresh: () -> Unit, onLogout: () -> Unit) {
    CandidateStatusPage("WAJAH TEREGISTRASI", "Silakan kembali ke HR", "Pendaftaran wajah berhasil diterima. Akun Anda belum aktif dan belum dapat digunakan untuk absensi.", contact, busy, onRefresh, onLogout, artwork = R.drawable.face_verification) {
        Text("HR akan meninjau data, menetapkan jabatan, dan mengaktifkan akun. Silakan kembali/temui HR untuk melanjutkan tahap tersebut.", color = Muted)
    }
}

@Composable
private fun RejectedScreen(rejection: RegistrationRejection, busy: Boolean, onRefresh: () -> Unit, onLogout: () -> Unit) {
    val expiry = rejection.expiresAt?.toDate()?.let { formatDate(it.time) } ?: "belum tersedia"
    CandidateStatusPage("PENDAFTARAN DITOLAK", "Status pendaftaran: ditolak", "HR telah menolak pendaftaran ini. Silakan hubungi HR jika memerlukan informasi lebih lanjut.", "", busy, onRefresh, onLogout, artwork = R.drawable.security_warning) {
        Text("Pendaftaran ulang tersedia setelah: $expiry", color = Muted)
        Text("Data identitas/KTP pendaftaran sebelumnya telah dihapus oleh HR.", color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun CandidateStatusPage(
    label: String, title: String, message: String, contact: String, busy: Boolean,
    onRefresh: () -> Unit, onLogout: () -> Unit,
    artwork: Int = R.drawable.hourglass,
    extra: @Composable ColumnScope.() -> Unit
) {
    PageShell {
        BrandHeader()
        Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
            Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.Start, verticalArrangement = Arrangement.spacedBy(13.dp)) {
                FeatureArtwork(artwork, Modifier.fillMaxWidth().height(142.dp), title)
                Surface(color = AmberPale, shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp)) { Text(label, Modifier.padding(horizontal = 12.dp, vertical = 7.dp), color = androidx.compose.ui.graphics.Color(0xFF9A6700), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold) }
                Text(title, color = Navy, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(message, color = Muted)
                extra()
                if (contact.isNotBlank()) Text("Kontak HR: $contact", color = Ink, fontWeight = FontWeight.Medium)
                Button(onClick = onRefresh, enabled = !busy, modifier = Modifier.fillMaxWidth().height(50.dp), colors = ButtonDefaults.buttonColors(containerColor = Teal), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) { Text(if (busy) "Memeriksa..." else "Periksa status pendaftaran") }
                OutlinedButton(onClick = onLogout, modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) { Text("Keluar", color = Navy) }
            }
        }
    }
}

private fun invitationLabel(emp: Employee): String {
    val time = emp.interviewAt?.let { formatLocalDateTime(it) } ?: "jadwal belum ditentukan"
    val note = emp.interviewNote.trim().ifBlank { "lokasi/catatan akan diinformasikan HR" }
    return "Diundang interview: $time, $note"
}

private fun formatLocalDateTime(timestamp: Ts?): String =
    timestamp?.let { formatTimestamp(it.toDate().time) } ?: "belum ditentukan"

private fun formatTimestamp(epochMillis: Long): String = try {
    val fmt = DateTimeFormatter.ofPattern("EEEE, dd MMM, HH.mm", Locale("id", "ID"))
    NameFmt.title(java.time.Instant.ofEpochMilli(epochMillis).atZone(Config.ZONE).format(fmt))
} catch (_: Exception) { "jadwal belum tersedia" }

private fun formatDate(epochMillis: Long): String = try {
    val fmt = DateTimeFormatter.ofPattern("dd MMMM yyyy", Locale("id", "ID"))
    NameFmt.title(java.time.Instant.ofEpochMilli(epochMillis).atZone(Config.ZONE).format(fmt))
} catch (_: Exception) { "tanggal belum tersedia" }

@Composable
private fun Centered(title: String, body: String, content: @Composable ColumnScope.() -> Unit = {}) {
    Column(Modifier.fillMaxSize().background(Warm).padding(24.dp).verticalScroll(rememberScrollState()), Arrangement.Center, Alignment.CenterHorizontally) {
        BrandHeader()
        Spacer(Modifier.height(28.dp))
        Text(title, color = Navy, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        if (body.isNotEmpty()) { Spacer(Modifier.height(12.dp)); Text(body, color = Muted) }
        Spacer(Modifier.height(20.dp)); content()
    }
}

@Composable
private fun SectionHeading(title: String, artwork: Int, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        FeatureArtwork(artwork, Modifier.size(42.dp), title)
        Text(
            title,
            color = Navy,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.ExtraBold,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun HomeScreen(
    emp: Employee, officeConfig: OfficeConfig, today: DocumentSnapshot?, history: List<DayRecord>,
    permissions: List<PermissionRecord>, overtimes: List<OvertimeRecord>, overtimeToday: DocumentSnapshot?,
    onIn: () -> Unit, onOut: () -> Unit, onStartOvertime: (String, String) -> Unit,
    onRequest: (String, String, String, String, String, String?, List<ByteArray>) -> Unit,
    onCorrection: suspend (String, String, String, String) -> Unit,
    onLogout: () -> Unit, onRefresh: () -> Unit
) {
    val ctx = LocalContext.current
    var showAbsenLog by remember { mutableStateOf(false) }
    if (showAbsenLog) AbsenLogDialog(emp.uid, ctx, officeConfig) { showAbsenLog = false }
    var networkAvailable by remember { mutableStateOf(DeviceStatus.hasValidatedInternet(ctx)) }
    var deviceSecurity by remember { mutableStateOf(SecurityGuard.check(ctx)) }
    LaunchedEffect(Unit) {
        while (true) {
            networkAvailable = DeviceStatus.hasValidatedInternet(ctx)
            delay(5000)
        }
    }
    var notificationAllowed by remember { mutableStateOf(Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notificationAllowed = it }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notificationAllowed = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    val correctionScope = rememberCoroutineScope()
    var showAttendanceCorrection by remember { mutableStateOf(false) }
    var correctionDate by remember { mutableStateOf(LocalDate.now(Config.ZONE).toString()) }
    var correctionType by remember { mutableStateOf("masuk") }
    var correctionTime by remember { mutableStateOf("") }
    var correctionReason by remember { mutableStateOf("") }
    var correctionBusy by remember { mutableStateOf(false) }
    var correctionMessage by remember { mutableStateOf<String?>(null) }
    var selectedTab by remember { mutableIntStateOf(0) }
    // Riwayat navigasi tab: tombol Back mengembalikan halaman sebelumnya,
    // bukan langsung menutup Activity. Dialog Compose tetap menangani Back-nya sendiri.
    val tabBackStack = remember { mutableStateListOf<Int>() }
    fun navigateToTab(tab: Int) {
        if (tab != selectedTab) {
            if (tabBackStack.size >= 30) tabBackStack.removeAt(0)
            tabBackStack.add(selectedTab)
            selectedTab = tab
        }
    }
    fun navigateBackToPreviousTabOrHome() {
        if (tabBackStack.isNotEmpty()) {
            selectedTab = tabBackStack.removeAt(tabBackStack.lastIndex)
        } else if (selectedTab != 0) {
            selectedTab = 0
        }
    }
    androidx.activity.compose.BackHandler(enabled = tabBackStack.isNotEmpty()) {
        navigateBackToPreviousTabOrHome()
    }
    var jenisRiwayat by remember { mutableIntStateOf(0) }
    var attendanceYear by remember { mutableIntStateOf(LocalDate.now(Config.ZONE).year) }
    var annualHistoryRows by remember { mutableStateOf<List<DayRecord>>(emptyList()) }
    var annualHistoryLoading by remember { mutableStateOf(false) }
    var annualHistoryError by remember { mutableStateOf<String?>(null) }
    var privateMasterPhotoUrl by remember(emp.masterPhoto) { mutableStateOf<String?>(null) }
    var expandedProfilePhoto by remember { mutableStateOf(false) }
    var expandedProfileQr by remember { mutableStateOf<Bitmap?>(null) }
    androidx.activity.compose.BackHandler(enabled = expandedProfilePhoto || expandedProfileQr != null) {
        expandedProfilePhoto = false
        expandedProfileQr = null
    }
    LaunchedEffect(emp.uid, emp.masterPhoto) {
        privateMasterPhotoUrl = if (emp.masterPhoto.isNotBlank()) runCatching { Repo.myMasterPhotoUrl() }.getOrNull() else null
    }
    var rIn by remember { mutableStateOf(Reminders.remindIn(ctx)) }
    var rOut by remember { mutableStateOf(Reminders.remindOut(ctx)) }
    var showAbsence by remember { mutableStateOf(false) }
    var showOvertime by remember { mutableStateOf(false) }
    var showCalendar by remember { mutableStateOf(false) }

    // State untuk ketersediaan tim
    var showTeamAvailability by remember { mutableStateOf(false) }
    var teamAvailBusy by remember { mutableStateOf(false) }
    var teamAvailError by remember { mutableStateOf<String?>(null) }
    var teamAvailabilityRows by remember { mutableStateOf<List<Map<String, Any?>>>(emptyList()) }
    var teamAvailStart by remember { mutableStateOf(LocalDate.now(Config.ZONE).toString()) }
    var teamAvailEnd by remember { mutableStateOf(LocalDate.now(Config.ZONE).toString()) }

    // State untuk pengajuan perubahan data profil
    var showEditPhone by remember { mutableStateOf(false) }
    var editPhoneValue by remember { mutableStateOf("") }
    var showEditAddress by remember { mutableStateOf(false) }
    var editAddressValue by remember { mutableStateOf("") }
    var showEditEmergency by remember { mutableStateOf(false) }
    var editEmergencyIndex by remember { mutableIntStateOf(-1) }
    var emergencyDraft by remember { mutableStateOf(EmergencyContact()) }
    var profileEditMessage by remember { mutableStateOf<String?>(null) }
    var showProfileSent by remember { mutableStateOf(false) }
    var overtimeReason by remember { mutableStateOf("") }
    val scheduleDate = LocalDate.now(Config.ZONE)
    val effectiveWorkEnd = WorkSchedule.endTime(scheduleDate, emp.workEnd, emp.shiftLabel)
    val effectiveWorkStart = WorkSchedule.startTime(scheduleDate, emp.workStart, emp.shiftLabel)
    var overtimeEndTime by remember(emp.workEnd, emp.shiftLabel, scheduleDate) { mutableStateOf(WorkSchedule.overtimeDefaultEnd(scheduleDate, emp.workEnd, emp.shiftLabel)) }
    var calendarMonth by remember { mutableStateOf(LocalDate.now(Config.ZONE).withDayOfMonth(1)) }
    var selectedCalendarDate by remember { mutableStateOf(LocalDate.now(Config.ZONE)) }
    val calendarYear = calendarMonth.year
    var holidayRows by remember { mutableStateOf<List<Map<String, Any?>>>(emptyList()) }
    var calendarLoading by remember { mutableStateOf(false) }
    var calendarError by remember { mutableStateOf<String?>(null) }
    var mandorRows by remember { mutableStateOf<List<Map<String, Any?>>>(emptyList()) }
    var mandorLoading by remember { mutableStateOf(false) }
    var mandorActionId by remember { mutableStateOf<String?>(null) }
    var mandorMessage by remember { mutableStateOf<String?>(null) }
    val mandorScope = rememberCoroutineScope()
    if (emp.isCoordinator) PopupIzinMandor()
    LaunchedEffect(emp.uid, emp.isCoordinator) {
        if (emp.isCoordinator) {
            while (true) {
                mandorLoading = mandorRows.isEmpty()
                try { mandorRows = Repo.mandorOvertimes(); mandorMessage = null }
                catch (e: Exception) { mandorMessage = e.message ?: "Gagal memuat pengajuan lembur tim." }
                finally { mandorLoading = false }
                delay(15_000)
            }
        } else { mandorRows = emptyList() }
    }
    fun decideMandorOvertime(id: String, decision: String) {
        mandorScope.launch {
            mandorActionId = id
            try {
                Repo.reviewMandorOvertime(id, decision)
                mandorRows = Repo.mandorOvertimes()
                mandorMessage = if (decision == "approved") "Pengajuan lembur berhasil disetujui." else "Pengajuan lembur ditolak."
            } catch (e: Exception) { mandorMessage = e.message ?: "Keputusan gagal disimpan." }
            finally { mandorActionId = null }
        }
    }
    var notices by remember { mutableStateOf<List<Map<String, Any?>>>(emptyList()) }
    var correctionHistory by remember { mutableStateOf<List<Map<String, Any?>>>(emptyList()) }
    var employmentHistory by remember { mutableStateOf<List<Map<String, Any?>>>(emptyList()) }
    var leaveSummary by remember { mutableStateOf<Map<String, Any?>?>(null) }
    var leaveSummaryMessage by remember { mutableStateOf<String?>(null) }
    var leaveYear by remember { mutableIntStateOf(LocalDate.now(Config.ZONE).year) }
    var employmentHistoryMessage by remember { mutableStateOf<String?>(null) }
    var warningLetters by remember { mutableStateOf<List<Map<String, Any?>>>(emptyList()) }
    var noticeStatus by remember { mutableStateOf<String?>(null) }
    var selectedNotice by remember { mutableStateOf<Map<String, Any?>?>(null) }
    var noticeFilter by remember { mutableStateOf("Semua") }
    fun noticeId(n: Map<String, Any?>): String = (n["id"] ?: n["\u0024id"] ?: "${n["waktu"]}|${n["judul"]}").toString()
    val unreadNoticeCount = notices.count { it["read"] != true }
    // Popup pemberitahuan saat aplikasi dibuka: pesan belum dibaca ditampilkan
    // sekali per ID (penanda disimpan lokal di perangkat, bukan kolom server),
    // dengan tombol Tutup, tertutup saat klik di luar, dan dapat diperluas
    // menampilkan seluruh pesan bila jumlah pesan lebih dari satu.
    var noticePopup by remember { mutableStateOf<List<Map<String, Any?>>>(emptyList()) }
    var showNoticePopup by remember { mutableStateOf(false) }
    var noticePopupExpanded by remember { mutableStateOf(false) }
    fun popupIdsTersimpan(): MutableSet<String> =
        ctx.getSharedPreferences("popup_pemberitahuan", Context.MODE_PRIVATE).getStringSet("shown_ids", emptySet())?.toMutableSet() ?: mutableSetOf()
    fun tandaiPopupTampil(ids: List<String>) {
        if (ids.isEmpty()) return
        val sp = ctx.getSharedPreferences("popup_pemberitahuan", Context.MODE_PRIVATE)
        val gabung = (sp.getStringSet("shown_ids", emptySet()) ?: emptySet()) + ids.toSet()
        val trim = if (gabung.size > 500) gabung.toList().takeLast(400).toSet() else gabung
        sp.edit().putStringSet("shown_ids", trim).apply()
    }
    LaunchedEffect(notices) {
        if (notices.isNotEmpty() && !showNoticePopup) {
            val sudah = popupIdsTersimpan()
            val baru = notices.filter { it["read"] != true && noticeId(it) !in sudah }
            if (baru.isNotEmpty()) {
                noticePopup = baru
                noticePopupExpanded = false
                showNoticePopup = true
            }
        }
    }
    var gpsBusy by remember { mutableStateOf(false) }
    var gpsDragX by remember { mutableFloatStateOf(0f) }
    var gpsDragY by remember { mutableFloatStateOf(0f) }
    var gpsFabSize by remember { mutableStateOf(IntSize.Zero) }
    val screenConfig = LocalConfiguration.current
    val density = LocalDensity.current
    val screenWidthPx = with(density) { screenConfig.screenWidthDp.dp.roundToPx() }
    val screenHeightPx = with(density) { screenConfig.screenHeightDp.dp.roundToPx() }
    val gpsDragEdgePx = with(density) { 16.dp.roundToPx() }
    val gpsScope = rememberCoroutineScope()
    LaunchedEffect(selectedTab, attendanceYear) {
        if (selectedTab == 6) deviceSecurity = SecurityGuard.check(ctx)
        if (selectedTab == 0 || selectedTab == 3 || selectedTab == 10) {
            noticeStatus = "Memuat…"
            noticeStatus = try {
                notices = Repo.notifications()
                warningLetters = Repo.warningLetters()
                if (notices.isEmpty() && warningLetters.isEmpty()) "Belum ada pemberitahuan atau surat peringatan." else null
            } catch (e: Exception) { "Pemberitahuan gagal dimuat: ${e.message}" }
        }
        if (selectedTab == 1) {
            annualHistoryLoading = true
            annualHistoryError = null
            try {
                annualHistoryRows = Repo.historyForYear(emp.uid, emp, attendanceYear)
                correctionHistory = Repo.attendanceCorrections()
            } catch (e: Exception) {
                annualHistoryError = "Riwayat tahunan gagal dimuat: ${e.message ?: "periksa koneksi."}"
            } finally { annualHistoryLoading = false }
        }
        if (selectedTab == 8) {
            leaveSummaryMessage = "Memuat saldo cuti…"
            try {
                leaveSummary = Repo.leaveSummary(leaveYear)
                leaveSummaryMessage = null
            } catch (e: Exception) {
                leaveSummaryMessage = "Saldo cuti belum dapat dimuat: ${e.message ?: "periksa koneksi."}"
            }
        }
        if (selectedTab == 4) {
            employmentHistoryMessage = "Memuat riwayat kepegawaian…"
            try {
                employmentHistory = Repo.employmentHistory()
                employmentHistoryMessage = if (employmentHistory.isEmpty()) "Belum ada perubahan status yang tercatat." else null
            } catch (e: Exception) {
                employmentHistoryMessage = "Riwayat perubahan status belum dapat dimuat: ${e.message ?: "periksa koneksi."}"
            }
        }
    }
    fun refreshGps() {
        if (gpsBusy) return
        gpsBusy = true
        gpsScope.launch {
            val pesan = try {
                val loc = Geo.currentLocation(ctx)
                if (loc == null) "Lokasi belum didapat. Pastikan GPS aktif." else {
                    val jarak = Geo.distanceM(loc.latitude, loc.longitude, officeConfig.lat, officeConfig.lng)
                    "GPS diperbarui: ${jarak.toInt()} m dari kantor, akurasi ±${loc.accuracy.toInt()} m"
                }
            } catch (e: Exception) { "Gagal memperbarui GPS: ${e.message}" }
            android.widget.Toast.makeText(ctx, pesan, android.widget.Toast.LENGTH_LONG).show()
            gpsBusy = false
        }
    }
    LaunchedEffect(selectedTab, calendarYear) {
        if (selectedTab == 0) {
            calendarLoading = true
            calendarError = null
            try { holidayRows = Repo.holidays(calendarYear) }
            catch (e: Exception) { calendarError = "Kalender belum dapat dimuat. Periksa koneksi lalu coba lagi." }
            finally { calendarLoading = false }
        }
    }
    val inTs = today?.getTimestamp("checkIn.ts")
    val outTs = today?.getTimestamp("checkOut.ts")
    // Evaluasi jam pulang memakai zona waktu kantor (Asia/Jakarta). UI diperbarui
    // berkala agar tombol lembur baru muncul setelah jadwal pulang terlewati.
    var currentTime by remember { mutableStateOf(LocalTime.now(Config.ZONE)) }
    var liveOvertime by remember(overtimeToday?.id) { mutableStateOf(overtimeToday) }
    // Disegarkan berkala agar persetujuan pulang cepat dari HR terbaca tanpa membuka ulang aplikasi.
    var livePermissions by remember { mutableStateOf<List<PermissionRecord>>(emptyList()) }
    LaunchedEffect(emp.uid) {
        var tick = 0
        while (true) {
            currentTime = LocalTime.now(Config.ZONE)
            liveOvertime = try { Repo.activeOvertime(emp.uid) } catch (_: Exception) { liveOvertime }
            if (tick++ % 4 == 0) livePermissions = try { Repo.permissionHistory(emp.uid) } catch (_: Exception) { livePermissions }
            delay(15_000)
        }
    }
    val afterWorkEnd = WorkSchedule.isWorkDay(scheduleDate, emp.workDays) && runCatching { !currentTime.isBefore(LocalTime.parse(effectiveWorkEnd)) }.getOrDefault(false)
    val otStatusForLock = liveOvertime?.getString("status") ?: "none"
    val otEndTime = liveOvertime?.getString("endTime")
    val overtimeLocked = otStatusForLock in listOf("approved", "hr_pending") && runCatching {
        val end = LocalTime.parse(otEndTime ?: LocalTime.parse(effectiveWorkEnd).plusHours(4).format(DateTimeFormatter.ofPattern("HH:mm")))
        currentTime.isBefore(end.minusMinutes(5))
    }.getOrDefault(true)
    // Absen pulang aktif 5 menit sebelum jam pulang, kecuali ada izin pulang cepat yang disetujui.
    val scheduledEnd = today?.getString("schedule.endTime") ?: effectiveWorkEnd
    val outOpensAt = runCatching { LocalTime.parse(scheduledEnd).minusMinutes(5) }.getOrNull()
    val todayText = scheduleDate.toString()
    val earlyOutApproved = (permissions + livePermissions).any {
        it.category.contains("pulang lebih cepat", ignoreCase = true) && it.status == "approved" &&
            todayText >= it.date && todayText <= it.endDate.ifBlank { it.date }
    }
    val tooEarly = !earlyOutApproved && outOpensAt != null && currentTime.isBefore(outOpensAt)
    val clockOutLocked = inTs != null && (overtimeLocked || tooEarly)
    // Kunci absen masuk mengikuti izin terlambat; server tetap memeriksa ulang saat absen dikirim.
    var gate by remember(emp.uid) { mutableStateOf<org.json.JSONObject?>(null) }
    LaunchedEffect(emp.uid, inTs == null) {
        while (inTs == null) {
            gate = try { Api.call("status_absen_masuk") } catch (_: Exception) { gate }
            currentTime = LocalTime.now(Config.ZONE)
            delay(15_000)
        }
    }
    val checkInNotice: String? = gate?.takeIf { inTs == null }?.let { g ->
        val now = currentTime.hour * 60 + currentTime.minute
        val start = g.optInt("start")
        fun jam(m: Int) = "%02d:%02d".format(m / 60, m % 60)
        when (g.optString("state")) {
            "jendela" -> {
                val from = g.optInt("from"); val until = g.optInt("until")
                if (now < from) "Sesuai izin Anda, absen masuk dibuka pukul ${jam(from)}" + (if (until < 24 * 60) " sampai ${jam(until)}." else ".")
                else if (now > until) "Waktu izin (${jam(from)} - ${jam(until)}) sudah lewat. Ajukan Izin Datang Terlambat lagi."
                else null
            }
            "menunggu" -> if (now > start + 5) "Absen masuk terkunci. Pengajuan izin terlambat menunggu persetujuan HR." else null
            "normal" -> if (now > start + 5) "Absen masuk terkunci sejak ${jam(start + 5)}. Ajukan Izin Datang Terlambat." else null
            else -> null
        }
    }
    val checkInLocked = checkInNotice != null
    val contentScrollState = rememberScrollState()
    var pullDistance by remember { mutableFloatStateOf(0f) }
    val pullThresholdPx = with(LocalDensity.current) { 76.dp.toPx() }
    val pullRefreshConnection = remember(contentScrollState, onRefresh, pullThresholdPx) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (contentScrollState.value == 0 && available.y > 0f) pullDistance += available.y
                return Offset.Zero
            }
            override suspend fun onPreFling(available: Velocity): Velocity {
                if (contentScrollState.value == 0 && pullDistance >= pullThresholdPx) onRefresh()
                pullDistance = 0f
                return Velocity.Zero
            }
        }
    }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val drawerScope = rememberCoroutineScope()
    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    BrandHeader("MENU KARYAWAN")
                    Text(emp.name, color = Navy, fontWeight = FontWeight.Bold)
                    Text(emp.position, color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider(color = Line)
                val menuItems = buildList {
                    add(Triple(0, R.drawable.home_house, "Beranda")); add(Triple(3, R.drawable.notification_bell, "Pemberitahuan")); add(Triple(1, R.drawable.attendance_history, "Riwayat Absensi"))
                    if (emp.isCoordinator || emp.position.contains("kepala bagian", true)) add(Triple(7, R.drawable.team_approval, "Persetujuan Lembur Tim"))
                    add(Triple(10, R.drawable.ic_peringatan, "Peringatan Saya")); add(Triple(8, R.drawable.leave_request, "Saldo & Riwayat Cuti")); add(Triple(4, R.drawable.employee_profile, "Profil Saya")); add(Triple(6, R.drawable.ic_settings_gear, "Pengaturan"))
                }
                menuItems.forEach { (tab, artwork, label) ->
                    NavigationDrawerItem(
                        icon = { FeatureArtwork(artwork, Modifier.size(28.dp), label) },
                        label = { Text(label, fontWeight = if (selectedTab == tab) FontWeight.Bold else FontWeight.Medium) },
                        selected = selectedTab == tab,
                        onClick = { navigateToTab(tab); drawerScope.launch { drawerState.close() } },
                        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                    )
                }
                Spacer(Modifier.weight(1f))
                NavigationDrawerItem(icon = { FeatureArtwork(R.drawable.exit_door, Modifier.size(28.dp), "Keluar") }, label = { Text("Keluar") }, selected = false,
                    onClick = { drawerScope.launch { drawerState.close() }; onLogout() }, modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding))
                Spacer(Modifier.height(12.dp))
            }
        }
    ) {
    Scaffold(
        containerColor = Warm,
        floatingActionButton = {
            if (selectedTab == 0) {
                FloatingActionButton(
                    onClick = { refreshGps() },
                    modifier = Modifier
                        .onSizeChanged { gpsFabSize = it }
                        .offset {
                            val minX = -(screenWidthPx - gpsFabSize.width - gpsDragEdgePx).coerceAtLeast(0).toFloat()
                            val minY = -(screenHeightPx - gpsFabSize.height - gpsDragEdgePx).coerceAtLeast(0).toFloat()
                            val max = gpsDragEdgePx.toFloat()
                            IntOffset(gpsDragX.coerceIn(minX, max).roundToInt(), gpsDragY.coerceIn(minY, max).roundToInt())
                        }
                        .pointerInput(screenWidthPx, screenHeightPx, gpsFabSize, gpsDragEdgePx) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                // FAB berjangkar di kanan-bawah Scaffold: offset negatif
                                // memindahkannya ke kiri/atas. Batasi agar seluruh tombol
                                // tetap berada di dalam viewport.
                                val minX = -(screenWidthPx - gpsFabSize.width - gpsDragEdgePx).coerceAtLeast(0).toFloat()
                                val minY = -(screenHeightPx - gpsFabSize.height - gpsDragEdgePx).coerceAtLeast(0).toFloat()
                                val max = gpsDragEdgePx.toFloat()
                                gpsDragX = (gpsDragX + dragAmount.x).coerceIn(minX, max)
                                gpsDragY = (gpsDragY + dragAmount.y).coerceIn(minY, max)
                            }
                        },
                    containerColor = Teal,
                    contentColor = androidx.compose.ui.graphics.Color.White
                ) {
                    FeatureArtwork(R.drawable.location_map, Modifier.size(30.dp), "Perbarui lokasi")
                }
            }
        },
        bottomBar = {
            if (selectedTab != 9) NavigationBar(containerColor = androidx.compose.ui.graphics.Color.White) {
                NavigationBarItem(selected = selectedTab == 0, onClick = { navigateToTab(0) },
                    icon = { FeatureArtwork(R.drawable.home_house, Modifier.size(26.dp), "Beranda") }, label = { Text("Beranda") })
                NavigationBarItem(selected = selectedTab == 3, onClick = { navigateToTab(3) },
                    icon = {
                        Box {
                            FeatureArtwork(R.drawable.notification_bell, Modifier.size(26.dp), "Pemberitahuan")
                            if (unreadNoticeCount > 0) Box(Modifier.align(Alignment.TopEnd).offset(x = 10.dp, y = (-7).dp)
                                .defaultMinSize(minWidth = 17.dp, minHeight = 17.dp)
                                .background(androidx.compose.ui.graphics.Color(0xFFD92D20), androidx.compose.foundation.shape.CircleShape)
                                .padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                                Text(if (unreadNoticeCount > 99) "99+" else unreadNoticeCount.toString(), color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            }
                        }
                    }, label = { Text("Pemberitahuan") })
                // Tombol ABSEN adalah item ketiga pada menu bawah, bukan tombol di konten Beranda.
                NavigationBarItem(selected = false, enabled = outTs == null && !clockOutLocked && !checkInLocked,
                    onClick = { if (inTs == null) onIn() else onOut() },
                    icon = {
                        Box(Modifier.offset(y = (-5).dp).size(50.dp)
                            .background(Teal, androidx.compose.foundation.shape.CircleShape),
                            contentAlignment = Alignment.Center) {
                            FeatureArtwork(R.drawable.camera_face_scan, Modifier.size(34.dp), "Absen")
                        }
                    },
                    label = { Text("ABSEN", fontWeight = FontWeight.Bold) })
                NavigationBarItem(selected = selectedTab == 1, onClick = { navigateToTab(1) },
                    icon = { FeatureArtwork(R.drawable.attendance_history, Modifier.size(26.dp), "Riwayat") }, label = { Text("Riwayat") })
                NavigationBarItem(selected = selectedTab == 4, onClick = { navigateToTab(4) },
                    icon = { FeatureArtwork(R.drawable.employee_profile, Modifier.size(26.dp), "Profil") }, label = { Text("Profil") })
            }
        }
    ) { inset ->
        Column(Modifier.fillMaxSize().background(Warm).nestedScroll(pullRefreshConnection).verticalScroll(contentScrollState)
            .padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = inset.calculateBottomPadding() + if (selectedTab == 0) 90.dp else 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (selectedTab != 0) {
                val pageTitle = when (selectedTab) {
                    1 -> "Riwayat absensi"
                    2 -> "Absensi"
                    3 -> "Pemberitahuan"
                    4 -> "Profil karyawan"
                    6 -> "Pengaturan"
                    7 -> "Persetujuan lembur tim"
                    8 -> "Cuti tahunan saya"
                    9 -> "Pusat bantuan"
                    10 -> "Peringatan Saya"
                    else -> "Portal BR"
                }
                val pageIcon = when (selectedTab) {
                    1 -> R.drawable.attendance_history
                    2 -> R.drawable.attendance_clock
                    3 -> R.drawable.notification_bell
                    4 -> R.drawable.employee_profile
                    6 -> R.drawable.ic_settings_gear
                    7 -> R.drawable.team_approval
                    8 -> R.drawable.leave_request
                    9 -> R.drawable.help_center
                    10 -> R.drawable.ic_peringatan
                    else -> R.drawable.home_house
                }
                CompactPageHeader(
                    pageTitle, pageIcon,
                    onCalendar = { showCalendar = true },
                    onHelp = { if (selectedTab != 9) navigateToTab(9) },
                    extraAction = when (selectedTab) {
                        9 -> ({ TextButton(onClick = { navigateBackToPreviousTabOrHome() }) { Text("Kembali") } })
                        else -> null
                    }
                )
            }
            when (selectedTab) {
                0 -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Surface(
                                onClick = { drawerScope.launch { drawerState.open() } },
                                color = androidx.compose.ui.graphics.Color.Transparent,
                                shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                                modifier = Modifier.size(42.dp)
                            ) {
                                Image(
                                    painter = painterResource(id = R.drawable.portal_br_logo),
                                    contentDescription = "Logo Portal BR",
                                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            Text("Portal BR", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            IconButton(onClick = { showCalendar = true }) { FeatureArtwork(R.drawable.calendar_schedule, Modifier.size(28.dp), "Kalender") }
                            IconButton(onClick = { navigateToTab(9) }) { FeatureArtwork(R.drawable.help_center, Modifier.size(28.dp), "Bantuan") }
                        }
                    }
                    Text(
                        scheduleDate.format(DateTimeFormatter.ofPattern("EEEE, dd MMMM yyyy", Locale("id", "ID"))).replaceFirstChar { it.titlecase(Locale("id", "ID")) },
                        color = Navy,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(8.dp))
                    Card(
                        colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Line)
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 17.dp, vertical = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Selamat Datang", color = Muted, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                                Text(emp.name, color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                                Text(emp.position, color = Teal, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            }
                            val qrSaya = remember(emp.employeeId) { if (emp.employeeId.isBlank()) null else makeQrBitmap(emp.employeeId) }
                            if (qrSaya != null) Image(bitmap = qrSaya.asImageBitmap(), contentDescription = "Barcode QR ID karyawan", modifier = Modifier.size(86.dp).clickable { expandedProfileQr = qrSaya })
                            else FeatureArtwork(R.drawable.employee_badge, Modifier.size(86.dp), "Profil karyawan")
                        }
                    }
                    if (!networkAvailable) {
                        Row(
                            Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Color(0xFFFFF1E8), androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            FeatureArtwork(R.drawable.office_wifi, Modifier.size(42.dp), "Koneksi internet")
                            Text("Koneksi internet tidak tersedia. Absensi membutuhkan koneksi aktif ke server dan tidak disimpan secara offline.", color = androidx.compose.ui.graphics.Color(0xFF9A3412), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        FeatureArtwork(R.drawable.attendance_clock, Modifier.size(30.dp))
                        Text("Absen Hari Ini", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    }
                    Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
                        Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                AttendanceTime("MASUK", inTs?.let { Repo.fmt(it) } ?: "—", Modifier.weight(1f).clickable { showAbsenLog = true })
                                AttendanceTime("PULANG", outTs?.let { Repo.fmt(it) } ?: "—", Modifier.weight(1f).clickable { showAbsenLog = true })
                            }
                            if (inTs != null) {
                                val l = Repo.lateMinutes(inTs, WorkSchedule.startTime(scheduleDate, emp.workStart, emp.shiftLabel))
                                if (l > 0) Text("Terlambat $l menit", color = androidx.compose.ui.graphics.Color(0xFFB42318), fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                    checkInNotice?.let { Text(it, color = androidx.compose.ui.graphics.Color(0xFFB45309), fontWeight = FontWeight.SemiBold) }
                    today?.getString("keterangan")?.takeIf { it.isNotBlank() }?.let { Text(it, color = Navy, fontWeight = FontWeight.SemiBold) }
                    RingkasanBulan(emp, permissions)
                    OutlinedButton(onClick = { showAbsence = true }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.outlinedButtonColors(contentColor = Teal), border = androidx.compose.foundation.BorderStroke(1.dp, Teal)) { Text("PENGAJUAN IZIN", fontWeight = FontWeight.Bold) }
                    if (inTs != null && outTs == null) {
                        Text("Anda belum absen pulang", color = androidx.compose.ui.graphics.Color(0xFF9A6700), fontWeight = FontWeight.Bold,
                            modifier = Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Color(0xFFFFF7E8), androidx.compose.foundation.shape.RoundedCornerShape(10.dp)).padding(12.dp))
                    }
                    if (outTs == null) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(onClick = { if (inTs == null) onIn() else onOut() }, enabled = networkAvailable && !checkInLocked && !(inTs != null && clockOutLocked), modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Teal)) {
                                Text(if (inTs == null) "ABSEN MASUK" else if (tooEarly) "PULANG AKTIF $outOpensAt" else "ABSEN PULANG")
                            }
                            if (afterWorkEnd) Button(onClick = { showOvertime = true }, enabled = networkAvailable, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = androidx.compose.ui.graphics.Color(0xFFB45309))) { Text("AJUKAN LEMBUR") }
                        }
                    }
                    if (true) {
                        Column(Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Color.White, androidx.compose.foundation.shape.RoundedCornerShape(14.dp))
                            .border(1.dp, Line, androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).padding(13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FeatureArtwork(R.drawable.announcement, Modifier.size(34.dp))
                                Text("PEMBARUAN TERBARU", color = Navy, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                            }
                            val batas = LocalDate.now(Config.ZONE).minusDays(2).toString()
                            val terbaru = notices.filter { it["waktu"].toString().take(10) >= batas }.maxByOrNull { it["waktu"].toString() }
                            if (terbaru == null) Text("Tidak ada pemberitahuan terbaru", color = Muted)
                            listOfNotNull(terbaru).forEach { n ->
                                Column(Modifier.fillMaxWidth().background(Warm, androidx.compose.foundation.shape.RoundedCornerShape(9.dp)).padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(n["judul"]?.toString().orEmpty().ifBlank { "Pemberitahuan" }, color = Navy, fontWeight = FontWeight.SemiBold)
                                    Text(n["waktu"]?.toString().orEmpty(), color = Muted, style = MaterialTheme.typography.labelSmall)
                                    Text(n["isi"]?.toString().orEmpty(), color = Ink, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    if (emp.isCoordinator) {
                        Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Teal)) {
                            Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column {
                                        Text("PERSETUJUAN LEMBUR TIM", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                        Text("Tugas Mandor / Koordinator", color = Navy, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                    }
                                    Text("${mandorRows.size}", color = androidx.compose.ui.graphics.Color.White, modifier = Modifier
                                        .background(Teal, androidx.compose.foundation.shape.CircleShape).padding(horizontal = 11.dp, vertical = 5.dp), fontWeight = FontWeight.Bold)
                                }
                                Text("Pengajuan lembur anggota tim Anda. Persetujuan dilakukan dari aplikasi ini.", color = Muted, style = MaterialTheme.typography.bodySmall)
                                if (mandorLoading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Teal)
                                mandorMessage?.let { Text(it, color = if (it.contains("gagal", true) || it.contains("error", true)) androidx.compose.ui.graphics.Color(0xFFB42318) else Muted, style = MaterialTheme.typography.bodySmall) }
                                if (!mandorLoading && mandorRows.isEmpty()) Text("Tidak ada pengajuan lembur yang menunggu persetujuan.", color = Muted, style = MaterialTheme.typography.bodySmall)
                                mandorRows.forEach { row ->
                                    val requestId = row["_id"]?.toString().orEmpty()
                                    Column(Modifier.fillMaxWidth().background(Warm, androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                        Text(row["name"]?.toString().orEmpty().ifBlank { "Karyawan" }, color = Navy, fontWeight = FontWeight.Bold)
                                        Text("${row["position"] ?: "—"} · ${row["workArea"] ?: "—"}", color = Muted, style = MaterialTheme.typography.bodySmall)
                                        Text("Tanggal: ${row["date"] ?: "—"} · Target selesai: ${row["endTime"] ?: "—"} WIB", color = Ink, style = MaterialTheme.typography.bodySmall)
                                        Text("Pekerjaan: ${row["reason"] ?: "—"}", color = Ink)
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedButton(onClick = { decideMandorOvertime(requestId, "rejected") }, enabled = requestId.isNotBlank() && mandorActionId == null, modifier = Modifier.weight(1f)) { Text(if (mandorActionId == requestId) "Memproses…" else "Tolak") }
                                            Button(onClick = { decideMandorOvertime(requestId, "approved") }, enabled = requestId.isNotBlank() && mandorActionId == null, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Teal)) { Text(if (mandorActionId == requestId) "Memproses…" else "Setujui") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    run {
                        val otStatus = liveOvertime?.getString("status") ?: "none"
                        // Panel oranye instruksi pemilihan tindakan dihapus.
                        // Status lembur yang benar-benar sudah diajukan tetap ditampilkan.
                        if (otStatus in listOf("pending", "approved", "active", "completed", "hr_pending", "completed_pending_hr", "hr_confirmed", "completed_hr_confirmed", "rejected")) {
                            Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color(0xFFFFF7E8)), shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, androidx.compose.ui.graphics.Color(0xFFE9C46A))) {
                                Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        FeatureArtwork(R.drawable.overtime_clock, Modifier.size(38.dp))
                                        Text("LEMBUR", color = androidx.compose.ui.graphics.Color(0xFF8A5A00), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                    }
                                    when {
                                        otStatus == "pending" -> {
                                            Text("Menunggu persetujuan Mandor kelompok Anda", color = Navy, fontWeight = FontWeight.SemiBold)
                                            Text("Pekerjaan: ${liveOvertime?.getString("reason") ?: "—"} · Rencana selesai ${liveOvertime?.getString("endTime") ?: "—"} WIB", color = Muted, style = MaterialTheme.typography.bodySmall)
                                        }
                                        otStatus == "hr_pending" || otStatus == "hr_confirmed" -> {
                                            Text(if (otStatus == "hr_confirmed") "Lembur telah diperiksa HR" else "Lembur tercatat · menunggu pemeriksaan HR", color = Navy, fontWeight = FontWeight.SemiBold)
                                            Text("Tidak ada Mandor yang ditugaskan. Anda dapat absen pulang 5 menit sebelum ${liveOvertime?.getString("endTime") ?: "—"} WIB.", color = Muted, style = MaterialTheme.typography.bodySmall)
                                            if (clockOutLocked) Text("Absen pulang lembur belum aktif.", color = androidx.compose.ui.graphics.Color(0xFFB45309), fontWeight = FontWeight.SemiBold)
                                            else Button(onClick = onOut, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Teal)) { Text("ABSEN PULANG") }
                                        }
                                        otStatus == "completed_pending_hr" -> Text("Lembur selesai · menunggu pemeriksaan HR", color = Navy, fontWeight = FontWeight.SemiBold)
                                        otStatus == "hr_confirmed" || otStatus == "completed_hr_confirmed" -> Text("Lembur telah diperiksa HR", color = Navy, fontWeight = FontWeight.SemiBold)
                                        otStatus == "approved" || otStatus == "active" -> {
                                            Text("Lembur disetujui Mandor", color = Navy, fontWeight = FontWeight.SemiBold)
                                            Text("Rencana selesai ${otEndTime ?: "—"} WIB. Tombol absen pulang aktif 5 menit sebelum waktu tersebut.", color = Muted, style = MaterialTheme.typography.bodySmall)
                                            if (clockOutLocked) Text("Absen pulang sementara terkunci.", color = androidx.compose.ui.graphics.Color(0xFFB45309), fontWeight = FontWeight.SemiBold)
                                            else Button(onClick = onOut, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Teal)) { Text("ABSEN PULANG") }
                                        }
                                        otStatus == "rejected" -> Text("Pengajuan lembur ditolak Mandor. Silakan hubungi Mandor/HR.", color = androidx.compose.ui.graphics.Color(0xFFB42318), fontWeight = FontWeight.SemiBold)
                                        otStatus == "completed" -> Text("Lembur selesai · tercatat untuk HRD", color = Navy, fontWeight = FontWeight.SemiBold)
                                        else -> Unit
                                    }
                                }
                            }
                        }
                    }
                }
                1 -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { attendanceYear--; annualHistoryRows = emptyList() }) { Text("‹ Tahun") }
                        Text(attendanceYear.toString(), color = Navy, fontWeight = FontWeight.Bold)
                        TextButton(onClick = { if (attendanceYear < LocalDate.now(Config.ZONE).year + 1) attendanceYear++; annualHistoryRows = emptyList() }) { Text("Tahun ›") }
                    }
                    if (annualHistoryLoading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Teal)
                    annualHistoryError?.let { Text(it, color = androidx.compose.ui.graphics.Color(0xFFB42318)) }
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Kehadiran", "Lembur", "Koreksi", "Izin").forEachIndexed { i, nama ->
                            FilterChip(selected = jenisRiwayat == i, onClick = { jenisRiwayat = i }, label = { Text(nama) })
                        }
                    }
                    if (jenisRiwayat == 0) {
                    val lateDays = annualHistoryRows.count { it.lateMinutes > 0 }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SummaryChip("Hadir", annualHistoryRows.size.toString(), Modifier.weight(1f))
                        SummaryChip("Terlambat", lateDays.toString(), Modifier.weight(1f))
                        ChipTidakMasuk(emp, annualHistoryRows, attendanceYear, Modifier.weight(1f))
                    }
                    if (!annualHistoryLoading && annualHistoryRows.isEmpty()) Text("Belum ada riwayat kehadiran pada tahun $attendanceYear.", color = Muted)
                    val hariIni = LocalDate.now(Config.ZONE).toString()
                    annualHistoryRows.filter { it.date != hariIni }.forEach { day -> BarisRiwayat(day.date, "${day.inTime ?: "—"} → ${day.outTime ?: "—"}") {
                        Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) { Column(verticalArrangement = Arrangement.spacedBy(3.dp)) { Text(day.date, color = Navy, fontWeight = FontWeight.SemiBold); if (day.lateMinutes > 0) Text("Terlambat ${day.lateMinutes} menit", color = androidx.compose.ui.graphics.Color(0xFF9E3A38)); if (day.keterangan.isNotBlank()) Text(day.keterangan, color = Navy); if (day.outTime == null) Text("Belum ada absen pulang", color = Muted, style = MaterialTheme.typography.bodySmall) }; Text("${day.inTime ?: "—"} → ${day.outTime ?: "—"}", color = Ink) }
                    } }
                    }
                    if (jenisRiwayat == 1) {
                    Text("Riwayat lembur", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    if (overtimes.isEmpty()) Text("Belum ada riwayat lembur.", color = Muted)
                    overtimes.filter { it.date.startsWith("$attendanceYear-") }.forEach { o -> BarisRiwayat("Lembur ${o.date}", o.status.uppercase()) { Column(Modifier.fillMaxWidth().padding(13.dp)) { Text("${o.date} · ${o.status.uppercase()}", color = Navy, fontWeight = FontWeight.Bold); Text("${o.startTime ?: "—"} → ${o.endTime ?: "berlangsung"} WIB", color = Ink); Text(o.reason, color = Muted) } } }
                    }
                    if (jenisRiwayat == 2) {
                    Text("Riwayat koreksi absensi", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    if (correctionHistory.isEmpty()) Text("Belum ada pengajuan koreksi absensi.", color = Muted)
                    correctionHistory.filter { it["date"]?.toString()?.startsWith("$attendanceYear-") == true }.forEach { c ->
                        BarisRiwayat("Koreksi ${c["date"] ?: "—"}", "Status: ${c["status"] ?: "pending"}") {
                            Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("${c["date"] ?: "—"} · ${if (c["type"] == "masuk") "Absen masuk" else "Absen pulang"}", color = Navy, fontWeight = FontWeight.Bold)
                                Text("Asli: ${c["originalTime"] ?: "—"} · Diajukan: ${c["requestedTime"] ?: "—"}", color = Ink)
                                Text("Status: ${c["status"] ?: "pending"}", color = if (c["status"] == "approved") Teal else Muted, fontWeight = FontWeight.SemiBold)
                                if (c["correctedTime"]?.toString()?.isNotBlank() == true) Text("Waktu efektif: ${c["correctedTime"]}", color = Teal)
                                Text(c["reason"]?.toString().orEmpty(), color = Muted, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    }
                    if (jenisRiwayat == 3) {
                    Text("Riwayat pengajuan izin", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    if (permissions.isEmpty()) Text("Belum ada riwayat pengajuan izin.", color = Muted)
                    permissions.filter { it.date.startsWith("$attendanceYear-") || it.endDate.startsWith("$attendanceYear-") }.forEach { a -> BarisRiwayat("${a.category} ${a.date}", a.status.uppercase()) { Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("${a.category}${if (a.leaveType.isNotBlank()) " · ${a.leaveType}" else ""} · ${a.date}${if (a.endDate != a.date) " – ${a.endDate}" else ""}", color = Navy, fontWeight = FontWeight.Bold)
                        Text(when (a.status) {
                            "pending" -> "MENUNGGU PERSETUJUAN HR"
                            "cancelled" -> "DIBATALKAN"
                            else -> a.status.uppercase()
                        }, color = when (a.status) {
                            "approved" -> Teal
                            "rejected", "cancelled" -> androidx.compose.ui.graphics.Color(0xFFB42318)
                            else -> androidx.compose.ui.graphics.Color(0xFFB7791F)
                        }, fontWeight = FontWeight.SemiBold)
                        if (!a.requestedTime.isNullOrBlank()) Text("Waktu diminta: ${a.requestedTime} WIB", color = Muted)
                        Text(a.reason, color = Ink)
                        if (a.status == "pending" && a.id.isNotBlank()) {
                            TextButton(onClick = {
                                gpsScope.launch {
                                    try {
                                        Repo.cancelPermission(a.id)
                                        onRefresh()
                                    } catch (e: Exception) {
                                        /* snackbar via notice if available */
                                    }
                                }
                            }) { Text("Batalkan pengajuan", color = androidx.compose.ui.graphics.Color(0xFFB42318)) }
                        }
                    } } }
                    }
                }
                3 -> {
                    noticeStatus?.let { Text(it, color = Muted) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = {
                            gpsScope.launch {
                                noticeStatus = "Memperbarui…"
                                try { notices = Repo.notifications(); noticeStatus = if (notices.isEmpty()) "Belum ada pemberitahuan." else null }
                                catch (e: Exception) { noticeStatus = "Gagal memperbarui: ${e.message}" }
                            }
                        }) { Text("Muat ulang") }
                    }
                    val visibleNotices = notices
                    if (visibleNotices.isEmpty()) Text("Belum ada pemberitahuan.", color = Muted)
                    visibleNotices.forEach { n ->
                        val nid = noticeId(n)
                        val isUnread = n["read"] != true
                        Card(Modifier.fillMaxWidth().clickable { selectedNotice = n; if (isUnread && nid.isNotBlank()) { notices = notices.map { if (noticeId(it) == nid) it + ("read" to true) else it }; gpsScope.launch { runCatching { Repo.markNotificationRead(nid) }.onFailure { noticeStatus = "Gagal menyimpan status baca ke server: ${it.message}" } } } }, colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), border = androidx.compose.foundation.BorderStroke(1.dp, if (isUnread) Teal else Line)) {
                            Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (isUnread) Box(Modifier.padding(top = 5.dp).size(9.dp).background(Teal, androidx.compose.foundation.shape.CircleShape))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(n["judul"].toString().ifBlank { "Pemberitahuan" }, color = Navy, fontWeight = if (isUnread) FontWeight.Bold else FontWeight.Medium)
                                    if (n["kategori"]?.toString() == "pesan_pribadi_hr") Text("PESAN PRIBADI (HR)", color = Teal, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
                                    Text(n["isi"].toString().replace('\n', ' ').take(115).let { if (n["isi"].toString().length > 115) "$it…" else it }, color = Ink, maxLines = 2, style = MaterialTheme.typography.bodyMedium)
                                    Text(n["waktu"].toString().take(16).replace("T", " · "), color = Muted, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    
                }
                10 -> {
                    if (warningLetters.isEmpty()) Text("Tidak ada surat peringatan.", color = Muted)
                    warningLetters.forEach { sp ->
                        val revoked = sp["status"].toString() == "retracted"
                        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), border = androidx.compose.foundation.BorderStroke(1.dp, if (revoked) Line else androidx.compose.ui.graphics.Color(0xFFB7791F))) {
                            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text("${sp["jenis"] ?: "SP"} · ${sp["nomorSurat"] ?: "—"}", color = Navy, fontWeight = FontWeight.Bold)
                                Text("Tanggal terbit: ${sp["tanggalTerbit"] ?: "—"}", color = Muted, style = MaterialTheme.typography.bodySmall)
                                Text(if (revoked) "STATUS: DICABUT" else "STATUS: DITERBITKAN", color = if (revoked) Muted else androidx.compose.ui.graphics.Color(0xFF9A6700), fontWeight = FontWeight.SemiBold)
                                Text(sp["alasan"].toString(), color = Ink)
                                sp["keterangan"].toString().takeIf { it.isNotBlank() }?.let { Text(it, color = Muted) }
                                if (revoked) Text("Alasan pencabutan: ${sp["retractionReason"] ?: "—"}", color = Muted, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                9 -> HelpCenterPage(onBack = { navigateBackToPreviousTabOrHome() })
                6 -> {
                    Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
                        Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("PENGINGAT ABSENSI", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            Text("Atur pengingat pribadi untuk membantu Anda tidak lupa melakukan absensi.", color = Muted, style = MaterialTheme.typography.bodySmall)
                            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(rIn, { rIn = it; Reminders.setRemindIn(ctx, it) }); Text("Ingatkan pukul ${WorkSchedule.startTime(scheduleDate, emp.workStart, emp.shiftLabel)} jika belum absen masuk", color = Ink, style = MaterialTheme.typography.bodySmall) }
                            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(rOut, { rOut = it; Reminders.setRemindOut(ctx, it) }); Text("Ingatkan jam pulang: mengikuti jadwal ${emp.shiftLabel.uppercase()}; Minggu tanpa notifikasi", color = Ink, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                    Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
                        Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                            Text("NOTIFIKASI PRIBADI", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            Text(if (notificationAllowed) "Izin notifikasi Android aktif." else "Izin notifikasi Android belum aktif. Pengingat dan pemberitahuan mungkin tidak muncul.", color = if (notificationAllowed) Teal else androidx.compose.ui.graphics.Color(0xFFB7791F), style = MaterialTheme.typography.bodySmall)
                            if (!notificationAllowed) {
                                Button(onClick = {
                                    if (Build.VERSION.SDK_INT >= 33) notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Teal)) { Text("Aktifkan notifikasi") }
                            }
                            OutlinedButton(onClick = {
                                runCatching {
                                    ctx.startActivity(android.content.Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                                }
                            }, modifier = Modifier.fillMaxWidth()) { Text("Atur kanal notifikasi Android") }
                            Text("Pemberitahuan perusahaan, keputusan HR, dan keamanan akun memiliki kanal terpisah. Anda dapat mengatur kanalnya melalui pengaturan Android.", color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
                        Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("KOREKSI ABSENSI", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            Text("Ajukan perubahan jam masuk atau pulang jika terdapat kesalahan atau lupa melakukan absensi. Pengajuan menunggu persetujuan HR.", color = Muted, style = MaterialTheme.typography.bodySmall)
                            OutlinedButton(onClick = { showAttendanceCorrection = true }, modifier = Modifier.fillMaxWidth()) { Text("Ajukan Koreksi Absensi") }
                            correctionMessage?.let { Text(it, color = Teal, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                    Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
                        Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("DIAGNOSTIK PERANGKAT", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            ProfileField("Perangkat", DeviceStatus.deviceLabel())
                            ProfileField("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                            val androidId = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()
                            ProfileField("ID perangkat", if (androidId.length > 8) "${androidId.take(4)}••••${androidId.takeLast(4)}" else androidId)
                            ProfileField("Status registrasi", if (emp.deviceId.isBlank()) "Belum tercatat" else if (emp.deviceId == androidId) "Sesuai perangkat terdaftar" else "Tidak cocok dengan perangkat terdaftar")
                            HorizontalDivider()
                            ProfileField("Koneksi server", if (networkAvailable) "Internet tersedia" else "Tidak tersedia")
                            val lastSync = Api.lastSuccessMillis.takeIf { it > 0 }?.let {
                                java.time.Instant.ofEpochMilli(it).atZone(Config.ZONE).format(DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm:ss", Locale("id", "ID")))
                            } ?: "Belum ada koneksi berhasil sejak aplikasi dibuka"
                            ProfileField("Terakhir berhasil", lastSync)
                            Api.lastError?.takeIf { it.isNotBlank() }?.let { ProfileField("Error terakhir", it.take(140)) }
                            HorizontalDivider()
                            ProfileField("USB debugging", if (deviceSecurity.usbDebug) "Terdeteksi aktif" else "Tidak terdeteksi")
                            ProfileField("Root", if (deviceSecurity.root) "Terdeteksi" else "Tidak terdeteksi")
                            ProfileField("Fake GPS", if (deviceSecurity.fakeGps) "Terdeteksi" else "Tidak terdeteksi")
                            Text("Pemeriksaan keamanan berjalan otomatis. Jika perangkat atau lokasi terdeteksi tidak aman, absensi dapat dibatasi.", color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text(
                        "Versi Android ${BuildConfig.VERSION_NAME} · Build ${BuildConfig.VERSION_CODE}",
                        color = Muted,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                }
                7 -> {
                    Text("Hanya pengajuan anggota tim yang menjadi tanggung jawab Anda.", color = Muted)
                    if (emp.isCoordinator) TombolKehadiranTim()
                    TombolIzinTim()
                    OutlinedButton(onClick = {
                        showTeamAvailability = true
                        gpsScope.launch {
                            teamAvailBusy = true; teamAvailError = null
                            try { teamAvailabilityRows = Repo.teamAvailability(teamAvailStart, teamAvailEnd) }
                            catch (e: Exception) { teamAvailError = e.message ?: "Gagal memuat ketersediaan tim"; teamAvailabilityRows = emptyList() }
                            finally { teamAvailBusy = false }
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("Ketersediaan Tim", fontWeight = FontWeight.SemiBold) }
                    if (mandorLoading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Teal)
                    mandorMessage?.let { Text(it, color = Muted) }
                    if (!mandorLoading && mandorRows.isEmpty()) Text("Tidak ada pengajuan lembur yang menunggu persetujuan.", color = Muted)
                    mandorRows.forEach { row ->
                        val requestId = row["_id"]?.toString().orEmpty()
                        Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
                            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(row["name"]?.toString().orEmpty().ifBlank { "Karyawan" }, color = Navy, fontWeight = FontWeight.Bold)
                                Text("${row["position"] ?: "—"} · ${row["workArea"] ?: "—"}", color = Muted, style = MaterialTheme.typography.bodySmall)
                                Text("${row["date"] ?: "—"} · Selesai ${row["endTime"] ?: "—"} WIB", color = Ink)
                                Text("Pekerjaan: ${row["reason"] ?: "—"}", color = Ink)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { decideMandorOvertime(requestId, "rejected") }, enabled = requestId.isNotBlank() && mandorActionId == null, modifier = Modifier.weight(1f)) { Text("Tolak") }
                                    Button(onClick = { decideMandorOvertime(requestId, "approved") }, enabled = requestId.isNotBlank() && mandorActionId == null, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Teal)) { Text("Setujui") }
                                }
                            }
                        }
                    }
                }
                8 -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { leaveYear--; leaveSummary = null }) { Text("‹ Tahun") }
                        Text(leaveYear.toString(), color = Navy, fontWeight = FontWeight.Bold)
                        TextButton(onClick = { if (leaveYear < LocalDate.now(Config.ZONE).year + 1) leaveYear++; leaveSummary = null }) { Text("Tahun ›") }
                    }
                    leaveSummaryMessage?.let { Text(it, color = Muted) }
                    val ls = leaveSummary
                    if (ls != null) {
                        if (ls["configured"] != true) {
                            Text("Hak cuti tahun ini belum ditetapkan HR. Saldo tidak ditampilkan sebagai angka perkiraan.", color = androidx.compose.ui.graphics.Color(0xFF9A6700), style = MaterialTheme.typography.bodySmall)
                        }
                        val entitlement = (ls["entitlement"] as? Number)?.toDouble() ?: 0.0
                        val carry = (ls["carryIn"] as? Number)?.toDouble() ?: 0.0
                        val adjustment = (ls["adjustment"] as? Number)?.toDouble() ?: 0.0
                        val used = (ls["used"] as? Number)?.toDouble() ?: 0.0
                        val balance = (ls["balance"] as? Number)?.toDouble() ?: 0.0
                        Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                Text("SISA SALDO CUTI", color = Teal, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                                Text(if (ls["configured"] == true) "${balance.toInt()} hari" else "Belum ditetapkan", color = Navy, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold)
                                HorizontalDivider()
                                ProfileField("Hak cuti", "${entitlement.toInt()} hari")
                                ProfileField("Sisa tahun sebelumnya", "${carry.toInt()} hari")
                                ProfileField("Penyesuaian HR", "${adjustment.toInt()} hari")
                                ProfileField("Cuti digunakan", "${used.toInt()} hari")
                            }
                        }
                        Text("RIWAYAT PENGGUNAAN CUTI", color = Teal, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                        val items = ls["history"] as? List<*> ?: emptyList<Any>()
                        if (items.isEmpty()) Text("Belum ada pengajuan cuti pada tahun $leaveYear.", color = Muted)
                        items.forEach { raw ->
                            val item = raw as? Map<*, *> ?: emptyMap<Any, Any>()
                            Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
                                Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("${item["startDate"] ?: "—"}${if (item["endDate"] != item["startDate"]) " – ${item["endDate"]}" else ""}", color = Navy, fontWeight = FontWeight.Bold)
                                    item["leaveType"]?.toString()?.takeIf { it.isNotBlank() }?.let { Text(it, color = Teal, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall) }
                                    Text("${item["days"] ?: 0} hari potongan · ${item["status"]?.toString()?.uppercase() ?: "PENDING"}", color = if (item["status"] == "approved") Teal else Muted, fontWeight = FontWeight.SemiBold)
                                    Text(item["reason"]?.toString().orEmpty(), color = Ink, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
                else -> {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Line),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Foto master hasil pendaftaran wajah, ditampilkan vertikal 3:4.
                            if (!privateMasterPhotoUrl.isNullOrBlank()) {
                                AsyncImage(
                                    model = privateMasterPhotoUrl,
                                    contentDescription = "Foto profil ${emp.name}",
                                    modifier = Modifier.width(108.dp).aspectRatio(3f / 4f).clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp)).clickable { expandedProfilePhoto = true },
                                    contentScale = ContentScale.Crop,
                                    placeholder = painterResource(R.drawable.employee_profile),
                                    error = painterResource(R.drawable.employee_profile)
                                )
                            } else {
                                Surface(
                                    modifier = Modifier.width(108.dp).aspectRatio(3f / 4f).clickable { expandedProfilePhoto = true },
                                    color = Teal,
                                    shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(emp.name.take(1).uppercase(), color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.headlineLarge)
                                    }
                                }
                            }
                            Column(
                                modifier = Modifier.weight(1f).heightIn(min = 144.dp),
                                verticalArrangement = Arrangement.Center
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(emp.name.ifBlank { "Nama karyawan" }, color = Navy, style = MaterialTheme.typography.titleMedium, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 2)
                                IdCardField("Jabatan", emp.position)
                                IdCardField("Posisi", emp.workArea)
                                IdCardField("ID", emp.employeeId.ifBlank { "Belum diterbitkan" })
                                }
                                
                            }
                        }

                    }
                    Spacer(Modifier.height(12.dp))
                            HorizontalDivider()
                            Text("DATA PRIBADI", color = Teal, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                            ProfileField("Email", emp.email)
                            ProfileFieldEditable(
                                label = "Telepon / WhatsApp",
                                value = emp.phone,
                                onEdit = { profileEditMessage = null; editPhoneValue = emp.phone; showEditPhone = true }
                            )
                            ProfileField("NIK", if (emp.nik.length >= 8) "${emp.nik.take(4)}••••••••${emp.nik.takeLast(4)}" else emp.nik)
                            ProfileField("Tempat, tanggal lahir", listOf(emp.birthPlace, emp.birthDate).filter { it.isNotBlank() }.joinToString(", "))
                            ProfileField("Umur", ageFromBirth(emp.birthDate)?.let { "$it tahun" } ?: "—")
                            ProfileField("Jenis kelamin", emp.gender)
                            Column(Modifier.fillMaxWidth()) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("Alamat:", color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                    TextButton(onClick = { profileEditMessage = null; editAddressValue = emp.address; showEditAddress = true }) {
                                        Text("Ubah", color = Teal, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                    }
                                }
                                Text(emp.address.lines().map { it.trim().trimEnd(',') }.filter { it.isNotEmpty() }.joinToString(", ").ifBlank { "—" }, color = Ink, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodySmall)
                            }
                            Spacer(Modifier.height(8.dp))
                            Text("KONTAK DARURAT", color = Teal, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                            Text("Maksimal 3 kontak. Perubahan langsung tersimpan.", color = Muted, style = MaterialTheme.typography.bodySmall)
                            emp.emergencyContacts.forEachIndexed { i, c ->
                                Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
                                    Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(c.name.ifBlank { "—" }, color = Navy, fontWeight = FontWeight.Bold)
                                            Text("${c.relation} · ${c.phone}", color = Muted, style = MaterialTheme.typography.bodySmall)
                                            if (c.address.isNotBlank()) Text(c.address, color = Muted, style = MaterialTheme.typography.bodySmall)
                                        }
                                        TextButton(onClick = { editEmergencyIndex = i; emergencyDraft = c; showEditEmergency = true }) { Text("Ubah") }
                                    }
                                }
                            }
                            if (emp.emergencyContacts.size < 3) {
                                OutlinedButton(onClick = {
                                    editEmergencyIndex = emp.emergencyContacts.size
                                    emergencyDraft = EmergencyContact()
                                    showEditEmergency = true
                                }, modifier = Modifier.fillMaxWidth()) { Text("+ Tambah kontak darurat") }
                            }
                            HorizontalDivider()
                            Text("RIWAYAT PERUBAHAN STATUS", color = Teal, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                            employmentHistoryMessage?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
                            employmentHistory.forEach { item ->
                                Card(colors = CardDefaults.cardColors(containerColor = Warm), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
                                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("${employeeStatusLabel(item["from"]?.toString().orEmpty())} → ${employeeStatusLabel(item["to"]?.toString().orEmpty())}", color = Navy, fontWeight = FontWeight.Bold)
                                        ProfileField("Tanggal berlaku", employeeDateLabel(item["effectiveDate"]?.toString().orEmpty()))
                                        ProfileField("Dicatat", employeeDateLabel(item["at"]?.toString().orEmpty()))
                                        ProfileField("Alasan", item["reason"]?.toString().orEmpty())
                                        ProfileField("Dicatat oleh", item["actor"]?.toString().orEmpty())
                                    }
                                }
                            }
                            HorizontalDivider()
                            Text(
                                "Hubungi HR jika terdapat data yang belum sesuai untuk diubah.",
                                color = Muted, style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                        }
                    }
                }
            }
        }
    }
                    if (showAttendanceCorrection) {
                        AlertDialog(onDismissRequest = { showAttendanceCorrection = false },
                            title = { Text("Pengajuan Koreksi Absensi", color = Navy, fontWeight = FontWeight.Bold) },
                            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                AppDateField(value = correctionDate, onValueChange = { correctionDate = it }, label = "Tanggal koreksi")
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(selected = correctionType == "masuk", onClick = { correctionType = "masuk" }, label = { Text("Absen masuk") })
                                    FilterChip(selected = correctionType == "pulang", onClick = { correctionType = "pulang" }, label = { Text("Absen pulang") })
                                }
                                OutlinedTextField(value = correctionTime, onValueChange = { correctionTime = it }, label = { Text("Jam yang benar (HH:mm)") }, singleLine = true)
                                OutlinedTextField(value = correctionReason, onValueChange = { correctionReason = it }, label = { Text("Alasan koreksi") }, minLines = 2)
                                Text("Waktu asli tetap disimpan. Perubahan hanya berlaku setelah disetujui HR.", color = Muted, style = MaterialTheme.typography.bodySmall)
                                correctionMessage?.let { Text(it, color = androidx.compose.ui.graphics.Color(0xFFB42318)) }
                            } },
                            confirmButton = { TextButton(onClick = {
                                correctionScope.launch {
                                    correctionBusy = true
                                    correctionMessage = null
                                    try {
                                        onCorrection(correctionDate.trim(), correctionType, correctionTime.trim(), correctionReason.trim())
                                        showAttendanceCorrection = false
                                        correctionMessage = "Pengajuan koreksi berhasil dikirim dan menunggu persetujuan HR."
                                        correctionTime = ""
                                        correctionReason = ""
                                    } catch (e: Exception) {
                                        correctionMessage = "Pengajuan koreksi gagal: ${e.message}"
                                    } finally { correctionBusy = false }
                                }
                            }, enabled = !correctionBusy && correctionDate.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) && correctionTime.matches(Regex("([01]\\d|2[0-3]):[0-5]\\d")) && correctionReason.isNotBlank()) { Text(if (correctionBusy) "Mengirim…" else "Kirim") } },
                            dismissButton = { TextButton(onClick = { showAttendanceCorrection = false }) { Text("Batal") } })
                    } else {
                        correctionMessage?.let { Text(it, color = Teal) }
                    }


    if (showTeamAvailability) {
        AlertDialog(
            onDismissRequest = { showTeamAvailability = false },
            modifier = Modifier.fillMaxWidth(0.96f),
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
            title = { Text("Ketersediaan Tim", color = Navy, fontWeight = FontWeight.Bold) },
            text = {
                Column(Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    AppDateField(value = teamAvailStart, onValueChange = { teamAvailStart = it }, label = "Dari tanggal")
                    AppDateField(value = teamAvailEnd, onValueChange = { teamAvailEnd = it }, label = "Sampai tanggal", minDate = runCatching { LocalDate.parse(teamAvailStart) }.getOrNull())
                    Button(onClick = {
                        gpsScope.launch {
                            teamAvailBusy = true; teamAvailError = null
                            try { teamAvailabilityRows = Repo.teamAvailability(teamAvailStart, teamAvailEnd) }
                            catch (e: Exception) { teamAvailError = e.message ?: "Gagal memuat"; teamAvailabilityRows = emptyList() }
                            finally { teamAvailBusy = false }
                        }
                    }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Teal)) {
                        Text(if (teamAvailBusy) "Memuat…" else "Tampilkan")
                    }
                    teamAvailError?.let { Text(it, color = androidx.compose.ui.graphics.Color(0xFFB42318), style = MaterialTheme.typography.bodySmall) }
                    if (!teamAvailBusy && teamAvailabilityRows.isEmpty() && teamAvailError == null) {
                        Text("Tidak ada rekan yang cuti/izin pada rentang ini, atau data belum tersedia dari server.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    teamAvailabilityRows.forEach { row ->
                        Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
                            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(row["name"]?.toString() ?: "—", color = Navy, fontWeight = FontWeight.Bold)
                                Text("${row["category"] ?: "Izin"} · ${row["startDate"] ?: "—"}${if ((row["endDate"]?.toString() ?: "") != (row["startDate"]?.toString() ?: "")) " – ${row["endDate"]}" else ""}", color = Teal, style = MaterialTheme.typography.bodySmall)
                                row["position"]?.toString()?.takeIf { it.isNotBlank() }?.let { Text(it, color = Muted, style = MaterialTheme.typography.labelSmall) }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ showTeamAvailability = false }) { Text("Tutup") } }
        )
    }

    if (showEditPhone) {
        AlertDialog(
            onDismissRequest = { showEditPhone = false },
            modifier = Modifier.fillMaxWidth(0.96f),
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
            title = { Text("Ubah nomor telepon", color = Navy, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editPhoneValue,
                        onValueChange = { editPhoneValue = it.filter { c -> c.isDigit() || c == '+' }.take(16) },
                        label = { Text("Nomor telepon / WhatsApp") },
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    Text("Perubahan dikirim ke HR untuk disetujui sebelum mengganti data profil.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    profileEditMessage?.let { Text(it, color = Teal, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    gpsScope.launch {
                        try {
                            Repo.requestProfileChange("phone", editPhoneValue.trim())
                            showProfileSent = true
                            showEditPhone = false
                        } catch (e: Exception) {
                            profileEditMessage = e.message ?: "Gagal mengirim pengajuan."
                        }
                    }
                }, enabled = editPhoneValue.trim().length >= 8) { Text("Perbarui") }
            },
            dismissButton = { TextButton({ showEditPhone = false }) { Text("Batal") } }
        )
    }
    if (showEditAddress) {
        AlertDialog(
            onDismissRequest = { showEditAddress = false },
            modifier = Modifier.fillMaxWidth(0.96f),
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
            title = { Text("Ubah alamat", color = Navy, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editAddressValue,
                        onValueChange = { editAddressValue = it.uppercase() },
                        label = { Text("Alamat") },
                        minLines = 3, modifier = Modifier.fillMaxWidth()
                    )
                    profileEditMessage?.let { Text(it, color = Teal, style = MaterialTheme.typography.bodySmall) }
                    Text("Perubahan dikirim ke HR untuk disetujui sebelum mengganti data profil.", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    gpsScope.launch {
                        try {
                            Repo.requestProfileChange("address", editAddressValue.trim())
                            showProfileSent = true
                            showEditAddress = false
                        } catch (e: Exception) {
                            profileEditMessage = e.message ?: "Gagal mengirim pengajuan."
                        }
                    }
                }, enabled = editAddressValue.trim().length >= 5) { Text("Perbarui") }
            },
            dismissButton = { TextButton({ showEditAddress = false }) { Text("Batal") } }
        )
    }
    if (showEditEmergency) {
        val relations = listOf("<pilih satu>", "Orang Tua", "Pasangan", "Saudara", "Teman", "Lainnya")
        var relExpanded by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showEditEmergency = false },
            modifier = Modifier.fillMaxWidth(0.96f),
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
            title = { Text(if (editEmergencyIndex < emp.emergencyContacts.size) "Ubah kontak darurat" else "Tambah kontak darurat", color = Navy, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = emergencyDraft.name, onValueChange = { emergencyDraft = emergencyDraft.copy(name = NameFmt.title(it)) }, label = { Text("Nama") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = emergencyDraft.phone, onValueChange = { emergencyDraft = emergencyDraft.copy(phone = it.filter { c -> c.isDigit() || c == '+' }.take(16)) }, label = { Text("Nomor telepon") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = emergencyDraft.address, onValueChange = { emergencyDraft = emergencyDraft.copy(address = it.uppercase().take(200)) }, label = { Text("Alamat kontak darurat") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                    Box {
                        OutlinedButton(onClick = { relExpanded = true }, modifier = Modifier.fillMaxWidth()) {
                            Text("Hubungan: ${emergencyDraft.relation.ifBlank { "<pilih satu>" }}")
                        }
                        DropdownMenu(expanded = relExpanded, onDismissRequest = { relExpanded = false }) {
                            relations.filter { it != "<pilih satu>" }.forEach { r ->
                                DropdownMenuItem(text = { Text(r) }, onClick = { emergencyDraft = emergencyDraft.copy(relation = r); relExpanded = false })
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    gpsScope.launch {
                        try {
                            val list = emp.emergencyContacts.toMutableList()
                            val entry = emergencyDraft.copy(name = emergencyDraft.name.trim(), phone = emergencyDraft.phone.trim(), relation = emergencyDraft.relation.trim(), address = emergencyDraft.address.trim())
                            if (editEmergencyIndex in list.indices) list[editEmergencyIndex] = entry
                            else if (list.size < 3) list.add(entry)
                            Repo.saveEmergencyContacts(list)
                            showEditEmergency = false
                            onRefresh()
                        } catch (e: Exception) {
                            profileEditMessage = e.message ?: "Gagal menyimpan kontak darurat."
                        }
                    }
                }, enabled = emergencyDraft.name.isNotBlank() && emergencyDraft.phone.length >= 8 && emergencyDraft.relation.isNotBlank() && emergencyDraft.relation != "<pilih satu>") { Text("Simpan") }
            },
            dismissButton = {
                Row {
                    if (editEmergencyIndex in emp.emergencyContacts.indices) {
                        TextButton(onClick = {
                            gpsScope.launch {
                                try {
                                    val list = emp.emergencyContacts.toMutableList()
                                    list.removeAt(editEmergencyIndex)
                                    Repo.saveEmergencyContacts(list)
                                    showEditEmergency = false
                                    onRefresh()
                                } catch (_: Exception) { }
                            }
                        }) { Text("Hapus", color = androidx.compose.ui.graphics.Color(0xFFB42318)) }
                    }
                    TextButton({ showEditEmergency = false }) { Text("Batal") }
                }
            }
        )
    }
    if (showProfileSent) AlertDialog(
        onDismissRequest = { showProfileSent = false },
        text = { Text("Pembaruan data dikirim untuk ditinjau") },
        confirmButton = { TextButton({ showProfileSent = false }) { Text("OK") } }
    )
        ProfileLightboxDialogs(
        photoUrl = privateMasterPhotoUrl,
        showPhoto = expandedProfilePhoto,
        qrBitmap = expandedProfileQr,
        onClosePhoto = { expandedProfilePhoto = false },
        onCloseQr = { expandedProfileQr = null }
    )
    if (showCalendar) AlertDialog(
        onDismissRequest = { showCalendar = false },
        modifier = Modifier.fillMaxWidth(0.96f),
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
        title = { Text("Kalender ${calendarMonth.year}", color = Navy, fontWeight = FontWeight.Bold) },
        text = {
            Box(Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                EmployeeMonthlyCalendar(
                    emp = emp, month = calendarMonth, selectedDate = selectedCalendarDate,
                    rows = holidayRows, attendanceRows = history, loading = calendarLoading, error = calendarError,
                    onPreviousMonth = { val m = calendarMonth.minusMonths(1); calendarMonth = m; selectedCalendarDate = m },
                    onNextMonth = { val m = calendarMonth.plusMonths(1); calendarMonth = m; selectedCalendarDate = m },
                    onSelectDate = { selectedCalendarDate = it }
                )
            }
        },
        confirmButton = { TextButton(onClick = { showCalendar = false }) { Text("Tutup") } }
    )
    if (showOvertime) AlertDialog(onDismissRequest = { showOvertime = false }, title = { Text("Pengajuan Lembur") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(value = overtimeReason, onValueChange = { overtimeReason = it }, label = { Text("Pekerjaan") }, minLines = 3)
            OutlinedTextField(value = overtimeEndTime, onValueChange = { v -> if (v.length <= 5 && v.all { it.isDigit() || it == ':' }) overtimeEndTime = v }, label = { Text("Jam Selesai Lembur (HH:mm)") }, singleLine = true)
            Text("Default: 4 jam setelah jadwal pulang (${runCatching { LocalTime.parse(effectiveWorkEnd).plusHours(4).format(DateTimeFormatter.ofPattern("HH:mm")) }.getOrDefault("20:00")} WIB).", color = Muted, style = MaterialTheme.typography.bodySmall)
        } },
        confirmButton = { TextButton(onClick = { val r = overtimeReason.trim(); val t = overtimeEndTime.trim(); if (r.isNotEmpty() && runCatching { LocalTime.parse(t); true }.getOrDefault(false)) { showOvertime = false; overtimeReason = ""; onStartOvertime(r, t) } }) { Text("Kirim Pengajuan") } },
        dismissButton = { TextButton(onClick = { showOvertime = false }) { Text("Batal") } })
    if (showAbsence) UnifiedRequestDialog(emp, onDismiss = { showAbsence = false }, onSubmit = { category, leaveType, startDate, endDate, reason, time, photos -> showAbsence = false; onRequest(category, leaveType, startDate, endDate, reason, time, photos) })
    selectedNotice?.let { n ->
        AlertDialog(onDismissRequest = { selectedNotice = null },
            title = { Text(n["judul"].toString().ifBlank { "Pemberitahuan" }, color = Navy, fontWeight = FontWeight.Bold) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(n["waktu"].toString().take(16).replace("T", " · "), color = Muted, style = MaterialTheme.typography.bodySmall)
                Text(n["isi"].toString(), color = Ink)
            } },
            confirmButton = { TextButton(onClick = { selectedNotice = null }) { Text("Tutup") } })
    }
    if (showNoticePopup) AlertDialog(
        onDismissRequest = { showNoticePopup = false; tandaiPopupTampil(noticePopup.map { noticeId(it) }) },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FeatureArtwork(R.drawable.notification_bell, Modifier.size(26.dp), "Pemberitahuan")
                Text("Pemberitahuan", color = Navy, fontWeight = FontWeight.Bold)
                if (noticePopup.size > 1) Surface(color = Teal, shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp)) {
                    Text(noticePopup.size.toString(), color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                }
            }
        },
        text = {
            if (!noticePopupExpanded) {
                Column(Modifier.clickable(enabled = noticePopup.size > 1) { noticePopupExpanded = true }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val pertama = noticePopup.first()
                    Text(pertama["judul"].toString().ifBlank { "Pemberitahuan" }, color = Navy, fontWeight = FontWeight.Bold)
                    Text(pertama["waktu"].toString().take(16).replace("T", " · "), color = Muted, style = MaterialTheme.typography.bodySmall)
                    Text(pertama["isi"].toString(), color = Ink)
                    if (noticePopup.size > 1) {
                        HorizontalDivider()
                        Text("+${noticePopup.size - 1} pemberitahuan lainnya · ketuk untuk melihat semua", color = Teal, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    }
                }
            } else {
                Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    noticePopup.forEach { n ->
                        Surface(color = Warm, shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) {
                            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(n["judul"].toString().ifBlank { "Pemberitahuan" }, color = Navy, fontWeight = FontWeight.Bold)
                                Text(n["waktu"].toString().take(16).replace("T", " · "), color = Muted, style = MaterialTheme.typography.bodySmall)
                                n["kategori"]?.toString()?.takeIf { k -> k.isNotBlank() && k != "umum" }?.let { k ->
                                    Text("Kategori: $k", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                                }
                                Text(n["isi"].toString(), color = Ink, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showNoticePopup = false; tandaiPopupTampil(noticePopup.map { noticeId(it) }) }) { Text("Tutup") } }
    )
}

@Composable
private fun ProfileLightboxDialogs(
    photoUrl: String?,
    showPhoto: Boolean,
    qrBitmap: Bitmap?,
    onClosePhoto: () -> Unit,
    onCloseQr: () -> Unit
) {
    if (showPhoto && !photoUrl.isNullOrBlank()) {
        Dialog(onDismissRequest = onClosePhoto, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black), contentAlignment = Alignment.Center) {
                AsyncImage(model = photoUrl, contentDescription = "Foto profil diperbesar",
                    modifier = Modifier.fillMaxWidth().padding(18.dp), contentScale = ContentScale.Fit)
                Text("Ketuk tombol Kembali untuk menutup", color = androidx.compose.ui.graphics.Color.White,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 28.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (qrBitmap != null) {
        Dialog(onDismissRequest = onCloseQr, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xF20B1724)), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Image(bitmap = qrBitmap.asImageBitmap(), contentDescription = "Barcode QR diperbesar",
                        modifier = Modifier.fillMaxWidth(0.82f).aspectRatio(1f).background(androidx.compose.ui.graphics.Color.White).padding(18.dp))
                    Text("Ketuk tombol Kembali untuk menutup", color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private fun helpStatusLabel(status: String?): String = when (status) {
    "new" -> "Baru"
    "processing" -> "Diproses"
    "waiting_employee" -> "Menunggu Karyawan"
    "waiting_hr" -> "Menunggu HR"
    "closed" -> "Selesai"
    else -> "Menunggu HR"
}

@Composable private fun HelpCenterPage(onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var conversations by remember { mutableStateOf<List<Map<String, Any?>>>(emptyList()) }
    var selected by remember { mutableStateOf<Map<String, Any?>?>(null) }
    var messages by remember { mutableStateOf<List<Map<String, Any?>>>(emptyList()) }
    var category by remember { mutableStateOf("<pilih satu>") }
    var requestDate by remember { mutableStateOf(LocalDate.now(Config.ZONE).toString()) }
    var categoryExpanded by remember { mutableStateOf(false) }
    var subject by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val categories = listOf("Absensi dan keterlambatan", "Cuti dan izin", "Lembur", "Gaji dan administrasi", "Kendala aplikasi", "Keluhan pekerjaan", "Lainnya")
    fun refresh() {
        scope.launch {
            busy = true
            try { conversations = Repo.helpConversations(); error = null }
            catch (e: Exception) { error = e.message ?: "Gagal memuat pesan." }
            finally { busy = false }
        }
    }
    LaunchedEffect(Unit) { refresh() }
    Column(Modifier.fillMaxWidth().background(Warm).padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                error?.let { Text(it, color = androidx.compose.ui.graphics.Color(0xFFB42318), style = MaterialTheme.typography.bodySmall) }
                if (selected != null) {
                    TextButton(onClick = { selected = null; messages = emptyList(); reply = ""; refresh() }) { Text("‹ Kembali ke daftar") }
                    Text(selected?.get("subject")?.toString().orEmpty(), color = Navy, fontWeight = FontWeight.Bold)
                    Text("${selected?.get("category") ?: "Lainnya"} · ${helpStatusLabel(selected?.get("status")?.toString())}", color = Muted, style = MaterialTheme.typography.bodySmall)
                    messages.forEach { m ->
                        val mine = m["senderRole"] == "employee"
                        Card(colors = CardDefaults.cardColors(containerColor = if (mine) androidx.compose.ui.graphics.Color(0xFFE8F5F2) else androidx.compose.ui.graphics.Color.White), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
                            Column(Modifier.fillMaxWidth().padding(11.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(if (mine) "Saya" else "${m["senderName"] ?: "HR"}", color = Teal, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                                Text(m["message"]?.toString().orEmpty(), color = Ink)
                                Text(m["createdAt"]?.toString()?.replace("T", " · ")?.take(19).orEmpty(), color = Muted, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    OutlinedTextField(value = reply, onValueChange = { if (it.length <= 4000) reply = it }, label = { Text("Tulis balasan") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                    Button(onClick = {
                        val cid = selected?.get("_id")?.toString().orEmpty(); val msg = reply.trim()
                        if (cid.isNotBlank() && msg.isNotBlank()) scope.launch {
                            busy = true
                            try { Repo.helpReply(cid, msg); reply = ""; messages = Repo.helpMessages(cid); conversations = Repo.helpConversations(); selected = conversations.firstOrNull { it["_id"] == cid } ?: selected; error = null }
                            catch (e: Exception) { error = e.message ?: "Balasan gagal dikirim." }
                            finally { busy = false }
                        }
                    }, enabled = !busy && reply.isNotBlank() && selected?.get("status") != "closed", modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Mengirim…" else "Kirim Balasan") }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { creating = false; refresh() }, modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FeatureArtwork(R.drawable.inbox_messages, Modifier.size(24.dp))
                                Text("Riwayat Pesan")
                            }
                        }
                        Button(onClick = { creating = true }, modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FeatureArtwork(R.drawable.chat_messages, Modifier.size(24.dp))
                                Text("Buat Pesan")
                            }
                        }
                    }
                    if (creating) {
                        AppDateField(value = requestDate, onValueChange = { requestDate = it }, label = "Tanggal")
                        Text("Kategori", color = Muted, style = MaterialTheme.typography.labelMedium)
                        Box(Modifier.fillMaxWidth()) {
                            OutlinedButton(onClick = { categoryExpanded = true }, modifier = Modifier.fillMaxWidth()) {
                                Text(category, modifier = Modifier.weight(1f)); Text("▾")
                            }
                            DropdownMenu(expanded = categoryExpanded, onDismissRequest = { categoryExpanded = false }) {
                                categories.forEach { item -> DropdownMenuItem(text = { Text(item) }, onClick = { category = item; categoryExpanded = false }) }
                            }
                        }
                        OutlinedTextField(value = subject, onValueChange = { if (it.length <= 120) subject = it }, label = { Text("Judul") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                        OutlinedTextField(value = body, onValueChange = { if (it.length <= 4000) body = it }, label = { Text("Pesan") }, modifier = Modifier.fillMaxWidth(), minLines = 6)
                        Button(onClick = {
                            val s = subject.trim(); val b = body.trim()
                            if (s.isNotBlank() && b.isNotBlank()) scope.launch {
                                busy = true
                                try { Repo.helpCreate(category, s, b, requestDate); subject = ""; body = ""; creating = false; refresh(); error = "Pesan berhasil dikirim ke HR." }
                                catch (e: Exception) { error = e.message ?: "Pesan gagal dikirim." }
                                finally { busy = false }
                            }
                        }, enabled = !busy && subject.isNotBlank() && body.isNotBlank() && requestDate.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) && category != "<pilih satu>", modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Mengirim…" else "Kirim ke HR") }
                    } else {
                        if (busy && conversations.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Teal)
                        if (conversations.isEmpty() && !busy) Text("Belum ada percakapan. Tekan Buat Pesan untuk menghubungi HR.", color = Muted)
                        conversations.forEach { conv ->
                            Card(onClick = {
                                val cid = conv["_id"]?.toString().orEmpty()
                                selected = conv
                                scope.launch { busy = true; try { messages = Repo.helpMessages(cid); conversations = Repo.helpConversations(); selected = conversations.firstOrNull { it["_id"] == cid } ?: conv; error = null } catch (e: Exception) { error = e.message ?: "Pesan gagal dimuat." } finally { busy = false } }
                            }, colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
                                Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(conv["subject"]?.toString().orEmpty(), color = Navy, fontWeight = FontWeight.Bold)
                                        Text("${conv["requestDate"] ?: conv["createdAt"]?.toString()?.take(10) ?: "—"} · ${conv["category"] ?: "Lainnya"} · ${helpStatusLabel(conv["status"]?.toString())}", color = Muted, style = MaterialTheme.typography.bodySmall)
                                    }
                                    if (conv["unreadForEmployee"] == true) Badge { Text("Baru") }
                                }
                            }
                        }
                    }
                }
            }
}

@Composable internal fun SummaryChip(label: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
        Column(Modifier.fillMaxWidth().padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, color = Navy, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
            Text(label, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable private fun IdCardField(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.Top) {
        Text(label, color = Muted, style = MaterialTheme.typography.labelSmall, fontSize = 14.sp, maxLines = 1, softWrap = false, modifier = Modifier.width(72.dp))
        Text(value.ifBlank { "—" }, color = Ink, style = MaterialTheme.typography.bodySmall, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
    }
}

@Composable private fun ProfileField(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Text(label, color = Muted, modifier = Modifier.widthIn(min = 104.dp, max = 132.dp), style = MaterialTheme.typography.bodySmall)
        Text(value.ifBlank { "—" }, color = Ink, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
}

@Composable private fun ProfileFieldEditable(label: String, value: String, onEdit: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Muted, modifier = Modifier.widthIn(min = 104.dp, max = 132.dp), style = MaterialTheme.typography.bodySmall)
        Text(value.ifBlank { "—" }, color = Ink, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.End)
        TextButton(onClick = onEdit, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
            Text("Ubah", color = Teal, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        }
    }
}

private fun employeeStatusLabel(status: String): String = when (status.lowercase()) {
    "active" -> "Aktif"
    "leave" -> "Cuti"
    "inactive" -> "Nonaktif"
    "terminated" -> "Keluar"
    "pending" -> "Menunggu pemeriksaan"
    "invited" -> "Diundang"
    "face_ready" -> "Menunggu aktivasi"
    "" -> "—"
    else -> status
}

private fun employeeDateLabel(value: String): String {
    if (value.isBlank()) return "Belum tersedia"
    val raw = value.take(10)
    val parsed = runCatching { LocalDate.parse(raw) }.getOrNull()
        ?: runCatching { LocalDate.parse(raw, DateTimeFormatter.ofPattern("dd/MM/yyyy")) }.getOrNull()
    return parsed?.format(DateTimeFormatter.ofPattern("dd MMMM yyyy", Locale("id", "ID"))) ?: value
}

private fun employeeTenure(value: String): String {
    if (value.isBlank()) return "Belum tersedia"
    val raw = value.take(10)
    val start = runCatching { LocalDate.parse(raw) }.getOrNull()
        ?: runCatching { LocalDate.parse(raw, DateTimeFormatter.ofPattern("dd/MM/yyyy")) }.getOrNull()
        ?: return "Belum tersedia"
    if (start.isAfter(LocalDate.now(Config.ZONE))) return "Tanggal mulai belum tiba"
    val period = java.time.Period.between(start, LocalDate.now(Config.ZONE))
    val parts = buildList {
        if (period.years > 0) add("${period.years} tahun")
        if (period.months > 0) add("${period.months} bulan")
        if (isEmpty()) add("Kurang dari 1 bulan")
    }
    return parts.joinToString(" ")
}

private fun makeQrBitmap(value: String): Bitmap? = try {
    val matrix = QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, 480, 480)
    Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888).also { bmp ->
        for (x in 0 until 480) for (y in 0 until 480) bmp.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
    }
} catch (_: Exception) { null }

@Composable
private fun EmployeeMonthlyCalendar(
    emp: Employee,
    month: LocalDate,
    selectedDate: LocalDate,
    rows: List<Map<String, Any?>>,
    attendanceRows: List<DayRecord> = emptyList(),
    loading: Boolean,
    error: String?,
    onPreviousMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onSelectDate: (LocalDate) -> Unit
) {
    val holidays = remember(rows) { rows.associateBy { it["date"]?.toString().orEmpty() } }
    val attendanceByDate = remember(attendanceRows) { attendanceRows.associateBy { it.date } }
    val today = LocalDate.now(Config.ZONE)
    val monthName = month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale("id", "ID")))
    val weekdays = listOf("Sen", "Sel", "Rab", "Kam", "Jum", "Sab", "Min")
    val firstDay = month.withDayOfMonth(1)
    val leading = firstDay.dayOfWeek.value - 1
    val totalCells = ((leading + month.lengthOfMonth() + 6) / 7) * 7
    val dates = (0 until totalCells).map { index ->
        val day = index - leading + 1
        if (day in 1..month.lengthOfMonth()) month.withDayOfMonth(day) else null
    }
    val selectedHoliday = holidays[selectedDate.toString()]
    val selectedAttendance = attendanceByDate[selectedDate.toString()]
    val selectedWorkday = selectedDate.dayOfWeek != java.time.DayOfWeek.SUNDAY && (emp.workDays.isEmpty() || selectedDate.dayOfWeek.value in emp.workDays)
    val selectedLabel = when {
        selectedHoliday != null -> (if (selectedHoliday["type"] == "national") "Libur nasional" else "Cuti bersama") + " · " + (selectedHoliday["name"] ?: "")
        selectedDate.dayOfWeek == java.time.DayOfWeek.SUNDAY -> "Minggu · hari libur, tidak ada pengingat absensi"
        emp.workDays.isEmpty() -> "Hari kerja · ${WorkSchedule.startTime(selectedDate, emp.workStart, emp.shiftLabel)}–${WorkSchedule.endTime(selectedDate, emp.workEnd, emp.shiftLabel)} WIB"
        selectedWorkday -> "Hari kerja · ${WorkSchedule.startTime(selectedDate, emp.workStart, emp.shiftLabel)}–${WorkSchedule.endTime(selectedDate, emp.workEnd, emp.shiftLabel)} WIB"
        else -> "Hari non-kerja sesuai jadwal karyawan"
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Line)
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text(monthName.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale("id", "ID")) else it.toString() }, color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("Hari ini: " + today.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale("id", "ID"))), color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onPreviousMonth, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("‹", color = Navy, style = MaterialTheme.typography.headlineSmall) }
                    TextButton(onClick = onNextMonth, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("›", color = Navy, style = MaterialTheme.typography.headlineSmall) }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                weekdays.forEachIndexed { index, day ->
                    Text(day, modifier = Modifier.weight(1f), color = if (index == 6) androidx.compose.ui.graphics.Color(0xFFB42318) else Muted,
                        style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
            dates.chunked(7).forEach { week ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    week.forEachIndexed { column, date ->
                        val holiday = date?.let { holidays[it.toString()] }
                        val attendance = date?.let { attendanceByDate[it.toString()] }
                        val isSelected = date == selectedDate
                        val isToday = date == today
                        val isOff = date != null && (date.dayOfWeek == java.time.DayOfWeek.SUNDAY || (emp.workDays.isNotEmpty() && date.dayOfWeek.value !in emp.workDays))
                        val bg = if (isSelected) Teal else androidx.compose.ui.graphics.Color.Transparent
                        Column(
                            Modifier.weight(1f).height(48.dp)
                                .background(bg, androidx.compose.foundation.shape.RoundedCornerShape(9.dp))
                                .then(if (isToday && !isSelected) Modifier.border(1.5.dp, Teal, androidx.compose.foundation.shape.RoundedCornerShape(9.dp)) else Modifier)
                                .then(if (date != null) Modifier.clickable { onSelectDate(date) } else Modifier)
                                .padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            if (date != null) {
                                Text(date.dayOfMonth.toString(), color = when {
                                    isSelected -> androidx.compose.ui.graphics.Color.White
                                    holiday != null -> androidx.compose.ui.graphics.Color(0xFFB42318)
                                    column == 5 -> Navy
                                    column == 6 -> androidx.compose.ui.graphics.Color(0xFFB42318)
                                    isOff -> Muted
                                    else -> Navy
                                }, fontWeight = if (isSelected || isToday || holiday != null) FontWeight.Bold else FontWeight.Medium,
                                    style = MaterialTheme.typography.bodyMedium)
                                Box(Modifier.size(5.dp).background(
                                    when {
                                        isSelected -> androidx.compose.ui.graphics.Color.White
                                        attendance?.lateMinutes?.let { it > 0 } == true -> androidx.compose.ui.graphics.Color(0xFFB7791F)
                                        attendance != null -> Teal
                                        holiday != null -> androidx.compose.ui.graphics.Color(0xFFB42318)
                                        else -> androidx.compose.ui.graphics.Color.Transparent
                                    }, androidx.compose.foundation.shape.CircleShape))
                            }
                        }
                    }
                }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Teal)
            error?.let { Text(it, color = androidx.compose.ui.graphics.Color(0xFFB42318), style = MaterialTheme.typography.bodySmall) }
            HorizontalDivider(color = Line)
            Text(selectedLabel, color = if (selectedHoliday != null) androidx.compose.ui.graphics.Color(0xFFB42318) else Muted, style = MaterialTheme.typography.bodySmall)
            if (selectedAttendance != null) {
                Text("Absensi: ${selectedAttendance.inTime ?: "belum masuk"} → ${selectedAttendance.outTime ?: "belum pulang"}", color = Navy, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                if (selectedAttendance.lateMinutes > 0) Text("Terlambat ${selectedAttendance.lateMinutes} menit", color = androidx.compose.ui.graphics.Color(0xFFB7791F), style = MaterialTheme.typography.bodySmall)
            } else if (selectedDate <= today && selectedWorkday && selectedHoliday == null) {
                Text("Tidak ada catatan absensi pada tanggal ini.", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            CalendarNotes(selectedDate)
            if (emp.workDays.isEmpty()) Text("Jadwal hari kerja belum lengkap pada profil. Kalender tetap mengenali hari berdasarkan tanggal.", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun UnifiedRequestDialog(
    emp: Employee, onDismiss: () -> Unit,
    onSubmit: (String, String, String, String, String, String?, List<ByteArray>) -> Unit
) {
    val ctx = LocalContext.current
    val categories = listOf("Datang Terlambat", "Izin Pulang Lebih Cepat", "Izin Keluar Sementara", "Tidak Masuk", "Cuti")
    val leaveTypes = listOf("Cuti Menikah", "Cuti Keluarga Meninggal", "Cuti Opname (Rawat Inap)", "Cuti Bencana Alam", "Cuti Lainnya")
    val placeholder = "<pilih satu>"
    var category by remember { mutableStateOf(placeholder) }
    var leaveType by remember { mutableStateOf(placeholder) }
    var expanded by remember { mutableStateOf(false) }
    var leaveExpanded by remember { mutableStateOf(false) }
    var reason by remember { mutableStateOf("") }
    var startDate by remember { mutableStateOf(LocalDate.now(Config.ZONE).toString()) }
    var endDate by remember { mutableStateOf(LocalDate.now(Config.ZONE).toString()) }
    var requestedTime by remember { mutableStateOf("") }
    var fromTime by remember { mutableStateOf("") }
    var toTime by remember { mutableStateOf("") }
    var photos by remember { mutableStateOf<List<ByteArray>>(emptyList()) }
    var photoLabel by remember { mutableStateOf("Belum ada dokumen (opsional, maks. 3 file × 2 MB)") }
    var camUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val maxBytes = 2 * 1024 * 1024
    val maxFiles = 3

    val isLate = category == "Datang Terlambat"
    val isEarlyOut = category == "Izin Pulang Lebih Cepat"
    val isTempOut = category == "Izin Keluar Sementara"
    val isCuti = category == "Cuti"
    val isCutiLainnya = isCuti && leaveType == "Cuti Lainnya"
    val categoryChosen = category != placeholder
    val leaveChosen = !isCuti || leaveType != placeholder

    // Preview potongan saldo cuti (hari kerja)
    val deductionDays = remember(startDate, endDate, isCuti, emp.workDays) {
        if (!isCuti) 0 else {
            val s = runCatching { LocalDate.parse(startDate) }.getOrNull()
            val e = runCatching { LocalDate.parse(endDate) }.getOrNull()
            if (s != null && e != null) countWorkDays(s, e, emp.workDays) else 0
        }
    }

    fun accept(bmp: android.graphics.Bitmap?) {
        if (bmp == null) { photoLabel = "Gambar tidak dapat dibaca"; return }
        if (photos.size >= maxFiles) { photoLabel = "Maksimal $maxFiles dokumen"; return }
        val bytes = ImageUtil.compressJpeg(bmp, maxBytes)
        photos = photos + bytes
        photoLabel = "${photos.size} dokumen terpilih (masing-masing ≤ 2 MB)"
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) accept(ImageUtil.decodeUri(ctx, uri, 2000))
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) accept(camUri?.let { ImageUtil.decodeUri(ctx, it) })
    }
    fun takePhoto() {
        val f = java.io.File(ctx.cacheDir, "req_${System.currentTimeMillis()}.jpg")
        val u = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
        camUri = u
        camera.launch(u)
    }

    val validTime = requestedTime.matches(Regex("([01]\\d|2[0-3]):[0-5]\\d"))
    val validRange = fromTime.matches(Regex("([01]\\d|2[0-3]):[0-5]\\d")) && toTime.matches(Regex("([01]\\d|2[0-3]):[0-5]\\d"))
    val canSubmit = categoryChosen && leaveChosen && reason.isNotBlank() && startDate <= endDate &&
        (!isLate || validTime) && (!isTempOut || validRange)

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.fillMaxWidth(0.96f),
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
        title = { Text("Pengajuan Izin / Cuti", color = Navy, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box {
                    OutlinedButton(
                        onClick = { expanded = true },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.outlinedButtonColors(containerColor = androidx.compose.ui.graphics.Color(0xFFF1F5F9))
                    ) { Text("Jenis pengajuan: $category") }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        categories.forEach { item ->
                            DropdownMenuItem(text = { Text(item) }, onClick = {
                                category = item; expanded = false
                                if (item == "Cuti") {
                                    leaveType = placeholder
                                    reason = ""
                                } else if (reason in leaveTypes) reason = ""
                            })
                        }
                    }
                }
                if (isCuti) {
                    Box {
                        OutlinedButton(
                            onClick = { leaveExpanded = true },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.outlinedButtonColors(containerColor = androidx.compose.ui.graphics.Color(0xFFF1F5F9))
                        ) { Text("Pilih jenis cuti: $leaveType") }
                        DropdownMenu(expanded = leaveExpanded, onDismissRequest = { leaveExpanded = false }) {
                            leaveTypes.forEach { jenis ->
                                DropdownMenuItem(text = { Text(jenis) }, onClick = {
                                    leaveType = jenis; leaveExpanded = false
                                    if (jenis != "Cuti Lainnya") reason = jenis else reason = ""
                                })
                            }
                        }
                    }
                }
                AppDateField(
                    value = startDate,
                    onValueChange = { startDate = it; if (endDate < it) endDate = it },
                    label = if (isLate) "Tanggal kedatangan" else if (isTempOut) "Tanggal" else "Tanggal mulai"
                )
                if (!isLate && !isEarlyOut && !isTempOut) {
                    AppDateField(
                        value = endDate,
                        onValueChange = { endDate = it },
                        label = "Tanggal sampai",
                        minDate = runCatching { LocalDate.parse(startDate) }.getOrNull()
                    )
                }
                if (isCuti && categoryChosen) {
                    Surface(color = TealPale, shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Preview potongan saldo", color = Teal, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                            Text(
                                if (deductionDays > 0) "Perkiraan $deductionDays hari kerja akan dipotong dari saldo cuti (hari non-kerja tidak dihitung)."
                                else "Pilih rentang tanggal untuk melihat perkiraan potongan.",
                                color = Ink, style = MaterialTheme.typography.bodySmall
                            )
                            Text("Angka final dapat disesuaikan HR saat persetujuan.", color = Muted, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                if (isLate) {
                    OutlinedTextField(
                        value = requestedTime, onValueChange = { v -> if (v.length <= 5 && v.all { it.isDigit() || it == ':' }) requestedTime = v },
                        label = { Text("Jam kedatangan (HH:mm)") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                }
                if (isTempOut) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = fromTime, onValueChange = { v -> if (v.length <= 5 && v.all { it.isDigit() || it == ':' }) fromTime = v }, label = { Text("Dari (HH:mm)") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = toTime, onValueChange = { v -> if (v.length <= 5 && v.all { it.isDigit() || it == ':' }) toTime = v }, label = { Text("Sampai (HH:mm)") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                }
                if (!isCuti || isCutiLainnya || (isCuti && leaveType == placeholder)) {
                    if (!isCuti || isCutiLainnya) {
                        OutlinedTextField(
                            value = reason, onValueChange = { reason = it },
                            label = { Text(when {
                                isCuti -> "Jelaskan alasan cuti (wajib)"
                                category == "Izin Pulang Lebih Cepat" -> "Alasan pulang lebih cepat"
                                else -> "Alasan"
                            }) },
                            minLines = 2, modifier = Modifier.fillMaxWidth()
                        )
                        if (isCutiLainnya) Text("Karena jenis cuti adalah Lainnya, potongan saldo akan ditentukan oleh HR pada aplikasi Desktop.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text("Dokumen pendukung (opsional, maks. $maxFiles file × 2 MB)", color = Ink, style = MaterialTheme.typography.labelLarge)
                Text(photoLabel, color = Muted, style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ picker.launch("image/*") }, enabled = photos.size < maxFiles) {
                        Icon(painterResource(R.drawable.ic_gallery), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Galeri")
                    }
                    OutlinedButton({ takePhoto() }, enabled = photos.size < maxFiles) {
                        Icon(painterResource(R.drawable.ic_camera), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Kamera")
                    }
                    if (photos.isNotEmpty()) TextButton({ photos = emptyList(); photoLabel = "Belum ada dokumen (opsional, maks. 3 file × 2 MB)" }) { Text("Hapus semua") }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSubmit,
                onClick = {
                    onSubmit(
                        category,
                        if (isCuti) leaveType else "",
                        startDate,
                        if (isEarlyOut || isTempOut) startDate else endDate,
                        reason.trim().ifBlank { if (isCuti && leaveType != placeholder) leaveType else reason.trim() },
                        if (isLate) requestedTime else if (isTempOut) "$fromTime-$toTime" else null,
                        photos
                    )
                }
            ) { Text("Kirim") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } }
    )
}


@Composable
private fun AttendanceTime(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(modifier, color = androidx.compose.ui.graphics.Color(0xFFF0F5F4), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(label, color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            Text(value, color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
    }
}
