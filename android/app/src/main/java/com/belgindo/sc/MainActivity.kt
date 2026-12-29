package com.belgindo.sc

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
    data class Unregistered(val email: String?) : Screen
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
    var pendingLoc by remember { mutableStateOf<PendingLocation?>(null) }
    var showFaceConsent by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(Draft()) }
    var ktpRaw by remember { mutableStateOf("") }
    var ktpImage by remember { mutableStateOf<Bitmap?>(null) }
    var ktpBusy by remember { mutableStateOf(false) }
    var ktpWarnings by remember { mutableStateOf<List<String>>(emptyList()) }

    suspend fun loadHome(emp: Employee) {
        try {
            today = Repo.today(emp.uid)
            Reminders.syncFromServer(ctx, today?.get("checkIn") != null, today?.get("checkOut") != null)
            history = Repo.history(emp.uid, emp)
            permissionHistory = Repo.permissionHistory(emp.uid)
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
                    // Pelamar Security harus tetap dapat mengikuti alur HR sebelum
                    // memperoleh hak akses Security. Jabatan bukan izin akses.
                    e.status == "pending" && e.position.equals("Security", true) -> screen = Screen.Pending(e)
                    e.status == "invited" && e.position.equals("Security", true) -> screen = Screen.Invited(e)
                    e.status == "face_ready" && e.position.equals("Security", true) -> screen = Screen.FaceReady(e)
                    !e.isSecurity -> screen = Screen.Unregistered(u.email)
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
                "ktpBase64" to android.util.Base64.encodeToString(PhotoStorage.toJpeg(ktp, 1280, 80), android.util.Base64.NO_WRAP), "position" to "Security", "status" to "pending",
                "workStart" to "08:00", "workEnd" to "16:00", "deviceId" to androidId()
            ))
            ktpImage = null
            ktpRaw = ""
            draft = Draft()
            refresh()
            notice = "Pendaftaran berhasil dikirim untuk diperiksa HR dengan jabatan Security. Belum ada data biometrik wajah yang diambil. Tunggu kabar HR mengenai tahap selanjutnya."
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
                val sebab = when {
                    r.spoofScore > office.spoofThreshold -> "skor spoof di atas ambang"
                    r.startSimilarity < 0.5f -> "wajah berubah selama verifikasi"
                    else -> "kemiripan wajah di bawah ambang"
                }
                catat("Ditolak di HP, tidak dikirim: $sebab.")
                floatingNotice = fail
                return@launch
            }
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
                        else -> "Status absensi belum pasti: kiriman bermasalah dan server belum menunjukkan absen tersimpan. Tunggu sebentar, lalu cek riwayat di tab Saya sebelum mencoba lagi."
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
                Image(painter = painterResource(id = R.drawable.portal_sc_logo), contentDescription = "Logo PT Belgindo Raya", modifier = Modifier.size(112.dp), contentScale = ContentScale.Fit)
                Spacer(Modifier.height(18.dp))
                Text("Portal SC", color = Navy, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("PT. Belgindo Raya", color = Muted, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(22.dp))
                CircularProgressIndicator(color = Teal)
            }
            Screen.Login -> LoginScreen(busy = busy, onLogin = { googleSignIn() })
            Screen.Register -> RegisterForm(draft, { draft = it }, ktpImage, ktpBusy, ktpWarnings, ktpRaw,
                onKtpPicked = { b -> onKtpPicked(b) }, onSubmit = { submitRegistration() }, onLogout = { signOut() })
            is Screen.Unregistered -> Centered(
                "Akun Belum Terhubung",
                "Akun Google ${s.email ?: ""} belum terdaftar sebagai akun Security PT. Belgindo Raya. Hubungi HR untuk mengaktifkan akun Anda di Portal SC."
            ) {
                OutlinedButton({ signOut() }) { Text("Keluar") }
            }
            is Screen.Pending -> PendingScreen(contact = office.hrContact, busy = busy,
                onRefresh = { scope.launch { busy = true; refresh(); busy = false } }, onLogout = { signOut() },
                onCancel = { scope.launch {
                    busy = true
                    try { Repo.cancelRegistration(); notice = "Pendaftaran dibatalkan. Data diri dan foto KTP telah dihapus." }
                    catch (e: Exception) { notice = "Gagal membatalkan: ${e.message}" }
                    finally { refresh(); busy = false }
                } })
            is Screen.Invited -> if (s.emp.interviewResponse != "attending") InterviewConfirmationScreen(
                emp = s.emp, busy = busy,
                onAttend = { scope.launch {
                    busy = true
                    try { Repo.respondInterview(true); notice = "Kehadiran interview dikonfirmasi."; refresh() }
                    catch (e: Exception) { notice = "Gagal mengirim konfirmasi: ${e.message}" }
                    finally { busy = false }
                } },
                onCannotAttend = { reason -> scope.launch {
                    busy = true
                    try { Repo.respondInterview(false, reason); notice = "Ketidakhadiran interview telah disampaikan kepada HR."; refresh() }
                    catch (e: Exception) { notice = "Gagal mengirim jawaban: ${e.message}" }
                    finally { busy = false }
                } },
                onRefresh = { scope.launch { busy = true; refresh(); busy = false } }, onLogout = { signOut() }
            ) else if (showFaceConsent) AgreementScreen(office.hrContact,
                onAccept = { confirmFaceConsent() }, onBack = { showFaceConsent = false })
            else InvitationScreen(s.emp, office.hrContact, busy,
                onEnroll = { showFaceConsent = true },
                onCancel = { scope.launch {
                    busy = true
                    try { Repo.cancelRegistration(); notice = "Pendaftaran dibatalkan. Data diri dan foto KTP telah dihapus." }
                    catch (e: Exception) { notice = "Gagal membatalkan: ${e.message}" }
                    finally { refresh(); busy = false }
                } },
                onRefresh = { scope.launch { busy = true; refresh(); busy = false } }, onLogout = { signOut() })
            is Screen.FaceReady -> FaceReadyScreen(office.hrContact, busy,
                onRefresh = { scope.launch { busy = true; refresh(); busy = false } }, onLogout = { signOut() })
            is Screen.Rejected -> RejectedScreen(s.rejection, busy,
                onRefresh = { scope.launch { busy = true; refresh(); busy = false } }, onLogout = { signOut() })
            is Screen.Home -> HomeScreen(s.emp, office, today, history, permissionHistory,
                onIn = { startAttendance(Mode.CHECK_IN, s.emp) }, onOut = { startAttendance(Mode.CHECK_OUT, s.emp) },
                floatingNotice = { floatingNotice = it },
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

// ============================ Komponen dasar ============================

internal val Navy = androidx.compose.ui.graphics.Color(0xFF102A43)
internal val Ink = androidx.compose.ui.graphics.Color(0xFF243B53)
internal val Muted = androidx.compose.ui.graphics.Color(0xFF627D98)
internal val Teal = androidx.compose.ui.graphics.Color(0xFF168C83)
internal val TealPale = androidx.compose.ui.graphics.Color(0xFFE7F5F2)
internal val Warm = androidx.compose.ui.graphics.Color(0xFFF7F5F0)
internal val Line = androidx.compose.ui.graphics.Color(0xFFE3E8EE)
internal val AmberPale = androidx.compose.ui.graphics.Color(0xFFFFF4D6)

@Composable
internal fun FeatureArtwork(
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
internal fun BrandHeader(subtitle: String = "AKUN SECURITY", modifier: Modifier = Modifier.fillMaxWidth()) {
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
            FeatureArtwork(R.drawable.portal_sc_logo, Modifier.padding(4.dp), "Portal SC")
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Portal SC", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
            Text(subtitle, color = Muted, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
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
internal fun CompactPageHeader(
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
internal fun AttendanceTime(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(modifier, color = androidx.compose.ui.graphics.Color(0xFFF0F5F4), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(label, color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            Text(value, color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable internal fun IdCardField(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.Top) {
        Text(label, color = Muted, style = MaterialTheme.typography.labelSmall, fontSize = 14.sp, maxLines = 1, softWrap = false, modifier = Modifier.width(72.dp))
        Text(value.ifBlank { "—" }, color = Ink, style = MaterialTheme.typography.bodySmall, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
    }
}

@Composable internal fun ProfileField(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Text(label, color = Muted, modifier = Modifier.widthIn(min = 104.dp, max = 132.dp), style = MaterialTheme.typography.bodySmall)
        Text(value.ifBlank { "—" }, color = Ink, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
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

// ============================ Layar onboarding ============================

@Composable
private fun LoginScreen(busy: Boolean, onLogin: () -> Unit) {
    PageShell {
        BrandHeader()
        Spacer(Modifier.height(18.dp))
        Text("Selamat datang kembali.", color = Navy, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold)
        Text("Aplikasi petugas security: absen sendiri, rekap absensi manual Amano, dan pemantauan absensi online.", color = Muted, style = MaterialTheme.typography.bodyLarge)
        Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Masuk ke akun", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("Gunakan akun Google perusahaan yang sudah didaftarkan HR sebagai akun Security.", color = Muted)
                Button(onClick = onLogin, enabled = !busy, modifier = Modifier.fillMaxWidth().height(54.dp), colors = ButtonDefaults.buttonColors(containerColor = Teal), shape = androidx.compose.foundation.shape.RoundedCornerShape(13.dp)) {
                    Text(if (busy) "Menghubungkan..." else "Masuk dengan Google", fontWeight = FontWeight.Bold)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(color = TealPale, shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)) { Text("✓", Modifier.padding(horizontal = 9.dp, vertical = 5.dp), color = Teal, fontWeight = FontWeight.Bold) }
                    Text("Data kehadiran tersinkron dengan sistem perusahaan.", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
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
        text = { Text("Data diri dan foto KTP Anda akan dihapus.") },
        confirmButton = { TextButton({ confirmCancel = false; onCancel() }) { Text("Ya, batalkan") } },
        dismissButton = { TextButton({ confirmCancel = false }) { Text("Tidak") } })
    CandidateStatusPage("MENUNGGU", "Pendaftaran diterima", "Data diri dan foto KTP sudah dikirim untuk diperiksa HR. Pada tahap ini belum diambil foto wajah atau data biometrik.", contact, busy, onRefresh, onLogout, artwork = R.drawable.hourglass) {
        OutlinedButton(onClick = { confirmCancel = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text("Batal", color = androidx.compose.ui.graphics.Color(0xFFB42318))
        }
    }
}

/** Konfirmasi undangan interview yang dikirim HR, sebelum tahap pendaftaran wajah. */
@Composable
private fun InterviewConfirmationScreen(
    emp: Employee, busy: Boolean, onAttend: () -> Unit,
    onCannotAttend: (String) -> Unit, onRefresh: () -> Unit, onLogout: () -> Unit
) {
    var showReason by remember { mutableStateOf(false) }
    var reason by remember { mutableStateOf("") }
    CandidateStatusPage("UNDANGAN INTERVIEW", "Anda diundang interview",
        "HR telah menjadwalkan interview untuk lamaran Security Anda. Konfirmasikan apakah Anda dapat hadir.",
        "", busy, onRefresh, onLogout, artwork = R.drawable.team_approval) {
        HorizontalDivider(color = Line)
        emp.interviewAt?.let { Text("Jadwal: ${formatLocalDateTime(it)}", color = Navy, fontWeight = FontWeight.SemiBold) }
        if (emp.interviewNote.isNotBlank()) Text(emp.interviewNote, color = Muted)
        Button(onAttend, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Teal), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) {
            Text("Ya, saya akan hadir", fontWeight = FontWeight.Bold)
        }
        OutlinedButton({ showReason = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Tidak dapat hadir") }
    }
    if (showReason) AlertDialog(
        onDismissRequest = { showReason = false },
        title = { Text("Alasan tidak dapat hadir") },
        text = { OutlinedTextField(reason, { reason = it.take(500) }, modifier = Modifier.fillMaxWidth(), minLines = 3, label = { Text("Alasan (minimal 5 karakter)") }) },
        confirmButton = { TextButton(enabled = reason.trim().length >= 5 && !busy, onClick = { showReason = false; onCannotAttend(reason) }) { Text("Kirim") } },
        dismissButton = { TextButton(onClick = { showReason = false }) { Text("Batal") } }
    )
}

/** Undangan pendaftaran wajah setelah kandidat mengonfirmasi kehadiran interview. */
@Composable
private fun InvitationScreen(emp: Employee, contact: String, busy: Boolean, onEnroll: () -> Unit, onCancel: () -> Unit, onRefresh: () -> Unit, onLogout: () -> Unit) {
    val until = emp.faceEnrollmentUntil?.toDate()?.time ?: 0L
    val gateOpen = until > System.currentTimeMillis()
    CandidateStatusPage("PENDAFTARAN WAJAH", "Anda diundang", "HR membuka jendela pendaftaran wajah untuk akun Anda. Siapkan wajah di tempat terang lalu lanjutkan.", contact, busy, onRefresh, onLogout, artwork = R.drawable.face_verification) {
        HorizontalDivider(color = Line)
        Text(if (gateOpen) "Pendaftaran wajah dibuka HR hingga ${formatLocalDateTime(emp.faceEnrollmentUntil)}." else "Pendaftaran wajah belum dibuka HR atau jendela waktunya sudah berakhir.", color = Muted)
        if (gateOpen) Button(onEnroll, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp), colors = ButtonDefaults.buttonColors(containerColor = Teal), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) { Text("Lanjut ke persetujuan dan pendaftaran wajah", fontWeight = FontWeight.Bold) }
        else {
            Text("Jika jendela pendaftaran telah berakhir, hubungi HR untuk membukanya kembali.", color = Ink, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = onCancel, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Batalkan pendaftaran", color = androidx.compose.ui.graphics.Color(0xFFB42318)) }
        }
    }
}

@Composable
private fun FaceReadyScreen(contact: String, busy: Boolean, onRefresh: () -> Unit, onLogout: () -> Unit) {
    CandidateStatusPage("WAJAH TEREGISTRASI", "Silakan kembali ke HR", "Pendaftaran wajah berhasil diterima. Akun Anda belum aktif dan belum dapat digunakan untuk absensi.", contact, busy, onRefresh, onLogout, artwork = R.drawable.attendance_verified) {
        Text("HR akan meninjau data, menetapkan jabatan, dan mengaktifkan akun. Silakan kembali/temui HR untuk melanjutkan tahap tersebut.", color = Muted)
    }
}

@Composable
private fun RejectedScreen(rejection: RegistrationRejection, busy: Boolean, onRefresh: () -> Unit, onLogout: () -> Unit) {
    val expiry = rejection.expiresAt?.toDate()?.let { formatDate(it.time) } ?: "belum tersedia"
    CandidateStatusPage("PENDAFTARAN DITOLAK", "Status pendaftaran: ditolak", "HR telah menolak pendaftaran ini. Silakan hubungi HR jika memerlukan informasi lebih lanjut.", "", busy, onRefresh, onLogout, artwork = R.drawable.security_warning) {
        Text("Pendaftaran ulang tersedia setelah: $expiry", color = Muted)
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

// ============================ Layar utama ============================

@Composable
private fun HomeScreen(
    emp: Employee, officeConfig: OfficeConfig, today: DocumentSnapshot?, history: List<DayRecord>,
    permissions: List<PermissionRecord>,
    onIn: () -> Unit, onOut: () -> Unit,
    floatingNotice: (String) -> Unit,
    onRequest: (String, String, String, String, String, String?, List<ByteArray>) -> Unit,
    onLogout: () -> Unit, onRefresh: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var networkAvailable by remember { mutableStateOf(DeviceStatus.hasValidatedInternet(ctx)) }
    LaunchedEffect(Unit) {
        while (true) {
            networkAvailable = DeviceStatus.hasValidatedInternet(ctx)
            delay(5000)
        }
    }
    var selectedTab by remember { mutableIntStateOf(0) }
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

    // Pemberitahuan (dipertahankan, ditampilkan di dashboard + tab Pemberitahuan)
    var notices by remember { mutableStateOf<List<Map<String, Any?>>>(emptyList()) }
    var noticeStatus by remember { mutableStateOf<String?>(null) }
    var selectedNotice by remember { mutableStateOf<Map<String, Any?>?>(null) }
    fun noticeId(n: Map<String, Any?>): String = (n["id"] ?: n["\u0024id"] ?: "${n["waktu"]}|${n["judul"]}").toString()
    val unreadNoticeCount = notices.count { it["read"] != true }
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
    LaunchedEffect(selectedTab) {
        if (selectedTab == 0 || selectedTab == 4) {
            noticeStatus = "Memuat…"
            noticeStatus = try {
                notices = Repo.notifications()
                if (notices.isEmpty()) "Belum ada pemberitahuan." else null
            } catch (e: Exception) { "Pemberitahuan gagal dimuat: ${e.message}" }
        }
    }

    var showCalendar by remember { mutableStateOf(false) }

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val drawerScope = rememberCoroutineScope()
    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    BrandHeader("AKUN SECURITY")
                    Text(emp.name, color = Navy, fontWeight = FontWeight.Bold)
                    Text(emp.position, color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider(color = Line)
                val menuItems = buildList {
                    add(Triple(0, R.drawable.attendance_clock, "Absensi Online"))
                    add(Triple(1, R.drawable.attendance_verified, "Absensi Manual"))
                    add(Triple(2, R.drawable.ic_person, "Profil Saya"))
                    add(Triple(4, R.drawable.notification_bell, "Pemberitahuan"))
                    add(Triple(5, R.drawable.ic_settings_gear, "Pengaturan"))
                    add(Triple(9, R.drawable.help_center, "Pusat Bantuan"))
                }
                menuItems.forEach { (tab, artwork, label) ->
                    NavigationDrawerItem(
                        icon = { FeatureArtwork(artwork, Modifier.size(28.dp), label) },
                        label = { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(label, fontWeight = if (selectedTab == tab) FontWeight.Bold else FontWeight.Medium)
                            if (tab == 4 && unreadNoticeCount > 0) {
                                Surface(color = androidx.compose.ui.graphics.Color(0xFFD92D20), shape = androidx.compose.foundation.shape.CircleShape) {
                                    Text(unreadNoticeCount.toString(), color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                                }
                            }
                        } },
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
        bottomBar = {
            if (selectedTab != 9) NavigationBar(containerColor = androidx.compose.ui.graphics.Color.White) {
                NavigationBarItem(selected = selectedTab == 0, onClick = { navigateToTab(0) },
                    icon = { FeatureArtwork(R.drawable.attendance_clock, Modifier.size(26.dp), "Online") }, label = { Text("Online") })
                NavigationBarItem(selected = selectedTab == 1, onClick = { navigateToTab(1) },
                    icon = { FeatureArtwork(R.drawable.attendance_verified, Modifier.size(26.dp), "Manual") }, label = { Text("Manual") })
                NavigationBarItem(selected = selectedTab == 2, onClick = { navigateToTab(2) },
                    icon = { FeatureArtwork(R.drawable.ic_person, Modifier.size(26.dp), "Saya") }, label = { Text("Saya") })
            }
        }
    ) { inset ->
        Column(Modifier.fillMaxSize().background(Warm).verticalScroll(rememberScrollState())
            .padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = inset.calculateBottomPadding() + if (selectedTab == 0) 18.dp else 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (selectedTab != 0) {
                val pageTitle = when (selectedTab) {
                    1 -> "Absensi Manual"
                    2 -> "Profil Saya"
                    4 -> "Pemberitahuan"
                    5 -> "Pengaturan"
                    9 -> "Pusat Bantuan"
                    else -> "Portal SC"
                }
                val pageIcon = when (selectedTab) {
                    1 -> R.drawable.attendance_verified
                    2 -> R.drawable.ic_person
                    4 -> R.drawable.notification_bell
                    5 -> R.drawable.ic_settings_gear
                    9 -> R.drawable.help_center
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
                0 -> OnlineTab(
                    emp = emp,
                    notices = notices,
                    networkAvailable = networkAvailable,
                    visible = selectedTab == 0,
                    goToManual = { navigateToTab(1) },
                    onOpenNotice = { n -> selectedNotice = n; val nid = noticeId(n); if (n["read"] != true && nid.isNotBlank()) { notices = notices.map { if (noticeId(it) == nid) it + ("read" to true) else it }; scope.launch { runCatching { Repo.markNotificationRead(nid) } } } }
                )
                1 -> ManualTab(emp = emp, visible = selectedTab == 1, floatingNotice = floatingNotice)
                2 -> SayaTab(
                    emp = emp, today = today, history = history, permissions = permissions,
                    onIn = onIn, onOut = onOut, onRequest = onRequest, onLogout = onLogout
                )
                4 -> PemberitahuanTab(
                    notices = notices, status = noticeStatus,
                    onRefresh = { scope.launch { noticeStatus = "Memperbarui…"; try { notices = Repo.notifications(); noticeStatus = if (notices.isEmpty()) "Belum ada pemberitahuan." else null } catch (e: Exception) { noticeStatus = "Gagal memperbarui: ${e.message}" } } },
                    onOpen = { n -> selectedNotice = n; val nid = noticeId(n); if (n["read"] != true && nid.isNotBlank()) { notices = notices.map { if (noticeId(it) == nid) it + ("read" to true) else it }; scope.launch { runCatching { Repo.markNotificationRead(nid) }.onFailure { noticeStatus = "Gagal menyimpan status baca: ${it.message}" } } } }
                )
                5 -> PengaturanTab(emp = emp)
                9 -> HelpCenterPage(onBack = { navigateBackToPreviousTabOrHome() })
            }
        }
    }
    }

    // Dialog kalender & hari libur + catatan pribadi
    if (showCalendar) HolidayDialog(onDismiss = { showCalendar = false })

    // Detail pemberitahuan + popup pesan baru
    selectedNotice?.let { n ->
        AlertDialog(
            onDismissRequest = { selectedNotice = null },
            title = { Text(n["judul"]?.toString().orEmpty().ifBlank { "Pemberitahuan" }, color = Navy, fontWeight = FontWeight.Bold) },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(n["waktu"]?.toString() ?: "", color = Muted, style = MaterialTheme.typography.bodySmall)
                Text(n["isi"]?.toString() ?: "", color = Ink)
            } },
            confirmButton = { TextButton({ selectedNotice = null }) { Text("Tutup") } }
        )
    }
    if (showNoticePopup) {
        AlertDialog(
            onDismissRequest = { showNoticePopup = false; tandaiPopupTampil(noticePopup.map { noticeId(it) }) },
            title = { Text(if (noticePopup.size > 1) "${noticePopup.size} pesan baru" else "Pesan baru", color = Navy, fontWeight = FontWeight.Bold) },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    noticePopup.forEach { n ->
                        Column(Modifier.fillMaxWidth().background(Warm, androidx.compose.foundation.shape.RoundedCornerShape(9.dp)).padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(n["judul"]?.toString().orEmpty().ifBlank { "Pemberitahuan" }, color = Navy, fontWeight = FontWeight.SemiBold)
                            Text(if (noticePopupExpanded) n["isi"]?.toString().orEmpty() else n["isi"]?.toString().orEmpty().take(140), color = Ink, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton({ noticePopupExpanded = !noticePopupExpanded }) { Text(if (noticePopupExpanded) "Perkecil" else "Perluas") }
                    TextButton({ showNoticePopup = false; tandaiPopupTampil(noticePopup.map { noticeId(it) }) }) { Text("Tutup") }
                }
            }
        )
    }
}

// ============================ Tab Online (dashboard + pemantauan) ============================

@Composable
private fun OnlineTab(
    emp: Employee,
    notices: List<Map<String, Any?>>,
    networkAvailable: Boolean,
    visible: Boolean,
    goToManual: () -> Unit,
    onOpenNotice: (Map<String, Any?>) -> Unit
) {
    var rows by remember { mutableStateOf<List<ScOnlinePerson>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var search by remember { mutableStateOf("") }
    var sortIdx by remember { mutableIntStateOf(0) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(visible, tick) {
        if (visible) {
            try {
                rows = Repo.scOnlineList()
                error = null
            } catch (e: Exception) { error = e.message ?: "Gagal memuat daftar absensi online." }
            finally { loading = false }
            while (visible) { delay(15_000); try { rows = Repo.scOnlineList(); error = null } catch (_: Exception) { } }
        }
    }
    val scheduleDate = LocalDate.now(Config.ZONE)
    val query = search.trim().lowercase()
    val list = remember(rows, query, sortIdx) {
        var l = rows.filter { query.isBlank() || it.name.lowercase().contains(query) || it.divisi.lowercase().contains(query) }
        l = when (sortIdx) {
            1 -> l.sortedByDescending { it.name.lowercase() }
            2 -> l.sortedWith(compareByDescending<ScOnlinePerson> { it.hadir }.thenBy { it.name.lowercase() })
            3 -> l.sortedWith(compareBy<ScOnlinePerson> { it.hadir }.thenBy { it.name.lowercase() })
            else -> l.sortedBy { it.name.lowercase() }
        }
        l
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    color = androidx.compose.ui.graphics.Color.Transparent,
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                    modifier = Modifier.size(42.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.portal_sc_logo),
                        contentDescription = "Logo Portal SC",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Text("Portal SC", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
            }
        }
        Text(
            scheduleDate.format(DateTimeFormatter.ofPattern("EEEE, dd MMMM yyyy", Locale("id", "ID"))).replaceFirstChar { it.titlecase(Locale("id", "ID")) },
            color = Navy,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(4.dp))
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
                    Text("Selamat Bertugas", color = Muted, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    Text(emp.name, color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                    Text(emp.position.ifBlank { "Security" }, color = Teal, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                }
                FeatureArtwork(R.drawable.employee_badge, Modifier.size(72.dp), "Akun security")
            }
        }
        if (!networkAvailable) {
            Row(
                Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Color(0xFFFFF1E8), androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FeatureArtwork(R.drawable.office_wifi, Modifier.size(42.dp), "Koneksi internet")
                Text("Koneksi internet tidak tersedia. Data absensi tidak dapat diperbarui.", color = androidx.compose.ui.graphics.Color(0xFF9A3412), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
            }
        }

        // ===== Panel Rekap Absensi Manual (menggantikan tombol Pengajuan Izin) =====
        RekapManualPanel(visible = visible, goToManual = goToManual)

        // Pembaruan terbaru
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
                Column(Modifier.fillMaxWidth().background(Warm, androidx.compose.foundation.shape.RoundedCornerShape(9.dp)).padding(10.dp).clickable { onOpenNotice(n) }, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(n["judul"]?.toString().orEmpty().ifBlank { "Pemberitahuan" }, color = Navy, fontWeight = FontWeight.SemiBold)
                    Text(n["waktu"]?.toString().orEmpty(), color = Muted, style = MaterialTheme.typography.labelSmall)
                    Text(n["isi"]?.toString().orEmpty(), color = Ink, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                }
            }
        }

        // ===== Absensi Online: hanya melihat =====
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            FeatureArtwork(R.drawable.attendance_clock, Modifier.size(30.dp))
            Column {
                Text("ABSENSI ONLINE", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("Akun absen online dari data HR — hanya melihat, tidak dapat diubah.", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        OutlinedTextField(
            value = search, onValueChange = { search = it },
            label = { Text("Cari nama / divisi") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
        )
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Nama A-Z", "Nama Z-A", "Hadir dulu", "Belum masuk dulu").forEachIndexed { i, nama ->
                FilterChip(selected = sortIdx == i, onClick = { sortIdx = i }, label = { Text(nama) })
            }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Teal)
        error?.let { Text(it, color = androidx.compose.ui.graphics.Color(0xFFB42318), style = MaterialTheme.typography.bodySmall) }
        if (!loading && error == null && rows.isEmpty()) Text("Belum ada akun absen online terdaftar di data HR.", color = Muted)
        list.forEach { p ->
            Card(
                colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, Line)
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(p.name, color = Navy, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                        if (p.divisi.isNotBlank()) Text(p.divisi, color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    // Status di kolom sendiri, di kanan
                    Surface(
                        color = if (p.hadir) Color(0xFFE7F5F2) else Color(0xFFFDECEC),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(9.dp)
                    ) {
                        Text(
                            if (p.hadir) "Hadir" else "Tidak masuk",
                            color = if (p.hadir) Color(0xFF168C83) else Color(0xFFB42318),
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }
        if (!loading && rows.isNotEmpty() && list.isEmpty()) Text("Tidak ada hasil untuk pencarian ini.", color = Muted)
    }
}

/** Panel 5 karyawan manual yang belum direkap + tombol rekap + "Lihat semua >>>". */
@Composable
private fun RekapManualPanel(visible: Boolean, goToManual: () -> Unit) {
    var rows by remember { mutableStateOf<List<ScPerson>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var err by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(visible, tick) {
        if (visible) {
            try { rows = Repo.scManualList().first; err = null } catch (e: Exception) { err = e.message } finally { loading = false }
            while (visible) { delay(20_000); try { rows = Repo.scManualList().first } catch (_: Exception) { } }
        }
    }
    val belum = rows.filter { it.belumDirekap }.sortedBy { it.name }
    Card(
        colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Teal)
    ) {
        Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column {
                    Text("REKAP ABSENSI MANUAL", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    Text("5 karyawan yang belum direkap", color = Navy, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                Text("${belum.size}", color = androidx.compose.ui.graphics.Color.White, modifier = Modifier
                    .background(Teal, androidx.compose.foundation.shape.CircleShape).padding(horizontal = 11.dp, vertical = 5.dp), fontWeight = FontWeight.Bold)
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Teal)
            err?.let { Text("Rekap manual belum dapat dimuat: $it", color = androidx.compose.ui.graphics.Color(0xFFB42318), style = MaterialTheme.typography.bodySmall) }
            if (!loading && err == null && belum.isEmpty()) Text("Semua karyawan absensi manual sudah direkap hari ini.", color = Teal, fontWeight = FontWeight.SemiBold)
            belum.take(5).forEach { p ->
                Row(Modifier.fillMaxWidth().background(Warm, androidx.compose.foundation.shape.RoundedCornerShape(9.dp)).padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, color = Navy, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                        if (p.divisi.isNotBlank()) Text(p.divisi, color = Muted, style = MaterialTheme.typography.labelSmall)
                    }
                    StatusPill(p.statusLabel)
                }
            }
            Button(onClick = goToManual, modifier = Modifier.fillMaxWidth().height(48.dp), colors = ButtonDefaults.buttonColors(containerColor = Teal), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) {
                Text("REKAP ABSENSI MANUAL", fontWeight = FontWeight.Bold)
            }
            TextButton(onClick = goToManual, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text("Lihat semua >>>", fontWeight = FontWeight.Bold, color = Teal)
            }
        }
    }
}

@Composable
private fun StatusPill(label: String) {
    val (bg, fg) = when (label) {
        "Hadir", "Sudah pulang" -> TealPale to Teal
        "Izin terlambat" -> AmberPale to androidx.compose.ui.graphics.Color(0xFFB7791F)
        else -> androidx.compose.ui.graphics.Color(0xFFF1F5F8) to Muted
    }
    Surface(color = bg, shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)) {
        Text(label, color = fg, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
    }
}

// ============================ Tab Pemberitahuan ============================

@Composable
private fun PemberitahuanTab(
    notices: List<Map<String, Any?>>,
    status: String?,
    onRefresh: () -> Unit,
    onOpen: (Map<String, Any?>) -> Unit
) {
    status?.let { Text(it, color = Muted) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.weight(1f))
        TextButton(onClick = onRefresh) { Text("Muat ulang") }
    }
    if (notices.isEmpty() && status == null) Text("Belum ada pemberitahuan.", color = Muted)
    notices.forEach { n ->
        val isUnread = n["read"] != true
        Card(Modifier.fillMaxWidth().clickable { onOpen(n) }, colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), border = androidx.compose.foundation.BorderStroke(1.dp, if (isUnread) Teal else Line)) {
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

// ============================ Tab Pengaturan ============================

@Composable
private fun PengaturanTab(emp: Employee) {
    val ctx = LocalContext.current
    var rIn by remember { mutableStateOf(Reminders.remindIn(ctx)) }
    var rOut by remember { mutableStateOf(Reminders.remindOut(ctx)) }
    var notificationAllowed by remember { mutableStateOf(Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notificationAllowed = it }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notificationAllowed = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    val scheduleDate = LocalDate.now(Config.ZONE)
    Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
        Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("PENGINGAT ABSENSI SAYA", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            Text("Pengingat pribadi agar Anda tidak lupa absen sendiri.", color = Muted, style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(rIn, { rIn = it; Reminders.setRemindIn(ctx, it) }); Text("Ingatkan pukul ${WorkSchedule.startTime(scheduleDate, emp.workStart, emp.shiftLabel)} jika belum absen masuk", color = Ink, style = MaterialTheme.typography.bodySmall) }
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(rOut, { rOut = it; Reminders.setRemindOut(ctx, it) }); Text("Ingatkan jam pulang mengikuti jadwal ${emp.shiftLabel.uppercase()}", color = Ink, style = MaterialTheme.typography.bodySmall) }
        }
    }
    Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
        Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text("NOTIFIKASI PRIBADI", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            Text(if (notificationAllowed) "Izin notifikasi Android aktif." else "Izin notifikasi Android belum aktif. Pemberitahuan mungkin tidak muncul.", color = if (notificationAllowed) Teal else androidx.compose.ui.graphics.Color(0xFFB7791F), style = MaterialTheme.typography.bodySmall)
            if (!notificationAllowed) {
                Button(onClick = {
                    if (Build.VERSION.SDK_INT >= 33) notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Teal)) { Text("Aktifkan notifikasi") }
            }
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
            Text("Pemeriksaan keamanan (root, USB debugging, fake GPS) berjalan otomatis; jika terdeteksi, absensi dapat dibatasi.", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    Text(
        "Versi Portal SC ${BuildConfig.VERSION_NAME} · Build ${BuildConfig.VERSION_CODE}",
        color = Muted,
        style = MaterialTheme.typography.labelSmall,
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
        textAlign = androidx.compose.ui.text.style.TextAlign.Center
    )
}

// ============================ Dialog kalender & libur ============================

@Composable
private fun HolidayDialog(onDismiss: () -> Unit) {
    val tahun = LocalDate.now(Config.ZONE).year
    var rows by remember { mutableStateOf<List<Map<String, Any?>>?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tahun) {
        try { rows = Repo.holidays(tahun).sortedBy { it["date"].toString() } } catch (e: Exception) { err = e.message }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.fillMaxWidth(0.96f),
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
        title = { Text("Kalender & Hari Libur $tahun", color = Navy, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Hari libur nasional & cuti bersama berlaku tahun ini:", color = Muted, style = MaterialTheme.typography.bodySmall)
                if (rows == null && err == null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Teal)
                err?.let { Text("Hari libur belum dapat dimuat: $it", color = androidx.compose.ui.graphics.Color(0xFFB42318), style = MaterialTheme.typography.bodySmall) }
                rows?.takeIf { it.isEmpty() }?.let { Text("Belum ada data hari libur.", color = Muted) }
                rows?.forEach { h ->
                    Row(Modifier.fillMaxWidth().background(Warm, androidx.compose.foundation.shape.RoundedCornerShape(9.dp)).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(h["name"]?.toString().orEmpty().ifBlank { "Hari libur" }, color = Navy, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                            Text(h["date"]?.toString().orEmpty(), color = Muted, style = MaterialTheme.typography.labelSmall)
                        }
                        Text(if (h["type"] == "national") "Nasional" else "Cuti bersama", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                    }
                }
                HorizontalDivider(color = Line)
                Text("Catatan pribadi hari ini:", color = Muted, style = MaterialTheme.typography.bodySmall)
                CalendarNotes(LocalDate.now(Config.ZONE))
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Tutup") } }
    )
}

// ============================ Pusat Bantuan (dipertahankan) ============================

private fun helpStatusLabel(status: String?): String = when (status) {
    "new" -> "Baru"
    "processing" -> "Diproses"
    "waiting_employee" -> "Menunggu Anda"
    "waiting_hr" -> "Menunggu HR"
    "closed" -> "Selesai"
    else -> "—"
}

@Composable private fun HelpCenterPage(onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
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
