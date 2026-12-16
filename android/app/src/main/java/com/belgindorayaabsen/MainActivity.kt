package com.belgindorayaabsen

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.net.Uri
import android.app.DatePickerDialog
import android.graphics.Bitmap
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.time.LocalDate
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
    var permissionHistory by remember { mutableStateOf<List<Map<String, Any?>>>(emptyList()) }
    var latePermission by remember { mutableStateOf<com.google.firebase.firestore.DocumentSnapshot?>(null) }
    var pendingLoc by remember { mutableStateOf<Pair<android.location.Location, Double>?>(null) }
    var draft by remember { mutableStateOf(Draft(name = Repo.user?.displayName ?: "")) }

    suspend fun loadHome(emp: Employee) {
        try {
            today = Repo.today(emp.uid)
            Reminders.syncFromServer(ctx, today?.get("checkIn") != null, today?.get("checkOut") != null)
            history = Repo.history(emp.uid, emp)
            permissionHistory = Repo.permissionHistory(emp.uid)
            latePermission = Repo.latePermission(emp.uid)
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
            val blocked = minute in (8 * 60 + 6)..(8 * 60 + 30)
            if (blocked) { notice = "Absensi wajah sementara ditutup pukul 08.06–08.30. Gunakan formulir Izin Terlambat Masuk dan tunggu persetujuan HRD."; return@launch }
            if (minute >= 8 * 60 + 31) {
                val permission = Repo.latePermission(emp.uid)
                val expected = permission?.getString("expectedTime")
                val approved = permission?.getString("status") == "approved"
                if (!approved || expected == null || now < LocalTime.parse(expected)) {
                    notice = "Absensi setelah 08.31 hanya tersedia bagi karyawan dengan izin terlambat yang telah disetujui HRD dan waktu kedatangan yang telah tercapai."
                    return@launch
                }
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
                        Repo.createEmployee(u.uid, mapOf(
                            "name" to draft.name.trim(), "email" to (u.email ?: ""), "phone" to draft.phone.trim(),
                            "address" to draft.address.trim(), "birthDate" to (normBirth(draft.birth) ?: draft.birth.trim()),
                            "position" to "", "status" to "pending", "workStart" to "08:00", "workEnd" to "16:00",
                            "deviceId" to androidId(), "faceEmbedding" to r.embeddings.flatMap { it.toList() },
                            "masterPhoto" to "master/${u.uid}.jpg", "consentAt" to System.currentTimeMillis(),
                            "spoofScoreAtRegister" to r.spoofScore.toDouble()
                        ))
                        refresh()
                        notice = "Pendaftaran wajah tersimpan. (skor spoof ${"%.2f".format(r.spoofScore)})"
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
                try {
                    Repo.logAttempt(emp.uid, mapOf("type" to type, "reason" to fail, "faceScore" to best.toDouble(),
                        "spoofScore" to r.spoofScore.toDouble(), "distanceM" to dist, "photo" to ""))
                } catch (_: Exception) { }
                notice = fail
                return@launch
            }
            val path = "attendance/${ym.take(7)}/${emp.uid}_${tag}_${if (mode == Mode.CHECK_IN) "in" else "out"}.jpg"
            SupabaseStorage.upload(path, SupabaseStorage.toJpeg(r.photo))
            val ts = Repo.submit(type, emp, mapOf(
                "lat" to loc.latitude, "lng" to loc.longitude, "accuracy" to loc.accuracy.toDouble(), "distanceM" to dist,
                "faceScore" to best.toDouble(), "spoofScore" to r.spoofScore.toDouble(), "photo" to path,
                "deviceId" to androidId()
            ) + if (mode == Mode.CHECK_IN && LocalTime.now(Config.ZONE).let { it.hour * 60 + it.minute >= 8 * 60 + 31 }) {
                mapOf("latePermissionId" to "${emp.uid}_${LocalDate.now(Config.ZONE).toString().replace("-", "")}")
            } else emptyMap())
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
            is Screen.Home -> HomeScreen(s.emp, today, history, permissionHistory, latePermission,
                onIn = { startAttendance(Mode.CHECK_IN, s.emp) }, onOut = { startAttendance(Mode.CHECK_OUT, s.emp) },
                onRefresh = { scope.launch { loadHome(s.emp) } },
                onLogout = { signOut() })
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

private data class Draft(val name: String = "", val phone: String = "", val address: String = "", val birth: String = "", val consent: Boolean = false)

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
            Text("hadiranku", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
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
        Text("Hadiranku · Absensi Karyawan", color = Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.CenterHorizontally))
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
                Text("Terima kasih, ${emp.name}. Data dan pendaftaran wajah Anda sudah dikirim ke HR.", color = Muted)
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

@Composable
private fun RegisterForm(d: Draft, set: (Draft) -> Unit, onNext: () -> Unit, onLogout: () -> Unit) {
    val missing = buildList {
        if (d.name.isBlank()) add("nama lengkap")
        if (d.phone.isBlank()) add("no. HP")
        if (d.address.isBlank()) add("alamat")
        if (normBirth(d.birth) == null) add("tanggal lahir (contoh 17-08-1990)")
        if (!d.consent) add("centang persetujuan")
    }
    val ok = missing.isEmpty()
    PageShell {
        BrandHeader()
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("Pendaftaran karyawan", color = Navy, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("Lengkapi data diri Anda untuk mengajukan akun karyawan.", color = Muted)
        }
        Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("INFORMASI PRIBADI", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                Text("Akun Google", color = Muted, style = MaterialTheme.typography.labelMedium)
                Text(Repo.user?.email ?: "", color = Navy, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(d.name, { set(d.copy(name = it)) }, label = { Text("Nama lengkap") }, placeholder = { Text("Sesuai identitas") }, modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp), singleLine = true)
                OutlinedTextField(d.phone, { set(d.copy(phone = it)) }, label = { Text("Nomor telepon") }, placeholder = { Text("08xxxxxxxxxx") }, modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp), singleLine = true)
                OutlinedTextField(d.address, { set(d.copy(address = it)) }, label = { Text("Alamat") }, placeholder = { Text("Alamat domisili") }, modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp), minLines = 2)
                OutlinedTextField(d.birth, { set(d.copy(birth = it)) }, label = { Text("Tanggal lahir") }, placeholder = { Text("17-08-1990") }, modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp), singleLine = true)
                Surface(color = androidx.compose.ui.graphics.Color(0xFFF1F5F8), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) {
                    Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("JABATAN", color = Muted, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                        Text("Ditentukan oleh HR", color = Navy, fontWeight = FontWeight.SemiBold)
                        Text("Jabatan akan diisi setelah pengajuan Anda ditinjau.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row(verticalAlignment = Alignment.Top) {
                    Checkbox(d.consent, { set(d.copy(consent = it)) }, colors = CheckboxDefaults.colors(checkedColor = Teal))
                    Text("Saya menyetujui perusahaan memproses foto dan pola wajah saya untuk keperluan absensi, sesuai kebijakan privasi perusahaan.", Modifier.padding(top = 12.dp), color = Ink, style = MaterialTheme.typography.bodySmall)
                }
                if (!ok) Text("Lengkapi: ${missing.joinToString(", ")}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Button(onNext, enabled = ok, modifier = Modifier.fillMaxWidth().height(52.dp), colors = ButtonDefaults.buttonColors(containerColor = Teal), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) { Text("Lanjut ke pendaftaran wajah", fontWeight = FontWeight.Bold) }
                OutlinedButton(onLogout, modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) { Text("Keluar") }
            }
        }
    }
}

@Composable
private fun HomeScreen(
    emp: Employee, today: com.google.firebase.firestore.DocumentSnapshot?, history: List<DayRecord>,
    permissionHistory: List<Map<String, Any?>>, latePermission: com.google.firebase.firestore.DocumentSnapshot?,
    onIn: () -> Unit, onOut: () -> Unit, onRefresh: () -> Unit, onLogout: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var showAbsence by remember { mutableStateOf(false) }
    var showLate by remember { mutableStateOf(false) }
    var now by remember { mutableStateOf(LocalTime.now(Config.ZONE)) }
    LaunchedEffect(Unit) { while (true) { now = LocalTime.now(Config.ZONE); delay(15_000) } }
    val lateWindow = now.hour * 60 + now.minute in (8 * 60 + 6)..(8 * 60 + 30)
    val afterWindow = now.hour * 60 + now.minute >= 8 * 60 + 31
    val approvedLate = latePermission?.getString("status") == "approved"
    val expectedLate = latePermission?.getString("expectedTime")
    val lateEligible = !afterWindow || (approvedLate && expectedLate != null && now >= LocalTime.parse(expectedLate))
    val timeWarning = when (now.hour * 60 + now.minute) {
        in (7 * 60 + 56)..(7 * 60 + 59) -> "Peringatan: Anda melakukan absensi mendekati jam kerja. Persiapan kerja dimulai pukul 08.00."
        in (8 * 60)..(8 * 60 + 5) -> "TERDETEKSI TERLAMBAT. Segera menghubungi HRD."
        else -> null
    }
    var rIn by remember { mutableStateOf(Reminders.remindIn(ctx)) }
    var rOut by remember { mutableStateOf(Reminders.remindOut(ctx)) }
    val inTs = today?.getTimestamp("checkIn.ts")
    val outTs = today?.getTimestamp("checkOut.ts")
    val nextLabel = when { inTs == null -> "ABSEN SEKARANG · MASUK"; outTs == null -> "ABSEN SEKARANG · PULANG"; else -> "ABSENSI HARI INI SELESAI" }
    PageShell {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            BrandHeader("RUANG KARYAWAN")
            TextButton(onClick = onLogout) { Text("Keluar", color = Muted) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Selamat datang, ${emp.name}", color = Navy, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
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
                Button({ if (inTs == null) onIn() else onOut() }, enabled = outTs == null && (inTs != null || (!lateWindow && lateEligible)), modifier = Modifier.fillMaxWidth().height(52.dp), colors = ButtonDefaults.buttonColors(containerColor = Teal, disabledContainerColor = androidx.compose.ui.graphics.Color(0xFF627D98)), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) { Text(nextLabel, fontWeight = FontWeight.Bold) }
                if (timeWarning != null && inTs == null) Text(timeWarning, color = if (now.hour * 60 + now.minute < 8 * 60) androidx.compose.ui.graphics.Color(0xFFFFD7A0) else androidx.compose.ui.graphics.Color(0xFFFF9B9B), fontWeight = FontWeight.Bold)
                if (lateWindow && inTs == null) Text("Tombol absensi dinonaktifkan sementara pukul 08.06–08.30.", color = androidx.compose.ui.graphics.Color(0xFFFFD7A0))
                Text("Verifikasi lokasi dan wajah dilakukan sebelum absensi disimpan.", color = androidx.compose.ui.graphics.Color(0xFFD9E2EC), style = MaterialTheme.typography.bodySmall)
            }
        }
        Button(onClick = { showLate = true }, enabled = inTs == null && (latePermission == null || latePermission.getString("status") == "rejected"), modifier = Modifier.fillMaxWidth().height(48.dp), colors = ButtonDefaults.buttonColors(containerColor = androidx.compose.ui.graphics.Color(0xFFB7791F))) { Text("Izin Terlambat Masuk") }
        if (latePermission != null) Text("Izin terlambat hari ini: ${latePermission.getString("status") ?: "pending"}", color = Muted, style = MaterialTheme.typography.bodySmall)
        Button(onClick = { showAbsence = true }, enabled = inTs == null, modifier = Modifier.fillMaxWidth().height(48.dp), colors = ButtonDefaults.buttonColors(containerColor = androidx.compose.ui.graphics.Color(0xFFC62828))) { Text("Izin Tidak Masuk") }
        if (showAbsence) AbsencePermissionDialog(emp, onDismiss = { showAbsence = false }, onSubmit = { from, until, reason ->
            scope.launch { try { Repo.submitAbsencePermission(emp, from, until, reason); showAbsence = false; Toast.makeText(ctx, "Pengajuan izin tidak masuk dikirim.", Toast.LENGTH_SHORT).show(); onRefresh() } catch (e: Exception) { Toast.makeText(ctx, "Gagal mengirim izin: ${e.message}", Toast.LENGTH_LONG).show() } }
        })
        if (showLate) LatePermissionDialog(emp, onDismiss = { showLate = false }, onSubmit = { time, reason, attachment ->
            scope.launch { try {
                val localDate = LocalDate.now(Config.ZONE)
                val date = localDate.toString().replace("-", "")
                val path = "late-permissions/${localDate.toString().take(7)}/${emp.uid}_${date}_${System.currentTimeMillis()}.jpg"
                SupabaseStorage.uploadDocument(path, attachment, "image/jpeg")
                Repo.submitLatePermission(emp, time, reason, path); showLate = false; Toast.makeText(ctx, "Pengajuan izin terlambat dikirim.", Toast.LENGTH_SHORT).show(); onRefresh()
            } catch (e: Exception) { Toast.makeText(ctx, "Gagal mengirim izin terlambat: ${e.message}", Toast.LENGTH_LONG).show() } }
        })
        if (permissionHistory.isNotEmpty()) {
            Text("Riwayat izin", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            permissionHistory.forEach { item ->
                Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(item["kind"]?.toString() ?: "Izin", fontWeight = FontWeight.Bold, color = Navy)
                        Text("${item["fromDate"] ?: item["date"] ?: ""} ${if (item["untilDate"] != null) "s/d ${item["untilDate"]}" else ""}", color = Muted)
                        Text("Alasan: ${item["reason"] ?: "—"}", color = Ink, style = MaterialTheme.typography.bodySmall)
                        Text("Status: ${item["status"] ?: "pending"}", color = Ink)
                    }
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
        Text("Hadiranku · Data kehadiran tersinkron", color = Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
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


@Composable
private fun DateField(label: String, value: LocalDate, onChange: (LocalDate) -> Unit) {
    val ctx = LocalContext.current
    OutlinedButton(onClick = {
        DatePickerDialog(ctx, { _, y, m, d -> onChange(LocalDate.of(y, m + 1, d)) }, value.year, value.monthValue - 1, value.dayOfMonth).show()
    }, modifier = Modifier.fillMaxWidth()) { Text("$label: ${value.format(DateTimeFormatter.ofPattern("dd-MM-yyyy"))}") }
}

@Composable
private fun TimeDropdown(label: String, value: String, onChange: (String) -> Unit) {
    var hourOpen by remember { mutableStateOf(false) }
    var minuteOpen by remember { mutableStateOf(false) }
    val parts = value.split(":")
    val hour = parts.getOrElse(0) { "08" }
    val minute = parts.getOrElse(1) { "00" }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = Muted, style = MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                OutlinedButton(onClick = { hourOpen = true }) { Text(hour) }
                DropdownMenu(expanded = hourOpen, onDismissRequest = { hourOpen = false }) {
                    (0..23).forEach { h -> DropdownMenuItem(text = { Text("%02d".format(h)) }, onClick = { onChange("%02d:%s".format(h, minute)); hourOpen = false }) }
                }
            }
            Text(":")
            Box {
                OutlinedButton(onClick = { minuteOpen = true }) { Text(minute) }
                DropdownMenu(expanded = minuteOpen, onDismissRequest = { minuteOpen = false }) {
                    (0..59).forEach { m -> DropdownMenuItem(text = { Text("%02d".format(m)) }, onClick = { onChange("$hour:%02d".format(m)); minuteOpen = false }) }
                }
            }
        }
    }
}

@Composable
private fun AbsencePermissionDialog(emp: Employee, onDismiss: () -> Unit, onSubmit: (String, String, String) -> Unit) {
    var from by remember { mutableStateOf(LocalDate.now(Config.ZONE)) }
    var until by remember { mutableStateOf(LocalDate.now(Config.ZONE)) }
    var reason by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Izin Tidak Masuk") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${emp.name} · ${emp.position}", fontWeight = FontWeight.Bold)
            DateField("Tanggal mulai", from) { from = it; if (until < it) until = it }
            DateField("Sampai dengan", until) { until = it }
            OutlinedTextField(reason, { reason = it }, label = { Text("Alasan izin") }, minLines = 3)
            Text("Tidak memerlukan lampiran foto.", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { TextButton(enabled = reason.isNotBlank() && until >= from, onClick = { onSubmit(from.toString(), until.toString(), reason.trim()) }) { Text("Kirim") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } })
}

@Composable
private fun LatePermissionDialog(emp: Employee, onDismiss: () -> Unit, onSubmit: (String, String, ByteArray) -> Unit) {
    val ctx = LocalContext.current
    var reason by remember { mutableStateOf("") }
    var expected by remember { mutableStateOf("08:31") }
    var photo by remember { mutableStateOf<Bitmap?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) try { photo = android.provider.MediaStore.Images.Media.getBitmap(ctx.contentResolver, uri) } catch (_: Exception) { }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bmp -> photo = bmp }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Izin Terlambat Masuk") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${emp.name} · ${emp.position}", fontWeight = FontWeight.Bold)
            OutlinedTextField(reason, { reason = it }, label = { Text("Alasan keterlambatan") }, minLines = 2)
            TimeDropdown("Perkiraan masuk (jam:menit)", expected) { expected = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pick.launch("image/*") }) { Text("Upload foto") }
                OutlinedButton(onClick = { camera.launch(null) }) { Text("Buka kamera") }
            }
            Text(if (photo == null) "Lampiran surat/keterangan wajib disertakan." else "Foto lampiran siap diunggah.", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { TextButton(enabled = reason.isNotBlank() && photo != null, onClick = {
        val out = ByteArrayOutputStream(); photo!!.compress(Bitmap.CompressFormat.JPEG, 82, out); onSubmit(expected, reason.trim(), out.toByteArray())
    }) { Text("Kirim") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } })
}
