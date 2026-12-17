package com.belgindorayaabsen

import android.Manifest
import android.app.Activity
import android.app.DatePickerDialog
import android.content.Context
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { AppRoot(this) } } }
    }
}

private enum class Mode { REGISTER, CHECK_IN, CHECK_OUT }
private sealed interface Screen {
    data object Loading : Screen
    data object Login : Screen
    data object Register : Screen
    data class Pending(val emp: Employee) : Screen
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
    var today by remember { mutableStateOf<com.google.firebase.firestore.DocumentSnapshot?>(null) }
    var history by remember { mutableStateOf<List<DayRecord>>(emptyList()) }
    var absenceHistory by remember { mutableStateOf<List<AbsenceRecord>>(emptyList()) }
    var overtimeHistory by remember { mutableStateOf<List<OvertimeRecord>>(emptyList()) }
    var overtimeToday by remember { mutableStateOf<com.google.firebase.firestore.DocumentSnapshot?>(null) }
    var pendingLoc by remember { mutableStateOf<Pair<android.location.Location, Double>?>(null) }
    var draft by remember { mutableStateOf(Draft(name = Repo.user?.displayName ?: "")) }

    suspend fun loadHome(emp: Employee) {
        try {
            today = Repo.today(emp.uid)
            Reminders.syncFromServer(ctx, today?.get("checkIn") != null, today?.get("checkOut") != null)
            history = Repo.history(emp.uid, emp)
            absenceHistory = Repo.absenceHistory(emp.uid)
            overtimeHistory = Repo.overtimeHistory(emp.uid)
            overtimeToday = Repo.activeOvertime(emp.uid)
        } catch (_: Exception) { }
    }

    suspend fun refresh() {
        val u = Repo.user
        if (u == null) { screen = Screen.Login; return }
        try {
            office = Repo.office()
            val e = Repo.employee(u.uid)
            Reminders.setUid(ctx, u.uid)
            when {
                e == null -> { draft = draft.copy(name = draft.name.ifBlank { u.displayName ?: "" }); screen = Screen.Register }
                !e.active -> screen = Screen.Pending(e)
                else -> { Reminders.saveSchedule(ctx, e.workStart, e.workEnd); loadHome(e); screen = Screen.Home(e) }
            }
        } catch (e: Exception) { notice = "Gagal memuat data: ${e.message}"; screen = Screen.Login }
    }
    LaunchedEffect(Unit) { refresh() }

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

    fun startAttendance(mode: Mode, emp: Employee) = scope.launch {
        val t = today
        if (mode == Mode.CHECK_IN && t?.get("checkIn") != null) { notice = "Anda sudah absen masuk hari ini."; return@launch }
        if (mode == Mode.CHECK_OUT && t?.get("checkIn") == null) { notice = "Anda belum absen masuk hari ini."; return@launch }
        if (mode == Mode.CHECK_OUT && t?.get("checkOut") != null) { notice = "Anda sudah absen pulang hari ini."; return@launch }
        if (mode == Mode.CHECK_IN) {
            val now = LocalTime.now(Config.ZONE)
            val minute = now.hour * 60 + now.minute
            when {
                minute in (8 * 60 + 6)..(8 * 60 + 30) -> { notice = "Absensi masuk dinonaktifkan pukul 08.06–08.30 WIB. Jika memiliki izin terlambat, absensi dapat dilakukan mulai waktu yang disetujui HRD setelah pukul 08.30."; return@launch }
                minute >= 8 * 60 + 31 -> {
                    val permission = try { Repo.approvedLatePermission(emp.uid, LocalDate.now(Config.ZONE).toString()) } catch (_: Exception) { null }
                    val allowed = permission?.getString("allowedTime") ?: permission?.getString("requestedTime")
                    val allowedAt = try { allowed?.let { LocalTime.parse(it) } } catch (_: Exception) { null }
                    if (permission == null || allowedAt == null || now.isBefore(allowedAt)) {
                        notice = if (permission == null) "Absensi setelah pukul 08.30 hanya dapat dilakukan dengan izin terlambat yang disetujui HRD." else "Absensi baru dapat dilakukan mulai pukul ${allowed ?: "—"} WIB sesuai persetujuan HRD."
                        return@launch
                    }
                }
                minute in (8 * 60)..(8 * 60 + 5) -> Toast.makeText(ctx, "Peringatan: absensi pada 08.00–08.05 WIB tercatat terlambat.", Toast.LENGTH_LONG).show()
                minute in (7 * 60 + 56)..(7 * 60 + 59) -> Toast.makeText(ctx, "Peringatan ringan: waktu absensi sudah melewati 07.55 WIB.", Toast.LENGTH_LONG).show()
            }
        }
        if (emp.deviceId.isNotBlank() && emp.deviceId != androidId()) { notice = "Akun ini terdaftar pada perangkat lain. Hubungi HR (${office.hrContact}) untuk memindahkan perangkat."; return@launch }
        busy = true
        try {
            if (emp.deviceId.isBlank()) { Repo.bindDevice(emp.uid, androidId()); screen = Screen.Home(emp.copy(deviceId = androidId())) }
            office = Repo.office()
            val loc = Geo.currentLocation(ctx)
            guard = SecurityGuard.check(ctx)
            if (!guard.ok) return@launch
            if (loc == null) { notice = "Lokasi belum tersedia. Pastikan GPS aktif lalu coba lagi."; return@launch }
            if (loc.hasAccuracy() && loc.accuracy > office.maxAccuracyM) {
                notice = "Akurasi GPS rendah (${loc.accuracy.roundToInt()} m). Pindah ke area terbuka lalu coba lagi."; return@launch
            }
            val dist = Geo.distanceM(loc.latitude, loc.longitude, office.lat, office.lng)
            if (dist > office.radiusM) {
                notice = "Anda berada ${dist.roundToInt()} m dari kantor. Absensi hanya bisa dalam radius ${office.radiusM.roundToInt()} m."; return@launch
            }
            pendingLoc = loc to dist
            capture = mode
        } catch (e: Exception) { notice = "Gagal mengambil lokasi: ${e.message}" } finally { busy = false }
    }

