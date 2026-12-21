package com.belgindorayaabsen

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
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.functions.FirebaseFunctionsException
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
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize().statusBarsPadding()) { AppRoot(this) } } }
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

    if (!guard.ok) { Centered("Aplikasi Tidak Dapat Berjalan", guard.message()) { OutlinedButton({ guard = SecurityGuard.check(ctx) }) { Text("Periksa lagi") } }; return }
    if (!permsOk) { Centered("Izin Diperlukan", "Aplikasi membutuhkan izin Kamera dan Lokasi untuk absensi.") { Button({ permLauncher.launch(needed()) }) { Text("Berikan izin") } }; return }

    var screen by remember { mutableStateOf<Screen>(Screen.Loading) }
    var office by remember { mutableStateOf(OfficeConfig()) }
    var capture by remember { mutableStateOf<Mode?>(null) }
    var busy by remember { mutableStateOf(false) }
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
    var today by remember { mutableStateOf<com.google.firebase.firestore.DocumentSnapshot?>(null) }
    var history by remember { mutableStateOf<List<DayRecord>>(emptyList()) }
    var permissionHistory by remember { mutableStateOf<List<PermissionRecord>>(emptyList()) }
    var overtimeHistory by remember { mutableStateOf<List<OvertimeRecord>>(emptyList()) }
    var overtimeToday by remember { mutableStateOf<com.google.firebase.firestore.DocumentSnapshot?>(null) }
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
                religion = k.religion.ifBlank { draft.religion },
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
        val u = Repo.user
        if (u == null) { screen = Screen.Login; return }
        try {
            office = Repo.office()
            // Tombstone penolakan lama diabaikan; pendaftar yang dokumen employees-nya sudah dihapus dapat mendaftar ulang.
            val e = Repo.employee(u.uid)
            Reminders.setUid(ctx, u.uid)
            when {
                e == null -> { draft = draft.copy(name = draft.name.ifBlank { u.displayName ?: "" }); screen = Screen.Register }
                e.status == "pending" -> screen = Screen.Pending(e)
                e.status == "invited" -> screen = Screen.Invited(e)
                e.status == "face_ready" -> screen = Screen.FaceReady(e)
                !e.active -> screen = Screen.Pending(e)
                else -> { Reminders.saveSchedule(ctx, e.workStart, e.workEnd, e.shiftLabel, e.workDays); loadHome(e); screen = Screen.Home(e) }
            }
        } catch (e: Exception) {
            // A Firestore read failure is not an authentication failure. Keep the
            // current screen/session; only a null Firebase user may route to Login.
            notice = "Gagal memperbarui data dari server: ${e.message ?: "periksa koneksi internet lalu coba muat ulang."}"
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
        FirebaseAuth.getInstance().signOut()
        try { CredentialManager.create(ctx).clearCredentialState(ClearCredentialStateRequest()) } catch (_: Exception) { }
        Reminders.clear(ctx); Reminders.setUid(ctx, null)
        screen = Screen.Login
    }

    fun googleSignIn() = scope.launch {
        busy = true
        try {
            val req = GetCredentialRequest.Builder().addCredentialOption(GetSignInWithGoogleOption.Builder(Config.WEB_CLIENT_ID).build()).build()
            val cred = CredentialManager.create(ctx).getCredential(activity, req).credential
            if (cred is CustomCredential && cred.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                val g = GoogleIdTokenCredential.createFrom(cred.data)
                FirebaseAuth.getInstance().signInWithCredential(GoogleAuthProvider.getCredential(g.idToken, null)).await()
                refresh()
            } else notice = "Jenis kredensial tidak didukung."
        } catch (e: Exception) { notice = "Login Google gagal: ${e.message}" }
        busy = false
    }

    fun submitRegistration() = scope.launch {
        val u = Repo.user ?: return@launch
        val ktp = ktpImage
        if (ktp == null) { notice = "Foto KTP belum ada. Kembali ke formulir dan pilih atau ambil foto KTP."; return@launch }
        busy = true
        var uploadedKtpPath: String? = null
        try {
            val ktpPath = "ktp/${u.uid}_${java.util.UUID.randomUUID()}.jpg"
            SupabaseStorage.upload(ktpPath, SupabaseStorage.toJpeg(ktp, 1600, 85))
            uploadedKtpPath = ktpPath
            Repo.createEmployee(u.uid, mapOf(
                "name" to NameFmt.title(draft.name.trim()), "email" to (u.email ?: ""), "phone" to draft.phone.trim(),
                "address" to draft.address.trim(), "birthDate" to (validBirth(draft.birth) ?: draft.birth.trim()),
                "nik" to draft.nik.trim(), "birthPlace" to draft.birthPlace.trim(), "gender" to draft.gender,
                "religion" to draft.religion.trim(), "nikConfirmedMismatch" to draft.nikConfirmed,
                "education" to mapOf("level" to draft.educationLevel.trim(), "schoolName" to draft.schoolName.trim(), "schoolCity" to draft.schoolCity.trim(), "graduationYear" to draft.graduationYear.trim()),
                "workHistory" to listOf(
                    mapOf("company" to draft.work1Company.trim(), "position" to draft.work1Position.trim(), "duration" to draft.work1Duration.trim(), "exitYear" to draft.work1ExitYear.trim(), "reason" to draft.work1Reason.trim()),
                    mapOf("company" to draft.work2Company.trim(), "position" to draft.work2Position.trim(), "duration" to draft.work2Duration.trim(), "exitYear" to draft.work2ExitYear.trim(), "reason" to draft.work2Reason.trim()),
                    mapOf("company" to draft.work3Company.trim(), "position" to draft.work3Position.trim(), "duration" to draft.work3Duration.trim(), "exitYear" to draft.work3ExitYear.trim(), "reason" to draft.work3Reason.trim())
                ).filter { row -> row.values.any { it.toString().isNotBlank() } },
                "registrationConsent" to draft.registrationConsent,
                "registrationConsentAt" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
                "ktpPhoto" to ktpPath, "position" to "", "status" to "pending",
                "workStart" to "08:00", "workEnd" to "16:00", "deviceId" to androidId()
            ))
            ktpImage = null
            ktpRaw = ""
            draft = Draft()
            refresh()
            notice = "Pendaftaran berhasil dikirim untuk diperiksa HR. Belum ada data biometrik wajah yang diambil. Tunggu kabar HR mengenai tahap selanjutnya."
        } catch (e: Exception) {
            uploadedKtpPath?.let { path -> try { Repo.cleanupUnreferencedPhoto(path) } catch (_: Exception) { } }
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
            office = Repo.office()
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
                            val masterPath = "master/${u.uid}_${java.util.UUID.randomUUID()}.jpg"
                            var masterUploaded = false
                            try {
                                SupabaseStorage.upload(masterPath, SupabaseStorage.toJpeg(r.photo))
                                masterUploaded = true
                                Repo.registerFace(u.uid, r.embeddings.flatMap { it.toList() }, masterPath, r.spoofScore.toDouble())
                                refresh()
                                notice = "Pendaftaran wajah berhasil. Silakan kembali/temui HR untuk penetapan jabatan dan aktivasi akun."
                            } catch (e: Exception) {
                                if (masterUploaded) try { Repo.cleanupUnreferencedPhoto(masterPath) } catch (_: Exception) { }
                                throw e
                            }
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
            val best = r.embeddings.maxOf { e -> emp.face.maxOfOrNull { FaceEngine.cosine(e, it) } ?: -1f }
            val fail: String? = when {
                r.spoofScore > office.spoofThreshold -> "Pengambilan gambar gagal, wajah kurang jelas."
                r.startSimilarity < 0.5f -> "Pengambilan gambar gagal, wajah kurang jelas."
                best < office.faceThreshold -> "Pengambilan gambar gagal, wajah kurang jelas."
                else -> null
            }
            if (fail != null) {
                // Verifikasi ditolak: tampilkan alasan saja. Foto tidak diunggah
                // dan tidak dibuatkan dokumen riwayat percobaan.
                floatingNotice = fail
                return@launch
            }
            // Foto hanya dikirim setelah verifikasi wajah lolos. Backend memvalidasi ulang
            // akun, perangkat, GPS, jadwal, skor, dan status absensi sebelum menyimpan foto/data.
            // Perangkat kosong akan diikat backend secara atomik hanya jika absensi berhasil.
            val jpeg = SupabaseStorage.toJpeg(r.photo)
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
                photoJpeg = jpeg
            )
            pendingLoc = null
            Reminders.markDone(ctx, type)
            loadHome((screen as? Screen.Home)?.emp ?: emp)
            notice = if (mode == Mode.CHECK_IN) {
                val late = Repo.lateMinutes(ts, WorkSchedule.startTime(LocalDate.now(Config.ZONE), emp.workStart, emp.shiftLabel))
                if (late > 0) "Absen masuk tercatat pukul ${Repo.fmt(ts)}.\n\nAnda terlambat $late menit. Kebijakan denda keterlambatan akan diinformasikan oleh HRD melalui diskusi."
                else "Absen masuk tercatat pukul ${Repo.fmt(ts)}. Tepat waktu. Terima kasih!"
            } else "Absen pulang tercatat pukul ${Repo.fmt(ts)}. Sampai jumpa!"
        } catch (e: Exception) {
            if (mode == Mode.REGISTER) {
                notice = "Pendaftaran wajah gagal: ${e.message ?: "silakan coba kembali."}"
            } else if (homeEmp != null) {
                // Periksa dokumen attendance dari SERVER sebelum meminta pengguna mencoba lagi.
                val latest = try { Repo.todayServer(homeEmp.uid) } catch (_: Exception) { null }
                val savedAt = when (mode) {
                    Mode.CHECK_IN -> latest?.getTimestamp("checkIn.ts")
                    Mode.CHECK_OUT -> latest?.getTimestamp("checkOut.ts")
                    else -> null
                }
                if (latest != null) today = latest
                if (savedAt != null) {
                    notice = if (mode == Mode.CHECK_IN) {
                        "Absen masuk ternyata sudah tersimpan pukul ${Repo.fmt(savedAt)}. Riwayat telah diperbarui."
                    } else {
                        "Absen pulang ternyata sudah tersimpan pukul ${Repo.fmt(savedAt)}. Riwayat telah diperbarui."
                    }
                    try { history = Repo.history(homeEmp.uid, homeEmp) } catch (_: Exception) { }
                } else {
                    val serverMessage = (e as? FirebaseFunctionsException)?.message
                        ?.substringAfter(": ")?.takeIf { it.isNotBlank() }
                    notice = when (e) {
                        is FirebaseFunctionsException -> "Absensi ditolak/gagal diproses oleh server (${e.code.name}): ${serverMessage ?: "Tidak ada keterangan dari server."}"
                        else -> "Gagal mengirim absensi (${e.javaClass.simpleName}): ${e.message ?: "Tidak ada keterangan error."}. Riwayat server belum menunjukkan absensi tersimpan. Periksa koneksi sebelum mencoba lagi."
                    }
                }
            } else {
                notice = "Verifikasi gagal: ${e.message ?: "silakan coba kembali."}"
            }
        } finally { busy = false }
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
            Screen.Loading -> Centered("Memuat...", "") { CircularProgressIndicator() }
            Screen.Login -> LoginScreen(busy = busy, onLogin = { googleSignIn() })
            Screen.Register -> RegisterForm(draft, { draft = it }, ktpImage, ktpBusy, ktpWarnings, ktpRaw, { b -> onKtpPicked(b) },
                onSubmit = { submitRegistration() }, onLogout = { signOut() })
            is Screen.Pending -> PendingScreen(contact = office.hrContact, busy = busy,
                onRefresh = { scope.launch { busy = true; refresh(); busy = false } }, onLogout = { signOut() })
            is Screen.Invited -> if (showFaceConsent) AgreementScreen(office.hrContact,
                onAccept = { confirmFaceConsent() }, onBack = { showFaceConsent = false })
            else InvitationScreen(s.emp, office.hrContact, busy,
                onEnroll = { showFaceConsent = true },
                onRespond = { response -> scope.launch {
                    busy = true
                    try { Repo.respondToInterview(response); refresh(); notice = if (response == "attending") "Konfirmasi hadir berhasil dikirim kepada HR." else "Konfirmasi tidak dapat hadir berhasil dikirim. HR dapat menjadwalkan ulang." }
                    catch (e: Exception) { notice = "Gagal mengirim konfirmasi: ${e.message}" }
                    finally { busy = false }
                } },
                onRefresh = { scope.launch { busy = true; refresh(); busy = false } }, onLogout = { signOut() })
            is Screen.FaceReady -> FaceReadyScreen(office.hrContact, busy,
                onRefresh = { scope.launch { busy = true; refresh(); busy = false } }, onLogout = { signOut() })
            is Screen.Rejected -> RejectedScreen(s.rejection, busy,
                onRefresh = { scope.launch { busy = true; refresh(); busy = false } }, onLogout = { signOut() })
            is Screen.Home -> HomeScreen(s.emp, today, history, permissionHistory, overtimeHistory, overtimeToday,
                onIn = { startAttendance(Mode.CHECK_IN, s.emp) }, onOut = { startAttendance(Mode.CHECK_OUT, s.emp) },
                onStartOvertime = { reason, endTime -> scope.launch {
                    busy = true
                    try { val otStatus = Repo.startOvertime(s.emp, reason, endTime); loadHome(s.emp); notice = if (otStatus == "hr_pending") "Pengajuan lembur tercatat. Tidak ada Mandor untuk kelompok Anda; HR akan memeriksa kemudian." else "Pengajuan lembur dikirim ke Mandor kelompok Anda." }
                    catch (e: Exception) { notice = "Gagal mengajukan lembur: ${e.message}" }
                    finally { busy = false }
                } },
                onRequest = { category, startDate, endDate, reason, requestedTime, photo -> scope.launch {
                    busy = true
                    var uploadedAttachmentPath: String? = null
                    try {
                        if (category == "Datang Terlambat") {
                            val latePhoto = photo?.let {
                                val path = "late_permissions/${LocalDate.now(Config.ZONE).toString().take(7)}/${s.emp.uid}_${System.currentTimeMillis()}.jpg"
                                SupabaseStorage.uploadDocument(path, it, "image/jpeg"); uploadedAttachmentPath = path; path
                            }
                            Repo.submitLatePermission(s.emp.uid, s.emp, startDate, reason, requestedTime ?: "", latePhoto)
                            notice = "Pengajuan datang terlambat berhasil dikirim dan menunggu pemeriksaan HRD."
                        } else {
                            val photoPath = photo?.let {
                                val path = "absences/${LocalDate.now(Config.ZONE).toString().take(7)}/${s.emp.uid}_${System.currentTimeMillis()}.jpg"
                                SupabaseStorage.uploadDocument(path, it, "image/jpeg"); uploadedAttachmentPath = path; path
                            }
                            Repo.submitAbsence(s.emp.uid, s.emp, startDate, endDate, reason, category, photoPath)
                            notice = "Pengajuan $category berhasil dikirim dan menunggu pemeriksaan HRD."
                        }
                        loadHome(s.emp)
                    } catch (e: Exception) {
                        uploadedAttachmentPath?.let { path -> runCatching { Repo.cleanupUnreferencedPhoto(path) } }
                        notice = "Pengajuan gagal dikirim: ${e.message}"
                    } finally { busy = false }
                } }, onLogout = { signOut() })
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