    fun onCaptured(mode: Mode, r: CaptureResult) = scope.launch {
        capture = null
        busy = true
        try {
            val u = Repo.user ?: return@launch
            if (mode == Mode.REGISTER) {
                val minPair = r.embeddings.flatMapIndexed { i, a -> r.embeddings.drop(i + 1).map { FaceEngine.cosine(a, it) } }.minOrNull() ?: 1f
                when {
                    r.startSimilarity < 0.5f || minPair < 0.7f -> notice = "Wajah tidak konsisten selama pengambilan. Ulangi pendaftaran wajah."
                    else -> {
                        SupabaseStorage.upload("master/${u.uid}.jpg", SupabaseStorage.toJpeg(r.photo))
                        val ktpPath = "identity/${u.uid}.jpg"
                        val ktpBytes = draft.ktpBytes ?: throw IllegalStateException("Foto KTP wajib diunggah.")
                        SupabaseStorage.uploadDocument(ktpPath, ktpBytes, "image/jpeg")
                        Repo.createEmployee(u.uid, mapOf(
                            "name" to toTitleCase(draft.name.trim()), "email" to (u.email ?: ""), "phone" to draft.phone.trim(),
                            "address" to draft.address.trim(), "birthDate" to (normBirth(draft.birth) ?: draft.birth.trim()),
                            "nik" to draft.nik.trim(), "birthPlace" to draft.birthPlace.trim(), "gender" to draft.gender.trim(),
                            "religion" to draft.religion.trim(), "ktpPhoto" to ktpPath, "ktpUploadedAt" to System.currentTimeMillis(),
                            "position" to "", "status" to "pending", "workStart" to "08:00", "workEnd" to "16:00",
                            "deviceId" to androidId(), "faceEmbedding" to r.embeddings.flatMap { it.toList() },
                            "masterPhoto" to "master/${u.uid}.jpg", "consentAt" to System.currentTimeMillis(),
                            "spoofScoreAtRegister" to r.spoofScore.toDouble()
                        ))
                        refresh()
                        notice = "Pendaftaran berhasil dikirim untuk diperiksa. Tunggu informasi selanjutnya melalui email atau nomor WhatsApp yang Anda daftarkan."
                    }
                }
                return@launch
            }
            val s = screen as? Screen.Home ?: return@launch
            val emp = s.emp
            val type = if (mode == Mode.CHECK_IN) "checkIn" else "checkOut"
            val (loc, dist) = pendingLoc ?: return@launch
            val best = r.embeddings.maxOf { e -> emp.face.maxOfOrNull { FaceEngine.cosine(e, it) } ?: -1f }
            val ym = LocalDate.now(Config.ZONE).toString()
            val tag = ym.replace("-", "")
            val fail: String? = when {
                r.spoofScore > office.spoofThreshold -> "Gambar wajah terdeteksi tidak asli (foto/layar). Gunakan wajah langsung dan cari tempat lebih terang. (skor ${"%.2f".format(r.spoofScore)}, ambang ${"%.2f".format(office.spoofThreshold)})"
                r.startSimilarity < 0.5f -> "Verifikasi wajah tidak konsisten. Ulangi dan jangan berganti orang di depan kamera."
                best < office.faceThreshold -> "Wajah tidak cocok dengan data terdaftar. Cari tempat lebih terang, lepas masker/kacamata/topi, lalu coba lagi. (kecocokan ${"%.2f".format(best)}, ambang ${"%.2f".format(office.faceThreshold)})"
                else -> null
            }
            if (fail != null) {
                // Percobaan yang ditolak hanya dicatat di Firestore. Jangan unggah foto
                // ke Supabase agar percobaan gagal tidak memenuhi kuota Storage.
                Repo.logAttempt(emp.uid, mapOf("type" to type, "reason" to fail, "faceScore" to best.toDouble(),
                    "spoofScore" to r.spoofScore.toDouble(), "distanceM" to dist, "photo" to null,
                    "storageUploaded" to false))
                notice = fail
                return@launch
            }
            val path = "attendance/${ym.take(7)}/${emp.uid}_${tag}_${if (mode == Mode.CHECK_IN) "in" else "out"}.jpg"
            SupabaseStorage.upload(path, SupabaseStorage.toJpeg(r.photo))
            val ts = Repo.submit(type, emp, mapOf(
                "lat" to loc.latitude, "lng" to loc.longitude, "accuracy" to loc.accuracy.toDouble(), "distanceM" to dist,
                "faceScore" to best.toDouble(), "spoofScore" to r.spoofScore.toDouble(), "photo" to path,
                "deviceId" to androidId()
            ))
            Reminders.markDone(ctx, type)
            loadHome(emp)
            notice = if (mode == Mode.CHECK_IN) {
                val late = Repo.lateMinutes(ts, emp.workStart)
                if (late > 0) "Absen masuk tercatat pukul ${Repo.fmt(ts)}.\n\nAnda terlambat $late menit. Kebijakan denda keterlambatan akan diinformasikan oleh HRD melalui diskusi."
                else "Absen masuk tercatat pukul ${Repo.fmt(ts)}. Tepat waktu. Terima kasih!"
            } else "Absen pulang tercatat pukul ${Repo.fmt(ts)}. Sampai jumpa!"
            notice = notice + "\n\n(uji: kecocokan ${"%.2f".format(best)}, spoof ${"%.2f".format(r.spoofScore)})"
        } catch (e: Exception) { notice = "Gagal menyimpan: ${e.message}" } finally { busy = false }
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
            Screen.Register -> RegisterForm(draft, { draft = it }, onNext = { capture = Mode.REGISTER }, onLogout = { signOut() })
            is Screen.Pending -> PendingScreen(emp = s.emp, contact = office.hrContact, busy = busy, onRefresh = { scope.launch { busy = true; refresh(); busy = false } }, onLogout = { signOut() })
            is Screen.Home -> HomeScreen(s.emp, today, history, absenceHistory, overtimeHistory, overtimeToday,
                onIn = { startAttendance(Mode.CHECK_IN, s.emp) }, onOut = { startAttendance(Mode.CHECK_OUT, s.emp) },
                onStartOvertime = { reason -> scope.launch {
                    busy = true
                    try { Repo.startOvertime(s.emp, reason); loadHome(s.emp); notice = "Lembur dimulai. Jangan lupa tekan Selesai Lembur setelah pekerjaan selesai." }
                    catch (e: Exception) { notice = "Gagal memulai lembur: ${e.message}" }
                    finally { busy = false }
                } },
                onFinishOvertime = { scope.launch {
                    busy = true
                    try { Repo.finishOvertime(s.emp.uid); loadHome(s.emp); notice = "Lembur selesai. Aktivitas telah tercatat dan HRD mendapat pemberitahuan." }
                    catch (e: Exception) { notice = "Gagal menyelesaikan lembur: ${e.message}" }
                    finally { busy = false }
                } },
                onRequest = { category, startDate, endDate, reason, requestedTime, photo -> scope.launch {
                    busy = true
                    try {
                        if (category == "Datang Terlambat") {
                            Repo.submitLatePermission(s.emp.uid, s.emp, startDate, reason, requestedTime ?: "08:31")
                            notice = "Pengajuan datang terlambat berhasil dikirim dan menunggu pemeriksaan HRD."
                        } else {
                            val photoPath = photo?.let {
                                val path = "absences/${LocalDate.now(Config.ZONE).toString().take(7)}/${s.emp.uid}_${System.currentTimeMillis()}.jpg"
                                SupabaseStorage.uploadDocument(path, it, "image/jpeg"); path
                            }
                            Repo.submitAbsence(s.emp.uid, s.emp, startDate, endDate, reason, category, photoPath)
                            notice = "Pengajuan $category berhasil dikirim dan menunggu pemeriksaan HRD."
                        }
                        loadHome(s.emp)
                    } catch (e: Exception) { notice = "Pengajuan gagal dikirim: ${e.message}" }
                    finally { busy = false }
                } }, onLogout = { signOut() })
        }
        if (busy) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    }
    notice?.let { AlertDialog(onDismissRequest = { notice = null }, confirmButton = { TextButton({ notice = null }) { Text("OK") } }, text = { Text(it) }) }
}

/** Terima 17-08-1990, 17/08/1990, atau 1990-08-17; kembalikan yyyy-MM-dd atau null. */
private fun normBirth(s: String): String? {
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

/** Format input tanggal lahir menjadi DD/MM/YYYY sambil mengetik (auto sisip /). */
private fun formatBirthInput(raw: String): String {
    val digits = raw.filter { it.isDigit() }.take(8)
    return buildString {
        digits.forEachIndexed { i, c ->
            if (i == 2 || i == 4) append('/')
            append(c)
        }
    }
}

private data class Draft(
    val name: String = "", val phone: String = "", val address: String = "", val birth: String = "",
    val nik: String = "", val birthPlace: String = "", val gender: String = "",
    val religion: String = "",
    val ktpBytes: ByteArray? = null, val ktpFileName: String = "", val consent: Boolean = false
)

private val Navy = androidx.compose.ui.graphics.Color(0xFF102A43)
private val Ink = androidx.compose.ui.graphics.Color(0xFF243B53)
private val Muted = androidx.compose.ui.graphics.Color(0xFF627D98)
private val Teal = androidx.compose.ui.graphics.Color(0xFF168C83)
private val TealPale = androidx.compose.ui.graphics.Color(0xFFE7F5F2)
private val Warm = androidx.compose.ui.graphics.Color(0xFFF7F5F0)
private val Line = androidx.compose.ui.graphics.Color(0xFFE3E8EE)
private val AmberPale = androidx.compose.ui.graphics.Color(0xFFFFF4D6)

@Composable
private fun BrandHeader(subtitle: String = "ABSENSI KARYAWAN") {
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
private fun PageShell(content: @Composable ColumnScope.() -> Unit) {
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
private fun PendingScreen(emp: Employee, contact: String, busy: Boolean, onRefresh: () -> Unit, onLogout: () -> Unit) {
    PageShell {
        BrandHeader()
        Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(13.dp)) {
                Surface(color = AmberPale, shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp)) { Text("MENUNGGU PERSETUJUAN", Modifier.padding(horizontal = 12.dp, vertical = 7.dp), color = androidx.compose.ui.graphics.Color(0xFF9A6700), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold) }
                Text("Pendaftaran diterima", color = Navy, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("Terima kasih, ${toTitleCase(emp.name)}. Data dan pendaftaran wajah Anda sudah dikirim ke HR.", color = Muted)
                HorizontalDivider(color = Line)
                Text("Apa selanjutnya?", color = Navy, fontWeight = FontWeight.Bold)
                Text("HR akan memeriksa pengajuan, menentukan jabatan, lalu mengaktifkan akun. Setelah aktif, menu absensi harian akan terbuka.", color = Muted)
                Text("Kontak HR: $contact", color = Ink, fontWeight = FontWeight.Medium)
                Button(onClick = onRefresh, enabled = !busy, modifier = Modifier.fillMaxWidth().height(50.dp), colors = ButtonDefaults.buttonColors(containerColor = Teal), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) { Text(if (busy) "Memeriksa..." else "Periksa status pendaftaran") }
                OutlinedButton(onClick = onLogout, modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) { Text("Keluar", color = Navy) }
            }
        }
    }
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

/** Kapitalisasi setiap kata: "mira setiawan" -> "Mira Setiawan". */
private fun toTitleCase(s: String): String =
    s.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        .joinToString(" ") { w -> w.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() } }

private val KTP_NEXT_LABELS = listOf(
    "NIK", "Nama", "Tempat/Tgl", "Tempat/Tanggal", "Jenis Kelamin", "Gol", "Alamat",
    "RT/RW", "RT/RW", "Kel/Desa", "Kelurahan", "Kecamatan", "Agama", "Status",
    "Pekerjaan", "Kewarganegaraan", "Berlaku", "Provinsi", "Kabupaten", "Kota"
)

/** Potong nilai jika OCR menempel label berikutnya di baris yang sama. */
private fun cutAtNextLabel(value: String): String {
    var v = value.trim().trimStart(':', '-', '.', ' ')
    for (lab in KTP_NEXT_LABELS) {
        val m = Regex("(?i)\\s+${Regex.escape(lab)}\\b.*$").find(v)
        if (m != null && m.range.first > 0) v = v.substring(0, m.range.first).trim()
    }
    return v.trim().trimEnd(':', '-', ' ')
}

/**
 * Ambil nilai setelah label KTP. Mencari di seluruh teks (bukan hanya awal baris)
 * agar tahan terhadap OCR yang memecah baris atau menggeser posisi.
 */
private fun ktpValue(text: String, labels: List<String>): String {
    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    val lines = normalized.lines().map { it.trim() }.filter { it.isNotBlank() }
    for (label in labels) {
        val esc = Regex.escape(label)
        // 1) Label di awal baris: "Nama : MIRA SETIAWAN"
        val startLine = Regex("(?i)^$esc\\s*[:\\-.]?\\s*(.+)$")
        for (line in lines) {
            val m = startLine.find(line)
            if (m != null) {
                val v = cutAtNextLabel(m.groupValues[1])
                if (v.isNotBlank()) return v
            }
        }
        // 2) Label di tengah baris (kolom ganda): "... Jenis Kelamin : PEREMPUAN Gol. Darah : B"
        val midLine = Regex("(?i)(?:^|\\s)$esc\\s*[:\\-.]\\s*([^\\n]+)")
        for (line in lines) {
            val m = midLine.find(line)
            if (m != null) {
                val v = cutAtNextLabel(m.groupValues[1])
                if (v.isNotBlank()) return v
            }
        }
        // 3) Label di satu baris, nilai di baris berikutnya
        for (i in lines.indices) {
            if (Regex("(?i)^$esc\\s*[:\\-.]?\\s*$").matches(lines[i]) && i + 1 < lines.size) {
                val v = cutAtNextLabel(lines[i + 1])
                if (v.isNotBlank() && !KTP_NEXT_LABELS.any { lab -> Regex("(?i)^${Regex.escape(lab)}\\b").containsMatchIn(v) })
                    return v
            }
        }
    }
    return ""
}

/** Provinsi sering ada di header KTP, bukan di label "Provinsi :". */
private fun ktpProvinceHeader(text: String): String {
    val lines = text.replace("\r\n", "\n").lines().map { it.trim() }.filter { it.isNotBlank() }
    for (line in lines.take(6)) {
        val m = Regex("(?i)^PROVINSI\\s+(.+)$").find(line)
        if (m != null) return m.groupValues[1].trim()
    }
    return ""
}

/** Kota/kabupaten di header (baris setelah PROVINSI), atau label Kabupaten/Kota. */
private fun ktpCityHeader(text: String, province: String): String {
    val lines = text.replace("\r\n", "\n").lines().map { it.trim() }.filter { it.isNotBlank() }
    for (i in lines.indices.take(6)) {
        if (Regex("(?i)^PROVINSI\\b").containsMatchIn(lines[i]) && i + 1 < lines.size) {
            val next = lines[i + 1]
            if (!Regex("(?i)^(NIK|Nama|PROVINSI)\\b").containsMatchIn(next) && next.length in 3..40)
                return next
        }
    }
    return ktpValue(text, listOf("Kabupaten/Kota", "Kabupaten", "Kota")).ifBlank {
        // kadang hanya nama kota tanpa label di header
        if (province.isNotBlank()) {
            lines.firstOrNull { it.equals(province, ignoreCase = true).not() &&
                Regex("(?i)^(JAKARTA|BANDUNG|SURABAYA|MEDAN|SEMARANG|MAKASSAR|DEPOK|TANGGERANG|BEKASI|BOGOR)\\b").containsMatchIn(it) }
                ?: ""
        } else ""
    }
}

private fun parseKtpText(text: String, d: Draft): Draft {
    val clean = text.replace('\u00A0', ' ')
    val nik = Regex("(?<!\\d)(\\d{16})(?!\\d)").find(clean)?.groupValues?.get(1) ?: d.nik
    val tempatTgl = ktpValue(clean, listOf("Tempat/Tgl Lahir", "Tempat/Tanggal Lahir", "Tempat / Tgl Lahir"))
    val b = tempatTgl.split(",", limit = 2)
    val alamat = ktpValue(clean, listOf("Alamat"))
    val rtRw = ktpValue(clean, listOf("RT/RW", "RT / RW"))
    val village = ktpValue(clean, listOf("Kel/Desa", "Kelurahan/Desa", "Kelurahan", "Desa"))
    val district = ktpValue(clean, listOf("Kecamatan"))
    val province = ktpValue(clean, listOf("Provinsi")).ifBlank { ktpProvinceHeader(clean) }
    val city = ktpCityHeader(clean, province)
    val addressCombined = listOf(
        alamat.ifBlank { null },
        rtRw.takeIf { it.isNotBlank() }?.let { "RT/RW $it" },
        village.ifBlank { null },
        district.ifBlank { null },
        listOf(city, province).filter { it.isNotBlank() }.joinToString(", ").ifBlank { null }
    ).filterNotNull().joinToString("\n").ifBlank { d.address }
    val birthRaw = b.getOrNull(1)?.trim()?.replace("-", "/")?.replace(".", "/")?.replace(" ", "/") ?: ""
    val birthDigits = birthRaw.filter { it.isDigit() }
    val birthFmt = formatBirthInput(birthDigits).ifBlank {
        // fallback pola DD-MM-YYYY atau DD/MM/YYYY di seluruh teks dekat "Lahir"
        Regex("(?i)(?:Lahir|Lahir\\s*:)\\s*[^\\n,]*,\\s*(\\d{1,2})[./-](\\d{1,2})[./-](\\d{4})")
            .find(clean)?.destructured?.let { (dd, mm, yyyy) ->
                "%02d/%02d/%04d".format(dd.toInt(), mm.toInt(), yyyy.toInt())
            } ?: d.birth
    }
    val rawName = ktpValue(clean, listOf("Nama Lengkap", "Nama"))
    // Jangan pakai nama akun Google: hanya isi nama jika OCR berhasil membaca dari KTP
    val nameFromKtp = if (rawName.isNotBlank()) toTitleCase(rawName) else d.name
    val genderRaw = ktpValue(clean, listOf("Jenis Kelamin"))
    val gender = when {
        genderRaw.contains("P", ignoreCase = true) && !genderRaw.contains("Laki", ignoreCase = true) ->
            if (genderRaw.uppercase().contains("PEREMPUAN")) "PEREMPUAN" else genderRaw
        genderRaw.contains("Laki", ignoreCase = true) -> "LAKI-LAKI"
        else -> genderRaw.ifBlank { d.gender }
    }
    return d.copy(
        nik = nik,
        name = nameFromKtp,
        birthPlace = b.getOrNull(0)?.trim().orEmpty().ifBlank { d.birthPlace }.let { if (it.isNotBlank()) toTitleCase(it) else it },
        birth = birthFmt.ifBlank { d.birth },
        gender = gender.ifBlank { d.gender },
        address = addressCombined,
        religion = ktpValue(clean, listOf("Agama")).ifBlank { d.religion }
    )
}

@Composable
private fun RegisterForm(d: Draft, set: (Draft) -> Unit, onNext: () -> Unit, onLogout: () -> Unit) {
    val ctx = LocalContext.current
    var ocrBusy by remember { mutableStateOf(false) }
    var ktpStatus by remember { mutableStateOf(if (d.ktpBytes != null) "Foto KTP siap diperiksa" else "Belum ada foto KTP") }
    var showConsentDialog by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            ocrBusy = true
            kotlinx.coroutines.MainScope().launch {
                try {
                    val bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                        ?: throw IllegalStateException("Foto tidak dapat dibuka.")
                    val scale = minOf(1f, 1800f / maxOf(bmp.width, bmp.height))
                    val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
                    val out = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, 88, out)
                    val bytes = out.toByteArray()
                    val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                    val result = recognizer.process(InputImage.fromBitmap(scaled, 0)).await()
                    set(parseKtpText(result.text, d).copy(ktpBytes = bytes, ktpFileName = "ktp.jpg"))
                    ktpStatus = if (result.text.isBlank()) "Foto tersimpan, teks belum terbaca. Isi data secara manual." else "OCR selesai. Periksa dan koreksi data jika diperlukan."
                    recognizer.close()
                } catch (e: Exception) { ktpStatus = "Gagal membaca KTP: ${e.message}" }
                finally { ocrBusy = false }
            }
        }
    }
    val missing = buildList {
        if (d.name.isBlank()) add("nama lengkap")
        if (d.phone.isBlank()) add("no. HP / WhatsApp")
        if (d.address.isBlank()) add("alamat")
        if (normBirth(d.birth) == null) add("tanggal lahir")
        if (d.nik.filter(Char::isDigit).length != 16) add("NIK 16 digit")
        if (d.ktpBytes == null) add("foto KTP")
    }
    fun openBirthPicker() {
        val parts = d.birth.split("/")
        val cal = java.util.Calendar.getInstance()
        val y = parts.getOrNull(2)?.toIntOrNull() ?: 1995
        val m = (parts.getOrNull(1)?.toIntOrNull() ?: 1) - 1
        val day = parts.getOrNull(0)?.toIntOrNull() ?: 1
        DatePickerDialog(ctx, { _, year, month, dayOfMonth ->
            set(d.copy(birth = "%02d/%02d/%04d".format(dayOfMonth, month + 1, year)))
        }, y, m, day).show()
    }
    if (showConsentDialog) {
        AlertDialog(
            onDismissRequest = { showConsentDialog = false },
            title = { Text("Persetujuan Penggunaan Data Wajah", fontWeight = FontWeight.Bold, color = Navy) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "PERJANJIAN PERSETUJUAN PEMROSESAN DATA BIOMETRIK (WAJAH)\n\n" +
                        "Dengan menekan tombol \"Saya Setuju & Lanjutkan\", Anda menyatakan telah membaca, memahami, dan menyetujui ketentuan berikut:\n\n" +
                        "1. Tujuan pemrosesan. Data wajah (termasuk foto dan template biometrik) yang Anda daftarkan semata-mata digunakan untuk keperluan administrasi data karyawan dan sistem absensi kehadiran di lingkungan perusahaan. Penggunaan di luar tujuan tersebut tidak diizinkan.\n\n" +
                        "2. Larangan penyalahgunaan. Perusahaan berkomitmen tidak menjual, menyewakan, membagikan, atau memanfaatkan data wajah Anda untuk keperluan di luar administrasi kepegawaian dan absensi, kecuali diwajibkan oleh peraturan perundang-undangan yang berlaku.\n\n" +
                        "3. Penyimpanan dan keamanan. Data disimpan pada infrastruktur yang dikelola perusahaan dengan pengendalian akses yang wajar. Anda bertanggung jawab menjaga kerahasiaan akun yang digunakan untuk pendaftaran.\n\n" +
                        "4. Penghapusan data. Apabila pendaftaran ditolak oleh pihak berwenang di perusahaan, atau hubungan kerja Anda berakhir / Anda tidak lagi bekerja di perusahaan, data wajah dan template biometrik terkait akan dihapus atau dinonaktifkan dari sistem absensi sesuai kebijakan internal dan ketentuan hukum yang berlaku.\n\n" +
                        "5. Kesukarelaan dan hak. Pemberian data bersifat sukarela untuk keperluan pendaftaran. Dengan menyetujui, Anda memberikan izin yang sah kepada perusahaan untuk memproses data tersebut sesuai tujuan di atas. Jika Anda tidak setuju, jangan lanjutkan proses pendaftaran wajah.\n\n" +
                        "Persetujuan ini merupakan bagian dari proses pendaftaran karyawan dan berlaku sejak Anda menekan tombol persetujuan di bawah.",
                        color = Ink,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        set(d.copy(consent = true))
                        showConsentDialog = false
                        onNext()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Teal),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp)
                ) { Text("Saya Setuju & Lanjutkan", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                OutlinedButton(onClick = { showConsentDialog = false }, shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp)) {
                    Text("Batal")
                }
            }
        )
    }
    PageShell {
        BrandHeader()
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("Pendaftaran karyawan", color = Navy, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("Unggah KTP untuk membantu mengisi formulir secara otomatis. Periksa dan koreksi data sebelum melanjutkan.", color = Muted)
        }
        Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("FOTO KTP", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                OutlinedButton(onClick = { picker.launch("image/*") }, enabled = !ocrBusy, modifier = Modifier.fillMaxWidth()) {
                    Text(if (ocrBusy) "Membaca teks KTP..." else if (d.ktpBytes == null) "Pilih foto KTP" else "Ganti foto KTP")
                }
                Text(ktpStatus, color = Muted, style = MaterialTheme.typography.bodySmall)
                Divider()
                Text("DATA IDENTITAS", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                Text("Akun Google: ${Repo.user?.email ?: ""}", color = Muted, style = MaterialTheme.typography.labelMedium)
                @Composable fun field(value: String, label: String, update: (String) -> Draft) {
                    OutlinedTextField(value, { set(update(it)) }, label = { Text(label) }, modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp), singleLine = true)
                }
                field(d.nik, "NIK (16 digit)") { d.copy(nik = it) }
                OutlinedTextField(
                    value = d.name,
                    onValueChange = { set(d.copy(name = it)) },
                    label = { Text("Nama lengkap") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                    singleLine = true,
                    supportingText = { Text("Huruf kapital otomatis saat disimpan", color = Muted) }
                )
                field(d.birthPlace, "Tempat lahir") { d.copy(birthPlace = it) }
                OutlinedTextField(
                    value = d.birth,
                    onValueChange = { set(d.copy(birth = formatBirthInput(it))) },
                    label = { Text("Tanggal lahir (DD/MM/YYYY)") },
                    placeholder = { Text("31/12/1990") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                    singleLine = true,
                    trailingIcon = {
                        TextButton(onClick = { openBirthPicker() }) { Text("Kalender") }
                    }
                )
                field(d.gender, "Jenis kelamin") { d.copy(gender = it) }
                field(d.phone, "Nomor telepon / WhatsApp aktif") { d.copy(phone = it) }
                OutlinedTextField(
                    value = d.address,
                    onValueChange = { set(d.copy(address = it)) },
                    label = { Text("Alamat (5 baris: jalan, RT/RW, kelurahan, kecamatan, kab/kota & provinsi)") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                    minLines = 5,
                    maxLines = 6
                )
                field(d.religion, "Agama") { d.copy(religion = it) }
                Surface(color = androidx.compose.ui.graphics.Color(0xFFF1F5F8), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) {
                    Column(Modifier.fillMaxWidth().padding(13.dp)) {
                        Text("JABATAN", color = Muted, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                        Text("Ditentukan oleh HR", color = Navy, fontWeight = FontWeight.SemiBold)
                    }
                }
                if (missing.isNotEmpty()) Text("Lengkapi: ${missing.joinToString(", ")}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Button(
                    onClick = { showConsentDialog = true },
                    enabled = missing.isEmpty() && !ocrBusy,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Teal),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
                ) { Text("Lanjut ke pendaftaran wajah", fontWeight = FontWeight.Bold) }
                OutlinedButton(onLogout, modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) { Text("Keluar") }
            }
        }
    }
}

@Composable
private fun HomeScreen(
    emp: Employee, today: com.google.firebase.firestore.DocumentSnapshot?, history: List<DayRecord>,
    absences: List<AbsenceRecord>, overtimes: List<OvertimeRecord>, overtimeToday: com.google.firebase.firestore.DocumentSnapshot?,
    onIn: () -> Unit, onOut: () -> Unit, onStartOvertime: (String) -> Unit, onFinishOvertime: () -> Unit,
    onRequest: (String, String, String, String, String?, ByteArray?) -> Unit, onLogout: () -> Unit
) {
    val ctx = LocalContext.current
    var rIn by remember { mutableStateOf(Reminders.remindIn(ctx)) }
    var rOut by remember { mutableStateOf(Reminders.remindOut(ctx)) }
    var showAbsence by remember { mutableStateOf(false) }
    var showOvertime by remember { mutableStateOf(false) }
    var overtimeReason by remember { mutableStateOf("") }
    val inTs = today?.getTimestamp("checkIn.ts")
    val outTs = today?.getTimestamp("checkOut.ts")
    val nextLabel = when { inTs == null -> "ABSEN SEKARANG · MASUK"; outTs == null -> "ABSEN SEKARANG · PULANG"; else -> "ABSENSI HARI INI SELESAI" }
    PageShell {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            BrandHeader("RUANG KARYAWAN")
            TextButton(onClick = onLogout) { Text("Keluar", color = Muted) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Selamat datang, ${toTitleCase(emp.name)}", color = Navy, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("${emp.position}  ·  ${emp.workStart}–${emp.workEnd} WIB", color = Muted)
        }
        Card(colors = CardDefaults.cardColors(containerColor = Navy), shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp)) {
            Column(Modifier.fillMaxWidth().padding(19.dp), verticalArrangement = Arrangement.spacedBy(13.dp)) {
                Text("KEHADIRAN HARI INI", color = androidx.compose.ui.graphics.Color(0xFFB7DAD5), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                Text(if (inTs == null) "Belum absen masuk" else if (outTs == null) "Anda sudah masuk" else "Hari kerja selesai", color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AttendanceTime("MASUK", inTs?.let { Repo.fmt(it) } ?: "—", Modifier.weight(1f))
                    AttendanceTime("PULANG", outTs?.let { Repo.fmt(it) } ?: "—", Modifier.weight(1f))
                }
                if (inTs != null) { val l = Repo.lateMinutes(inTs, emp.workStart); if (l > 0) Text("Terlambat $l menit", color = androidx.compose.ui.graphics.Color(0xFFFFD7A0)) }
                Button({ if (inTs == null) onIn() else onOut() }, enabled = outTs == null, modifier = Modifier.fillMaxWidth().height(52.dp), colors = ButtonDefaults.buttonColors(containerColor = Teal, disabledContainerColor = androidx.compose.ui.graphics.Color(0xFF627D98)), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) { Text(nextLabel, fontWeight = FontWeight.Bold) }
                Text("Verifikasi lokasi dan wajah dilakukan sebelum absensi disimpan.", color = androidx.compose.ui.graphics.Color(0xFFD9E2EC), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { showAbsence = true }, modifier = Modifier.fillMaxWidth().height(48.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Teal),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Teal)) {
                    Text("PENGAJUAN IZIN", fontWeight = FontWeight.Bold)
                }
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color(0xFFFFF7E8)), shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, androidx.compose.ui.graphics.Color(0xFFE9C46A))) {
            Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("LEMBUR", color = androidx.compose.ui.graphics.Color(0xFF8A5A00), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                val otStatus = overtimeToday?.getString("status") ?: "none"
                Text(when (otStatus) { "active" -> "Lembur sedang berlangsung"; "completed" -> "Lembur selesai · tercatat untuk HRD"; else -> "Belum ada aktivitas lembur hari ini" }, color = Navy, fontWeight = FontWeight.SemiBold)
                if (otStatus == "active") {
                    val started = overtimeToday?.getTimestamp("startAt")?.let { Repo.fmt(it) } ?: "Menunggu waktu server"
                    Text("Mulai: $started WIB", color = Muted, style = MaterialTheme.typography.bodySmall)
                    Button(onClick = onFinishOvertime, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = androidx.compose.ui.graphics.Color(0xFFB45309))) { Text("SELESAI LEMBUR") }
                } else if (otStatus != "active" && otStatus != "completed") {
                    Button(onClick = { showOvertime = true }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = androidx.compose.ui.graphics.Color(0xFFB45309))) { Text("MULAI LEMBUR") }
                }
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
            Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("PENGINGAT HARIAN", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                Text("Jangan lewatkan jadwal absensi", color = Navy, fontWeight = FontWeight.Bold)
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(rIn, { rIn = it; Reminders.setRemindIn(ctx, it) }, colors = CheckboxDefaults.colors(checkedColor = Teal)); Text("Ingatkan pukul ${emp.workStart} jika belum absen masuk", color = Ink, style = MaterialTheme.typography.bodySmall) }
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(rOut, { rOut = it; Reminders.setRemindOut(ctx, it) }, colors = CheckboxDefaults.colors(checkedColor = Teal)); Text("Ingatkan pukul ${emp.workEnd} jika belum absen pulang", color = Ink, style = MaterialTheme.typography.bodySmall) }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Riwayat kehadiran", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (history.isEmpty()) Text("Belum ada riwayat kehadiran.", color = Muted)
            history.forEach { day ->
                Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), shape = androidx.compose.foundation.shape.RoundedCornerShape(13.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) { Text(day.date, color = Navy, fontWeight = FontWeight.SemiBold); if (day.lateMinutes > 0) Text("Terlambat ${day.lateMinutes} menit", color = androidx.compose.ui.graphics.Color(0xFF9E3A38), style = MaterialTheme.typography.bodySmall) }
                        Text("${day.inTime ?: "—"}  →  ${day.outTime ?: "—"}", color = Ink, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Riwayat tidak masuk", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (absences.isEmpty()) Text("Belum ada pengajuan tidak masuk.", color = Muted)
            absences.forEach { a ->
                Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
                    Column(Modifier.fillMaxWidth().padding(13.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(if (a.endDate.isNotBlank() && a.endDate != a.date) "${a.date} sampai ${a.endDate}" else a.date, color = Navy, fontWeight = FontWeight.SemiBold)
                            Text(a.status.uppercase(), color = if (a.status == "approved") Teal else if (a.status == "rejected") androidx.compose.ui.graphics.Color(0xFFB42318) else Muted, fontWeight = FontWeight.Bold)
                        }
                        Text(a.reason, color = Ink, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Riwayat lembur", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (overtimes.isEmpty()) Text("Belum ada riwayat lembur.", color = Muted)
            overtimes.forEach { o ->
                Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
                    Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text(o.date, color = Navy, fontWeight = FontWeight.SemiBold); Text(o.status.uppercase(), color = if (o.status == "approved") Teal else if (o.status == "rejected") androidx.compose.ui.graphics.Color(0xFFB42318) else Muted, fontWeight = FontWeight.Bold) }
                        Text("${o.startTime ?: "—"} → ${o.endTime ?: "berlangsung"} WIB", color = Ink, style = MaterialTheme.typography.bodySmall)
                        if (o.durationMinutes > 0) Text("Durasi ${o.durationMinutes / 60} jam ${o.durationMinutes % 60} menit", color = Muted, style = MaterialTheme.typography.bodySmall)
                        Text(o.reason, color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        Text("Belgindo Attend · Data kehadiran tersinkron", color = Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
    if (showOvertime) AlertDialog(
        onDismissRequest = { showOvertime = false },
        title = { Text("Mulai Lembur") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { Text("Tuliskan alasan atau pekerjaan lembur."); OutlinedTextField(value = overtimeReason, onValueChange = { overtimeReason = it }, label = { Text("Alasan lembur") }, minLines = 3, modifier = Modifier.fillMaxWidth()) } },
        confirmButton = { TextButton(onClick = { val r = overtimeReason.trim(); if (r.isNotEmpty()) { showOvertime = false; overtimeReason = ""; onStartOvertime(r) } }) { Text("Mulai") } },
        dismissButton = { TextButton(onClick = { showOvertime = false }) { Text("Batal") } }
    )
    if (showAbsence) UnifiedRequestDialog(emp, onDismiss = { showAbsence = false }, onSubmit = { category, startDate, endDate, reason, time, photo ->
        showAbsence = false; onRequest(category, startDate, endDate, reason, time, photo)
    })
}

@Composable
private fun UnifiedRequestDialog(
    emp: Employee, onDismiss: () -> Unit,
    onSubmit: (String, String, String, String, String?, ByteArray?) -> Unit
) {
    val ctx = LocalContext.current
    val categories = listOf("Datang Terlambat", "Tidak Masuk", "Cuti")
    var category by remember { mutableStateOf(categories[0]) }
    var expanded by remember { mutableStateOf(false) }
    var reason by remember { mutableStateOf("") }
    var startDate by remember { mutableStateOf(LocalDate.now(Config.ZONE).toString()) }
    var endDate by remember { mutableStateOf(LocalDate.now(Config.ZONE).toString()) }
    var requestedTime by remember { mutableStateOf("08:31") }
    var photo by remember { mutableStateOf<ByteArray?>(null) }
    var photoLabel by remember { mutableStateOf("Foto belum dipilih (opsional)") }
    fun chooseDate(initial: String, update: (String) -> Unit) {
        val d = try { LocalDate.parse(initial) } catch (_: Exception) { LocalDate.now(Config.ZONE) }
        DatePickerDialog(ctx, { _, y, m, day -> update(LocalDate.of(y, m + 1, day).toString()) }, d.year, d.monthValue - 1, d.dayOfMonth).show()
    }
    val maxPhotoBytes = 2 * 1024 * 1024
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) try {
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                val raw = input.readBytes()
                if (raw.size <= maxPhotoBytes) {
                    val bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size)
                    if (bitmap != null) {
                        val out = ByteArrayOutputStream()
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                        val compressed = out.toByteArray()
                        if (compressed.size <= maxPhotoBytes) {
                            photo = compressed
                            photoLabel = "Foto terpilih (${compressed.size / 1024} KB)"
                        } else {
                            photo = null
                            photoLabel = "Setelah kompresi masih > 2 MB. Pilih foto lebih kecil."
                        }
                    } else photoLabel = "File gambar tidak dapat dibaca"
                } else photoLabel = "Ukuran foto maksimal 2 MB"
            }
        } catch (_: Exception) { photoLabel = "Gagal membaca foto" }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bmp ->
        if (bmp != null) {
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
            val compressed = out.toByteArray()
            if (compressed.size <= maxPhotoBytes) {
                photo = compressed
                photoLabel = "Foto dari kamera (${compressed.size / 1024} KB)"
            } else {
                photo = null
                photoLabel = "Foto kamera terlalu besar (maks. 2 MB). Coba lagi."
            }
        }
    }
    val isLate = category == "Datang Terlambat"
    val validTime = try { val t = LocalTime.parse(requestedTime); t.isAfter(LocalTime.of(0, 0)) } catch (_: Exception) { false }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Pengajuan Izin") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = toTitleCase(emp.name), onValueChange = {}, readOnly = true, label = { Text("Nama karyawan") }, modifier = Modifier.fillMaxWidth())
            Box {
                OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) { Text("Jenis pengajuan: $category") }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    categories.forEach { item -> DropdownMenuItem(text = { Text(item) }, onClick = { category = item; expanded = false; photo = null; photoLabel = "Foto belum dipilih (opsional)"; if (item == "Cuti") reason = "Ambil cuti" else if (reason == "Ambil cuti") reason = "" }) }
                }
            }
            OutlinedTextField(value = startDate, onValueChange = {}, readOnly = true, label = { Text(if (isLate) "Tanggal kedatangan" else "Tanggal mulai") }, modifier = Modifier.fillMaxWidth(), trailingIcon = { TextButton({ chooseDate(startDate) { startDate = it; endDate = it } }) { Text("Kalender") } })
            if (!isLate) OutlinedTextField(value = endDate, onValueChange = {}, readOnly = true, label = { Text("Tanggal sampai") }, modifier = Modifier.fillMaxWidth(), trailingIcon = { TextButton({ chooseDate(endDate) { endDate = it } }) { Text("Kalender") } })
            if (isLate) OutlinedTextField(value = requestedTime, onValueChange = { v -> requestedTime = v.filter { it.isDigit() || it == ':' }.take(5) }, label = { Text("Jam kedatangan (HH:MM)") }, placeholder = { Text("08:31") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = reason, onValueChange = { reason = it }, label = { Text(if (category == "Cuti") "Alasan cuti" else "Alasan") }, minLines = 2, modifier = Modifier.fillMaxWidth())
            Text("Foto pendukung dokumen (opsional, maks. 2 MB)", color = Muted, style = MaterialTheme.typography.bodySmall)
            Text(photoLabel, color = Muted, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ picker.launch("image/*") }) { Text("Galeri") }
                OutlinedButton({ camera.launch(null) }) { Text("Kamera") }
                if (photo != null) TextButton({ photo = null; photoLabel = "Foto belum dipilih (opsional)" }) { Text("Hapus") }
            }
        } },
        confirmButton = { TextButton(enabled = reason.isNotBlank() && startDate <= endDate && (!isLate || validTime), onClick = { onSubmit(category, startDate, endDate, reason.trim(), if (isLate) requestedTime else null, photo) }) { Text("Kirim") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } })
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