internal val Navy = androidx.compose.ui.graphics.Color(0xFF102A43)
internal val Ink = androidx.compose.ui.graphics.Color(0xFF243B53)
internal val Muted = androidx.compose.ui.graphics.Color(0xFF627D98)
internal val Teal = androidx.compose.ui.graphics.Color(0xFF168C83)
internal val TealPale = androidx.compose.ui.graphics.Color(0xFFE7F5F2)
internal val Warm = androidx.compose.ui.graphics.Color(0xFFF7F5F0)
internal val Line = androidx.compose.ui.graphics.Color(0xFFE3E8EE)
internal val AmberPale = androidx.compose.ui.graphics.Color(0xFFFFF4D6)

@Composable
internal fun BrandHeader(subtitle: String = "ABSENSI KARYAWAN") {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
        Surface(color = Navy, shape = androidx.compose.foundation.shape.RoundedCornerShape(13.dp), modifier = Modifier.size(42.dp)) {
            Box(contentAlignment = Alignment.Center) { Text("◷", color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.headlineMedium) }
        }
        Column {
            Text("Belgindo Attend", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
            Text(subtitle, color = Muted, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, letterSpacing = androidx.compose.ui.unit.TextUnit.Unspecified)
        }
    }
}

@Composable
internal fun PageShell(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(Warm).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 22.dp), verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
}

@Composable
private fun LoginScreen(busy: Boolean, onLogin: () -> Unit) {
    PageShell {
        BrandHeader()
        Spacer(Modifier.height(18.dp))
        Text("Selamat datang kembali.", color = Navy, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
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
        Text("Belgindo Attend · Absensi Karyawan", color = Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}

@Composable
private fun PendingScreen(contact: String, busy: Boolean, onRefresh: () -> Unit, onLogout: () -> Unit) {
    CandidateStatusPage("MENUNGGU", "Pendaftaran diterima", "Data diri dan foto KTP sudah dikirim untuk diperiksa HR. Pada tahap ini belum diambil foto wajah atau data biometrik.", contact, busy, onRefresh, onLogout) {
        Text("HR akan menghubungi Anda jika mengundang interview. Periksa status kembali nanti; aplikasi juga memperbarui status otomatis saat tetap terbuka.", color = Muted)
    }
}

@Composable
private fun InvitationScreen(emp: Employee, contact: String, busy: Boolean, onEnroll: () -> Unit, onRespond: (String) -> Unit, onRefresh: () -> Unit, onLogout: () -> Unit) {
    val until = emp.faceEnrollmentUntil?.toDate()?.time ?: 0L
    val gateOpen = until > System.currentTimeMillis()
    CandidateStatusPage("UNDANGAN INTERVIEW", "Anda diundang", "${invitationLabel(emp)}\n\nPersiapkan diri dan hadir sesuai jadwal yang diberikan HR.", contact, busy, onRefresh, onLogout) {
        HorizontalDivider(color = Line)
        when (emp.interviewResponse) {
            "attending" -> Text("Konfirmasi: Anda menyatakan akan hadir.", color = Teal, fontWeight = FontWeight.SemiBold)
            "cannot_attend" -> Text("Konfirmasi: Anda tidak dapat hadir. Menunggu jadwal ulang dari HR.", color = Muted, fontWeight = FontWeight.SemiBold)
            else -> {
                Text("Mohon konfirmasi kehadiran Anda agar HR dapat membuka pendaftaran wajah saat jadwal interview.", color = Muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onRespond("attending") }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("Saya akan hadir") }
                    OutlinedButton(onClick = { onRespond("cannot_attend") }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("Tidak dapat hadir") }
                }
            }
        }
        Text(if (gateOpen) "Pendaftaran wajah dibuka HR hingga ${formatLocalDateTime(emp.faceEnrollmentUntil)}." else "Pendaftaran wajah belum dibuka HR atau jendela dua jamnya sudah berakhir.", color = Muted)
        if (gateOpen && emp.interviewResponse == "attending") Button(onEnroll, modifier = Modifier.fillMaxWidth().height(50.dp), colors = ButtonDefaults.buttonColors(containerColor = Teal), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) { Text("Lanjut ke persetujuan dan pendaftaran wajah", fontWeight = FontWeight.Bold) }
        else Text("Jika jendela pendaftaran telah berakhir, hubungi HR untuk membukanya kembali.", color = Ink, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun FaceReadyScreen(contact: String, busy: Boolean, onRefresh: () -> Unit, onLogout: () -> Unit) {
    CandidateStatusPage("WAJAH TEREGISTRASI", "Silakan kembali ke HR", "Pendaftaran wajah berhasil diterima. Akun Anda belum aktif dan belum dapat digunakan untuk absensi.", contact, busy, onRefresh, onLogout) {
        Text("HR akan meninjau data, menetapkan jabatan, dan mengaktifkan akun. Silakan kembali/temui HR untuk melanjutkan tahap tersebut.", color = Muted)
    }
}

@Composable
private fun RejectedScreen(rejection: RegistrationRejection, busy: Boolean, onRefresh: () -> Unit, onLogout: () -> Unit) {
    val expiry = rejection.expiresAt?.toDate()?.let { formatDate(it.time) } ?: "belum tersedia"
    CandidateStatusPage("PENDAFTARAN DITOLAK", "Status pendaftaran: ditolak", "HR telah menolak pendaftaran ini. Silakan hubungi HR jika memerlukan informasi lebih lanjut.", "", busy, onRefresh, onLogout) {
        Text("Pendaftaran ulang tersedia setelah: $expiry", color = Muted)
        Text("Data identitas/KTP pendaftaran sebelumnya telah dihapus oleh HR.", color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun CandidateStatusPage(
    label: String, title: String, message: String, contact: String, busy: Boolean,
    onRefresh: () -> Unit, onLogout: () -> Unit, extra: @Composable ColumnScope.() -> Unit
) {
    PageShell {
        BrandHeader()
        Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(13.dp)) {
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

private fun formatLocalDateTime(timestamp: com.google.firebase.Timestamp?): String =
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
private fun HomeScreen(
    emp: Employee, today: com.google.firebase.firestore.DocumentSnapshot?, history: List<DayRecord>,
    permissions: List<PermissionRecord>, overtimes: List<OvertimeRecord>, overtimeToday: com.google.firebase.firestore.DocumentSnapshot?,
    onIn: () -> Unit, onOut: () -> Unit, onStartOvertime: (String, String) -> Unit,
    onRequest: (String, String, String, String, String?, ByteArray?) -> Unit, onLogout: () -> Unit
) {
    val ctx = LocalContext.current
    var selectedTab by remember { mutableIntStateOf(0) }
    var privateMasterPhotoUrl by remember(emp.masterPhoto) { mutableStateOf<String?>(null) }
    LaunchedEffect(emp.uid, emp.masterPhoto) {
        privateMasterPhotoUrl = if (emp.masterPhoto.isNotBlank()) runCatching { Repo.myMasterPhotoUrl() }.getOrNull() else null
    }
    var rIn by remember { mutableStateOf(Reminders.remindIn(ctx)) }
    var rOut by remember { mutableStateOf(Reminders.remindOut(ctx)) }
    var showAbsence by remember { mutableStateOf(false) }
    var showOvertime by remember { mutableStateOf(false) }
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
    LaunchedEffect(emp.uid, emp.isCoordinator) {
        if (emp.isCoordinator) {
            runCatching { Repo.registerMandorNotificationToken() }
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
    LaunchedEffect(selectedTab, calendarYear) {
        if (selectedTab == 0) {
            calendarLoading = true
            calendarError = null
            try { holidayRows = Repo.holidays(calendarYear) }
            catch (e: Exception) { calendarError = "Kalender belum dapat dimuat. Periksa koneksi dan Firestore Rules koleksi holidays." }
            finally { calendarLoading = false }
        }
    }
    val inTs = today?.getTimestamp("checkIn.ts")
    val outTs = today?.getTimestamp("checkOut.ts")
    // Evaluasi jam pulang memakai zona waktu kantor (Asia/Jakarta). UI diperbarui
    // berkala agar tombol lembur baru muncul setelah jadwal pulang terlewati.
    var currentTime by remember { mutableStateOf(LocalTime.now(Config.ZONE)) }
    var liveOvertime by remember(overtimeToday?.id) { mutableStateOf(overtimeToday) }
    LaunchedEffect(emp.uid) {
        while (true) {
            currentTime = LocalTime.now(Config.ZONE)
            liveOvertime = try { Repo.activeOvertime(emp.uid) } catch (_: Exception) { liveOvertime }
            delay(15_000)
        }
    }
    val afterWorkEnd = WorkSchedule.isWorkDay(scheduleDate, emp.workDays) && runCatching { !currentTime.isBefore(LocalTime.parse(effectiveWorkEnd)) }.getOrDefault(false)
    val otStatusForLock = liveOvertime?.getString("status") ?: "none"
    val otEndTime = liveOvertime?.getString("endTime")
    val clockOutLocked = otStatusForLock == "approved" && runCatching {
        val end = LocalTime.parse(otEndTime ?: LocalTime.parse(effectiveWorkEnd).plusHours(4).format(DateTimeFormatter.ofPattern("HH:mm")))
        currentTime.isBefore(end.minusMinutes(5))
    }.getOrDefault(true)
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
                    add(Triple(0, "⌂", "Beranda")); add(Triple(1, "▤", "Riwayat Absensi")); add(Triple(3, "▣", "Pengajuan Izin"))
                    if (emp.isCoordinator) add(Triple(7, "✓", "Persetujuan Lembur Tim"))
                    add(Triple(4, "●", "Profil Saya")); add(Triple(6, "⚙", "Pengaturan"))
                }
                menuItems.forEach { (tab, symbol, label) ->
                    NavigationDrawerItem(
                        icon = { Text(symbol, style = MaterialTheme.typography.titleLarge, color = Teal) },
                        label = { Text(label, fontWeight = if (selectedTab == tab) FontWeight.Bold else FontWeight.Medium) },
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab; drawerScope.launch { drawerState.close() } },
                        modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                    )
                }
                Spacer(Modifier.weight(1f))
                NavigationDrawerItem(icon = { Text("⇥", color = androidx.compose.ui.graphics.Color(0xFFB42318)) }, label = { Text("Keluar") }, selected = false,
                    onClick = { drawerScope.launch { drawerState.close() }; onLogout() }, modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding))
                Spacer(Modifier.height(12.dp))
            }
        }
    ) {
    Scaffold(
        containerColor = Warm,
        bottomBar = {
            NavigationBar(containerColor = androidx.compose.ui.graphics.Color.White) {
                NavigationBarItem(selected = selectedTab == 0, onClick = { selectedTab = 0 },
                    icon = { Text("⌂", style = MaterialTheme.typography.titleLarge) }, label = { Text("Beranda") })
                NavigationBarItem(selected = selectedTab == 1, onClick = { selectedTab = 1 },
                    icon = { Text("▤", style = MaterialTheme.typography.titleLarge) }, label = { Text("Riwayat") })
                // Tombol ABSEN adalah item ketiga pada menu bawah, bukan tombol di konten Beranda.
                NavigationBarItem(selected = false, enabled = outTs == null && !clockOutLocked,
                    onClick = { if (inTs == null) onIn() else onOut() },
                    icon = {
                        Box(Modifier.offset(y = (-5).dp).size(50.dp)
                            .background(Teal, androidx.compose.foundation.shape.CircleShape),
                            contentAlignment = Alignment.Center) {
                            Text("◎", color = androidx.compose.ui.graphics.Color.White,
                                style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        }
                    },
                    label = { Text("ABSEN", fontWeight = FontWeight.Bold) })
                NavigationBarItem(selected = selectedTab == 3, onClick = { selectedTab = 3 },
                    icon = { Text("▣", style = MaterialTheme.typography.titleLarge) }, label = { Text("Pengajuan") })
                NavigationBarItem(selected = selectedTab == 4, onClick = { selectedTab = 4 },
                    icon = { Text("●", style = MaterialTheme.typography.titleLarge) }, label = { Text("Profil") })
            }
        }
    ) { inset ->
        Column(Modifier.fillMaxSize().background(Warm).verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = inset.calculateBottomPadding() + 18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { drawerScope.launch { drawerState.open() } }, contentPadding = PaddingValues(horizontal = 13.dp, vertical = 7.dp)) { Text("☰  MENU", color = Navy, fontWeight = FontWeight.Bold) }
                Text("Belgindo Attend", color = Navy, fontWeight = FontWeight.Bold)
            }
            when (selectedTab) {
                0 -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        BrandHeader("RUANG KARYAWAN")
                        TextButton(onClick = onLogout) { Text("Keluar", color = Muted) }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Selamat datang, ${emp.name}", color = Navy, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text("${emp.position} · ${emp.shiftLabel.uppercase()} · ${effectiveWorkStart}–${effectiveWorkEnd} WIB", color = Muted)
                    }
                    Card(colors = CardDefaults.cardColors(containerColor = Navy), shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp)) {
                        Column(Modifier.fillMaxWidth().padding(19.dp), verticalArrangement = Arrangement.spacedBy(13.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("KEHADIRAN HARI INI", color = androidx.compose.ui.graphics.Color(0xFFB7DAD5), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            Text(if (inTs == null) "Belum absen masuk" else if (outTs == null) "Anda sudah masuk" else "Hari kerja selesai", color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                AttendanceTime("MASUK", inTs?.let { Repo.fmt(it) } ?: "—", Modifier.weight(1f))
                                AttendanceTime("PULANG", outTs?.let { Repo.fmt(it) } ?: "—", Modifier.weight(1f))
                            }
                            if (inTs != null) { val l = Repo.lateMinutes(inTs, WorkSchedule.startTime(scheduleDate, emp.workStart, emp.shiftLabel)); if (l > 0) Text("Terlambat $l menit", color = androidx.compose.ui.graphics.Color(0xFFFFD7A0)) }
                            Text("Gunakan tombol ABSEN di tengah menu bawah untuk absen masuk atau pulang. Verifikasi lokasi dan wajah dilakukan sebelum absensi disimpan.", color = androidx.compose.ui.graphics.Color(0xFFD9E2EC), style = MaterialTheme.typography.bodySmall)
                            OutlinedButton(onClick = { showAbsence = true }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.outlinedButtonColors(contentColor = Teal), border = androidx.compose.foundation.BorderStroke(1.dp, Teal)) { Text("PENGAJUAN IZIN", fontWeight = FontWeight.Bold) }
                        }
                    }
                    EmployeeMonthlyCalendar(
                        emp = emp,
                        month = calendarMonth,
                        selectedDate = selectedCalendarDate,
                        rows = holidayRows,
                        loading = calendarLoading,
                        error = calendarError,
                        onPreviousMonth = { val newMonth = calendarMonth.minusMonths(1); calendarMonth = newMonth; selectedCalendarDate = newMonth },
                        onNextMonth = { val newMonth = calendarMonth.plusMonths(1); calendarMonth = newMonth; selectedCalendarDate = newMonth },
                        onSelectDate = { selectedCalendarDate = it }
                    )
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
                        val showOvertimePrompt = afterWorkEnd && outTs == null && otStatus !in listOf("pending", "approved", "active", "completed", "hr_pending", "completed_pending_hr", "hr_confirmed", "completed_hr_confirmed")
                        // Kartu lembur tidak ditampilkan sebelum jam pulang. Setelah jam pulang,
                        // karyawan memilih Absen Pulang atau mulai Lembur.
                        if (showOvertimePrompt || otStatus in listOf("pending", "approved", "active", "completed", "hr_pending", "completed_pending_hr", "hr_confirmed", "completed_hr_confirmed")) {
                            Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color(0xFFFFF7E8)), shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, androidx.compose.ui.graphics.Color(0xFFE9C46A))) {
                                Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                    Text("LEMBUR", color = androidx.compose.ui.graphics.Color(0xFF8A5A00), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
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
                                        else -> {
                                            Text("Anda telah melewati jam absen, apakah anda lembur?", color = Navy, fontWeight = FontWeight.SemiBold)
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                Button(onClick = { if (inTs == null) onIn() else onOut() }, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Teal)) { Text("ABSEN") }
                                                Button(onClick = { showOvertime = true }, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = androidx.compose.ui.graphics.Color(0xFFB45309))) { Text("AJUKAN LEMBUR") }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                1 -> {
                    BrandHeader("RIWAYAT KEHADIRAN")
                    Text("Riwayat absensi", color = Navy, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    if (history.isEmpty()) Text("Belum ada riwayat kehadiran.", color = Muted)
                    history.forEach { day -> Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
                        Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) { Column { Text(day.date, color = Navy, fontWeight = FontWeight.SemiBold); if (day.lateMinutes > 0) Text("Terlambat ${day.lateMinutes} menit", color = androidx.compose.ui.graphics.Color(0xFF9E3A38)) }; Text("${day.inTime ?: "—"} → ${day.outTime ?: "—"}", color = Ink) }
                    } }
                    Text("Riwayat lembur", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    if (overtimes.isEmpty()) Text("Belum ada riwayat lembur.", color = Muted)
                    overtimes.forEach { o -> Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) { Column(Modifier.fillMaxWidth().padding(13.dp)) { Text("${o.date} · ${o.status.uppercase()}", color = Navy, fontWeight = FontWeight.Bold); Text("${o.startTime ?: "—"} → ${o.endTime ?: "berlangsung"} WIB", color = Ink); Text(o.reason, color = Muted) } } }
                }
                3 -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) { BrandHeader("PENGAJUAN KARYAWAN"); TextButton(onClick = onLogout) { Text("Keluar") } }
                    Text("Pengajuan izin dan cuti", color = Navy, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Button(onClick = { showAbsence = true }, modifier = Modifier.fillMaxWidth()) { Text("BUAT PENGAJUAN") }
                    if (permissions.isEmpty()) Text("Belum ada riwayat pengajuan izin.", color = Muted)
                    permissions.forEach { a -> Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) { Column(Modifier.fillMaxWidth().padding(13.dp)) {
                        Text("${a.category} · ${a.date}${if (a.endDate != a.date) " – ${a.endDate}" else ""}", color = Navy, fontWeight = FontWeight.Bold)
                        Text(if (a.status == "pending") "MENUNGGU PERSETUJUAN HR" else a.status.uppercase(), color = if (a.status == "approved") Teal else if (a.status == "rejected") androidx.compose.ui.graphics.Color(0xFFB42318) else androidx.compose.ui.graphics.Color(0xFFB7791F), fontWeight = FontWeight.SemiBold)
                        if (!a.requestedTime.isNullOrBlank()) Text("Waktu diminta: ${a.requestedTime} WIB", color = Muted)
                        Text(a.reason, color = Ink)
                    } } }
                }
                6 -> {
                    BrandHeader("PENGATURAN APLIKASI")
                    Text("Pengaturan", color = Navy, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
                        Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("PENGINGAT ABSENSI", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            Text("Atur pengingat pribadi untuk membantu Anda tidak lupa melakukan absensi.", color = Muted, style = MaterialTheme.typography.bodySmall)
                            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(rIn, { rIn = it; Reminders.setRemindIn(ctx, it) }); Text("Ingatkan pukul ${WorkSchedule.startTime(scheduleDate, emp.workStart, emp.shiftLabel)} jika belum absen masuk", color = Ink, style = MaterialTheme.typography.bodySmall) }
                            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(rOut, { rOut = it; Reminders.setRemindOut(ctx, it) }); Text("Ingatkan jam pulang: mengikuti jadwal ${emp.shiftLabel.uppercase()}; Minggu tanpa notifikasi", color = Ink, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
                7 -> {
                    BrandHeader("TUGAS MANDOR")
                    Text("Persetujuan lembur tim", color = Navy, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text("Hanya pengajuan anggota tim yang menjadi tanggung jawab Anda.", color = Muted)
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
                else -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) { BrandHeader("PROFIL KARYAWAN"); TextButton(onClick = onLogout) { Text("Keluar") } }
                    Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), border = androidx.compose.foundation.BorderStroke(1.dp, Line), shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp)) {
                        Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(9.dp)) {
                            if (!privateMasterPhotoUrl.isNullOrBlank()) {
                                AsyncImage(model = privateMasterPhotoUrl, contentDescription = "Foto profil ${emp.name}", modifier = Modifier.size(112.dp).clip(androidx.compose.foundation.shape.CircleShape), contentScale = ContentScale.Crop)
                            } else Surface(modifier = Modifier.size(112.dp), color = Teal, shape = androidx.compose.foundation.shape.CircleShape) { Box(contentAlignment = Alignment.Center) { Text(emp.name.take(1).uppercase(), color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.headlineLarge) } }
                            Text(emp.name, color = Navy, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            Text(emp.position, color = Muted)
                            if (emp.employeeId.isNotBlank()) {
                                Text(emp.employeeId, color = Teal, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                                val qr = remember(emp.employeeId) { makeQrBitmap(emp.employeeId) }
                                qr?.let { Image(bitmap = it.asImageBitmap(), contentDescription = "QR Code ID karyawan", modifier = Modifier.size(190.dp)) }
                                Text("Tunjukkan QR ini saat diperlukan untuk identifikasi karyawan.", color = Muted, style = MaterialTheme.typography.bodySmall)
                            } else {
                                Text("ID karyawan belum diterbitkan HR.", color = Muted)
                            }
                            HorizontalDivider()
                            ProfileField("Email", emp.email); ProfileField("Telepon", emp.phone); ProfileField("Jadwal kerja hari ini", "${effectiveWorkStart} – ${effectiveWorkEnd} WIB")
                        }
                    }
                }
            }
            Text("Belgindo Attend · Data kehadiran tersinkron", color = Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.CenterHorizontally))
        }
    }
    }
    if (showOvertime) AlertDialog(onDismissRequest = { showOvertime = false }, title = { Text("Pengajuan Lembur") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(value = overtimeReason, onValueChange = { overtimeReason = it }, label = { Text("Pekerjaan") }, minLines = 3)
            OutlinedTextField(value = overtimeEndTime, onValueChange = { v -> if (v.length <= 5 && v.all { it.isDigit() || it == ':' }) overtimeEndTime = v }, label = { Text("Jam Selesai Lembur (HH:mm)") }, singleLine = true)
            Text("Default: 4 jam setelah jadwal pulang (${runCatching { LocalTime.parse(effectiveWorkEnd).plusHours(4).format(DateTimeFormatter.ofPattern("HH:mm")) }.getOrDefault("20:00")} WIB).", color = Muted, style = MaterialTheme.typography.bodySmall)
        } },
        confirmButton = { TextButton(onClick = { val r = overtimeReason.trim(); val t = overtimeEndTime.trim(); if (r.isNotEmpty() && runCatching { LocalTime.parse(t); true }.getOrDefault(false)) { showOvertime = false; overtimeReason = ""; onStartOvertime(r, t) } }) { Text("Kirim Pengajuan") } },
        dismissButton = { TextButton(onClick = { showOvertime = false }) { Text("Batal") } })
    if (showAbsence) UnifiedRequestDialog(emp, onDismiss = { showAbsence = false }, onSubmit = { category, startDate, endDate, reason, time, photo -> showAbsence = false; onRequest(category, startDate, endDate, reason, time, photo) })
}

@Composable private fun ProfileField(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text(label, color = Muted); Text(value.ifBlank { "—" }, color = Ink, fontWeight = FontWeight.Medium) }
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
    loading: Boolean,
    error: String?,
    onPreviousMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onSelectDate: (LocalDate) -> Unit
) {
    val holidays = remember(rows) { rows.associateBy { it["date"]?.toString().orEmpty() } }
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
                    Text("KALENDER KEHADIRAN", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    Text(monthName.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale("id", "ID")) else it.toString() }, color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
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
                        val isSelected = date == selectedDate
                        val isToday = date == today
                        val isOff = date != null && (date.dayOfWeek == java.time.DayOfWeek.SUNDAY || (emp.workDays.isNotEmpty() && date.dayOfWeek.value !in emp.workDays))
                        val bg = when {
                            isSelected -> Teal.copy(alpha = 0.15f)
                            isToday -> androidx.compose.ui.graphics.Color(0xFFEAF2FF)
                            else -> androidx.compose.ui.graphics.Color.Transparent
                        }
                        Column(
                            Modifier.weight(1f).height(48.dp)
                                .background(bg, androidx.compose.foundation.shape.RoundedCornerShape(9.dp))
                                .then(if (date != null) Modifier.clickable { onSelectDate(date) } else Modifier)
                                .padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            if (date != null) {
                                Text(date.dayOfMonth.toString(), color = when {
                                    holiday != null -> androidx.compose.ui.graphics.Color(0xFFB42318)
                                    column == 5 -> Navy
                                    column == 6 -> androidx.compose.ui.graphics.Color(0xFFB42318)
                                    isOff -> Muted
                                    else -> Navy
                                }, fontWeight = if (isSelected || isToday || holiday != null) FontWeight.Bold else FontWeight.Medium,
                                    style = MaterialTheme.typography.bodyMedium)
                                Box(Modifier.size(5.dp).background(
                                    when {
                                        holiday != null -> androidx.compose.ui.graphics.Color(0xFFB42318)
                                        isToday -> Teal
                                        else -> androidx.compose.ui.graphics.Color.Transparent
                                    }, androidx.compose.foundation.shape.CircleShape))
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("● Libur", color = androidx.compose.ui.graphics.Color(0xFFB42318), style = MaterialTheme.typography.labelSmall)
                Text("● Hari ini", color = Teal, style = MaterialTheme.typography.labelSmall)
                Text("Abu-abu: non-kerja", color = Muted, style = MaterialTheme.typography.labelSmall)
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Teal)
            error?.let { Text(it, color = androidx.compose.ui.graphics.Color(0xFFB42318), style = MaterialTheme.typography.bodySmall) }
            HorizontalDivider(color = Line)
            Text(selectedDate.format(DateTimeFormatter.ofPattern("EEEE, dd MMMM yyyy", Locale("id", "ID"))).replaceFirstChar { it.titlecase(Locale("id", "ID")) }, color = Navy, fontWeight = FontWeight.Bold)
            Text(selectedLabel, color = if (selectedHoliday != null) androidx.compose.ui.graphics.Color(0xFFB42318) else Muted, style = MaterialTheme.typography.bodySmall)
            if (emp.workDays.isEmpty()) Text("Jadwal hari kerja belum lengkap pada profil. Kalender tetap mengenali hari berdasarkan tanggal.", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun UnifiedRequestDialog(
    emp: Employee, onDismiss: () -> Unit,
    onSubmit: (String, String, String, String, String?, ByteArray?) -> Unit
) {
    val ctx = LocalContext.current
    val categories = listOf("Datang Terlambat", "Izin Pulang Lebih Cepat", "Tidak Masuk", "Cuti")
    var category by remember { mutableStateOf(categories[0]) }
    var expanded by remember { mutableStateOf(false) }
    var reason by remember { mutableStateOf("") }
    var startDate by remember { mutableStateOf(LocalDate.now(Config.ZONE).toString()) }
    var endDate by remember { mutableStateOf(LocalDate.now(Config.ZONE).toString()) }
    var requestedTime by remember { mutableStateOf("") }          // kosong sampai karyawan mengisi
    var photo by remember { mutableStateOf<ByteArray?>(null) }
    var photoLabel by remember { mutableStateOf("Belum ada foto (opsional)") }
    var camUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val maxBytes = 2 * 1024 * 1024

    fun chooseDate(initial: String, update: (String) -> Unit) {
        val d = try { LocalDate.parse(initial) } catch (_: Exception) { LocalDate.now(Config.ZONE) }
        DatePickerDialog(ctx, { _, y, m, day -> update(LocalDate.of(y, m + 1, day).toString()) }, d.year, d.monthValue - 1, d.dayOfMonth).show()
    }
    /** Foto pendukung selalu dikompres agar <= 2 MB. */
    fun accept(bmp: Bitmap?) {
        if (bmp == null) { photoLabel = "Gambar tidak dapat dibaca"; return }
        val bytes = ImageUtil.compressJpeg(bmp, maxBytes)
        photo = bytes
        photoLabel = "Foto terpilih (%.1f MB dari maks. 2 MB)".format(bytes.size / 1048576.0)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) accept(ImageUtil.decodeUri(ctx, uri, 2000))
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) accept(camUri?.let { ImageUtil.decodeUri(ctx, it, 2000) })
    }
    fun takePhoto() {
        val f = java.io.File(ctx.cacheDir, "pendukung_${System.currentTimeMillis()}.jpg")
        val u = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
        camUri = u
        camera.launch(u)
    }

    val isLate = category == "Datang Terlambat"
    val isEarlyOut = category == "Izin Pulang Lebih Cepat"
    val validTime = try { LocalTime.parse(requestedTime).isAfter(LocalTime.of(0, 0)) } catch (_: Exception) { false }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Pengajuan Izin") },
        modifier = Modifier.fillMaxWidth(0.96f),
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = emp.name, onValueChange = {}, readOnly = true, label = { Text("Nama karyawan") }, modifier = Modifier.fillMaxWidth())
            Box {
                OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) { Text("Jenis pengajuan: $category") }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    categories.forEach { item ->
                        DropdownMenuItem(text = { Text(item) }, onClick = {
                            category = item; expanded = false
                            if (item == "Cuti") reason = "Ambil cuti" else if (reason == "Ambil cuti") reason = ""
                        })
                    }
                }
            }
            OutlinedTextField(
                value = startDate, onValueChange = {}, readOnly = true, label = { Text(if (isLate) "Tanggal kedatangan" else "Tanggal mulai") },
                modifier = Modifier.fillMaxWidth(), trailingIcon = { TextButton({ chooseDate(startDate) { startDate = it; if (endDate < it) endDate = it } }) { Text("Kalender") } }
            )
            if (!isLate && !isEarlyOut) OutlinedTextField(
                value = endDate, onValueChange = {}, readOnly = true, label = { Text("Tanggal sampai") },
                modifier = Modifier.fillMaxWidth(), trailingIcon = { TextButton({ chooseDate(endDate) { endDate = it } }) { Text("Kalender") } }
            )
            if (isLate) MaskedField(
                value = requestedTime, onValueChange = { requestedTime = it }, mask = "##:##",
                label = "Jam kedatangan", placeholder = "HH:mm", modifier = Modifier.fillMaxWidth(),
                isError = requestedTime.length == 5 && !validTime
            )
            OutlinedTextField(value = reason, onValueChange = { reason = it }, label = { Text(when (category) { "Cuti" -> "Alasan cuti"; "Izin Pulang Lebih Cepat" -> "Alasan pulang lebih cepat"; else -> "Alasan" }) }, minLines = 2, modifier = Modifier.fillMaxWidth())
            Text("Foto pendukung dokumen (opsional, maks. 2 MB)", color = Ink, style = MaterialTheme.typography.labelLarge)
            Text(photoLabel, color = Muted, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ picker.launch("image/*") }) { Text("Galeri") }
                OutlinedButton({ takePhoto() }) { Text("Kamera") }
                if (photo != null) TextButton({ photo = null; photoLabel = "Belum ada foto (opsional)" }) { Text("Hapus foto") }
            }
        } },
        confirmButton = {
            TextButton(
                enabled = reason.isNotBlank() && startDate <= endDate && (!isLate || validTime),
                onClick = { onSubmit(category, startDate, if (isEarlyOut) startDate else endDate, reason.trim(), if (isLate) requestedTime else null, photo) }
            ) { Text("Kirim") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } }
    )
}

@Composable
private fun AttendanceTime(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(modifier, color = androidx.compose.ui.graphics.Color(0xFF243B53), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(label, color = androidx.compose.ui.graphics.Color(0xFFB7DAD5), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            Text(value, color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
    }
}
