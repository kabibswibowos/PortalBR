package com.belgindorayaabsen

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import android.net.Uri
import java.io.ByteArrayOutputStream
import android.graphics.BitmapFactory
import android.graphics.Bitmap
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
    data class LeaveForm(val emp: Employee) : Screen
    data class OvertimeForm(val emp: Employee) : Screen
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
    var leaves by remember { mutableStateOf<List<LeaveRecord>>(emptyList()) }
    var overtimes by remember { mutableStateOf<List<OvertimeRecord>>(emptyList()) }
    var pendingLoc by remember { mutableStateOf<Pair<android.location.Location, Double>?>(null) }
    var draft by remember { mutableStateOf(Draft(name = Repo.user?.displayName ?: "")) }

    suspend fun loadHome(emp: Employee) {
        try {
            today = Repo.today(emp.uid)
            Reminders.syncFromServer(ctx, today?.get("checkIn") != null, today?.get("checkOut") != null)
            history = Repo.history(emp.uid, emp)
            leaves = Repo.myLeaves(emp.uid)
            overtimes = Repo.myOvertimes(emp.uid)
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
                // Jangan unggah foto penolakan ke Supabase (menghemat storage).
                // Hanya catat metadata ringan di Firestore bila perlu audit.
                try {
                    Repo.logAttemptNoPhoto(emp.uid, mapOf(
                        "type" to type,
                        "reason" to fail,
                        "faceScore" to best.toDouble(),
                        "spoofScore" to r.spoofScore.toDouble(),
                        "distanceM" to dist
                    ))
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
            is Screen.Home -> HomeScreen(
                emp = s.emp,
                today = today,
                history = history,
                leaves = leaves,
                overtimes = overtimes,
                onIn = { startAttendance(Mode.CHECK_IN, s.emp) },
                onOut = { startAttendance(Mode.CHECK_OUT, s.emp) },
                onLeave = { screen = Screen.LeaveForm(s.emp) },
                onOvertime = { screen = Screen.OvertimeForm(s.emp) },
                onLogout = { signOut() }
            )
            is Screen.LeaveForm -> LeaveFormScreen(
                emp = s.emp,
                onBack = { screen = Screen.Home(s.emp) },
                onSubmitted = { msg: String ->
                    scope.launch {
                        loadHome(s.emp)
                        screen = Screen.Home(s.emp)
                        notice = msg
                    }
                }
            )
            is Screen.OvertimeForm -> OvertimeFormScreen(
                emp = s.emp,
                onBack = { screen = Screen.Home(s.emp) },
                onSubmitted = { msg: String ->
                    scope.launch {
                        loadHome(s.emp)
                        screen = Screen.Home(s.emp)
                        notice = msg
                    }
                }
            )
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
private val Amber = androidx.compose.ui.graphics.Color(0xFF9A6700)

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
    emp: Employee,
    today: com.google.firebase.firestore.DocumentSnapshot?,
    history: List<DayRecord>,
    leaves: List<LeaveRecord>,
    overtimes: List<OvertimeRecord>,
    onIn: () -> Unit,
    onOut: () -> Unit,
    onLeave: () -> Unit,
    onOvertime: () -> Unit,
    onLogout: () -> Unit
) {
    val ctx = LocalContext.current
    var rIn by remember { mutableStateOf(Reminders.remindIn(ctx)) }
    var rOut by remember { mutableStateOf(Reminders.remindOut(ctx)) }
    val inTs = today?.getTimestamp("checkIn.ts")
    val outTs = today?.getTimestamp("checkOut.ts")
    val nextLabel = when {
        inTs == null -> "ABSEN SEKARANG · MASUK"
        outTs == null -> "ABSEN SEKARANG · PULANG"
        else -> "ABSENSI HARI INI SELESAI"
    }
    val todayLeave = leaves.firstOrNull {
        it.date == java.time.LocalDate.now(Config.ZONE).toString() && it.status != "rejected"
    }
    val absenEnabled = outTs == null && todayLeave == null

    PageShell {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            BrandHeader("RUANG KARYAWAN")
            TextButton(onClick = onLogout) { Text("Keluar", color = Muted) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Selamat datang, ${emp.name}", color = Navy, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("${emp.position}  ·  ${emp.workStart}–${emp.workEnd} WIB", color = Muted)
        }

        // Kartu hari ini
        Card(colors = CardDefaults.cardColors(containerColor = Navy), shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("LOG HARI INI", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                if (todayLeave != null) {
                    Text(
                        "Tidak masuk · ${todayLeave.reason} (${todayLeave.status})",
                        color = androidx.compose.ui.graphics.Color(0xFFFFD7A0),
                        fontWeight = FontWeight.Bold
                    )
                    if (todayLeave.note.isNotBlank()) Text(todayLeave.note, color = androidx.compose.ui.graphics.Color(0xFFD9E2EC), style = MaterialTheme.typography.bodySmall)
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        AttendanceTime("MASUK", inTs?.let { Repo.fmt(it) } ?: "—", Modifier.weight(1f))
                        AttendanceTime("PULANG", outTs?.let { Repo.fmt(it) } ?: "—", Modifier.weight(1f))
                    }
                    if (inTs != null) {
                        val l = Repo.lateMinutes(inTs, emp.workStart)
                        if (l > 0) Text("Terlambat $l menit", color = androidx.compose.ui.graphics.Color(0xFFFFD7A0))
                    }
                }
                Button(
                    { if (inTs == null) onIn() else onOut() },
                    enabled = absenEnabled,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Teal,
                        disabledContainerColor = androidx.compose.ui.graphics.Color(0xFF627D98)
                    ),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
                ) { Text(if (todayLeave != null) "ABSEN TERKUNCI (TIDAK MASUK)" else nextLabel, fontWeight = FontWeight.Bold) }

                // Tombol merah: Tidak Masuk
                Button(
                    onClick = onLeave,
                    enabled = inTs == null && todayLeave == null,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = androidx.compose.ui.graphics.Color(0xFFB22222),
                        disabledContainerColor = androidx.compose.ui.graphics.Color(0xFF8B5A5A)
                    ),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
                ) { Text("Tidak Masuk · Ajukan izin/sakit", fontWeight = FontWeight.Bold) }

                // Tombol lembur
                Button(
                    onClick = onOvertime,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Amber,
                        contentColor = androidx.compose.ui.graphics.Color.White
                    ),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
                ) { Text("Ajukan Lembur", fontWeight = FontWeight.Bold) }

                Text(
                    "Verifikasi lokasi & wajah hanya dijalankan jika absen disimpan. Foto penolakan tidak diunggah ke storage.",
                    color = androidx.compose.ui.graphics.Color(0xFFD9E2EC),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        // Pengingat
        Card(
            colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, Line)
        ) {
            Column(Modifier.fillMaxWidth().padding(17.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("PENGINGAT HARIAN", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                Text("Jangan lewatkan jadwal absensi", color = Navy, fontWeight = FontWeight.Bold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(rIn, { rIn = it; Reminders.setRemindIn(ctx, it) }, colors = CheckboxDefaults.colors(checkedColor = Teal))
                    Text("Ingatkan pukul ${emp.workStart} jika belum absen masuk", color = Ink, style = MaterialTheme.typography.bodySmall)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(rOut, { rOut = it; Reminders.setRemindOut(ctx, it) }, colors = CheckboxDefaults.colors(checkedColor = Teal))
                    Text("Ingatkan pukul ${emp.workEnd} jika belum absen pulang", color = Ink, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        // Log harian (riwayat hadir)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Log kehadiran", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("Jam masuk & pulang per hari", color = Muted, style = MaterialTheme.typography.bodySmall)
            val hadirRows = history.filter { it.status == "hadir" || it.inTime != null }
            if (hadirRows.isEmpty()) {
                Text("Belum ada log kehadiran.", color = Muted)
            } else {
                hadirRows.take(14).forEach { rec ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(rec.date, color = Navy, fontWeight = FontWeight.SemiBold)
                                if (rec.lateMinutes > 0) Text("Terlambat ${rec.lateMinutes} mnt", color = Amber, style = MaterialTheme.typography.bodySmall)
                            }
                            Text(
                                "M ${rec.inTime ?: "—"}  ·  P ${rec.outTime ?: "—"}",
                                color = Ink,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }
        }

        // Riwayat tidak masuk
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Riwayat tidak masuk", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (leaves.isEmpty()) {
                Text("Belum ada pengajuan tidak masuk.", color = Muted)
            } else {
                leaves.take(20).forEach { lv ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(lv.date, color = Navy, fontWeight = FontWeight.Bold)
                                Text(lv.status.uppercase(), color = when (lv.status) {
                                    "approved" -> Teal
                                    "rejected" -> androidx.compose.ui.graphics.Color(0xFFB22222)
                                    else -> Amber
                                }, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
                            }
                            Text("${lv.reason}${if (lv.note.isNotBlank()) " — ${lv.note}" else ""}", color = Ink, style = MaterialTheme.typography.bodySmall)
                            if (!lv.photo.isNullOrBlank()) Text("Surat/dokumen terlampir", color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }

        // Riwayat lembur
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Riwayat lembur", color = Navy, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (overtimes.isEmpty()) {
                Text("Belum ada pengajuan lembur.", color = Muted)
            } else {
                overtimes.take(20).forEach { ot ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Line),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(ot.date, color = Navy, fontWeight = FontWeight.Bold)
                                Text(ot.status.uppercase(), color = when (ot.status) {
                                    "approved" -> Teal
                                    "rejected" -> androidx.compose.ui.graphics.Color(0xFFB22222)
                                    else -> Amber
                                }, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
                            }
                            Text("${ot.startTime}–${ot.endTime}  ·  ${"%.1f".format(ot.hours)} jam", color = Ink, style = MaterialTheme.typography.bodyMedium)
                            if (ot.reason.isNotBlank()) Text(ot.reason, color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LeaveFormScreen(
    emp: Employee,
    onBack: () -> Unit,
    onSubmitted: (String) -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var reason by remember { mutableStateOf("sakit") }
    var note by remember { mutableStateOf("") }
    var photoBytes by remember { mutableStateOf<ByteArray?>(null) }
    var photoLabel by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val today = java.time.LocalDate.now(Config.ZONE).toString()

    val pickImage = androidx.activity.compose.rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                val raw = input.readBytes()
                val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size)
                val scaled = if (bmp != null) {
                    val max = 1280
                    val scale = minOf(1f, max.toFloat() / maxOf(bmp.width, bmp.height))
                    val w = (bmp.width * scale).toInt().coerceAtLeast(1)
                    val h = (bmp.height * scale).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(bmp, w, h, true)
                } else null
                val out = ByteArrayOutputStream()
                if (scaled != null) {
                    scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
                    photoBytes = out.toByteArray()
                    photoLabel = "Foto terpilih (${photoBytes!!.size / 1024} KB)"
                } else {
                    photoBytes = raw
                    photoLabel = "Berkas terpilih (${raw.size / 1024} KB)"
                }
            }
        } catch (e: Exception) {
            error = "Gagal membaca foto: ${e.message}"
        }
    }

    PageShell {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            BrandHeader("PENGAJUAN")
            TextButton(onClick = onBack) { Text("Kembali", color = Muted) }
        }
        Text("Tidak masuk hari ini", color = Navy, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("Data terisi otomatis dari profil Anda. Lampirkan surat dokter bila sakit.", color = Muted)

        Card(
            colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, Line)
        ) {
            Column(Modifier.padding(17.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("DATA KARYAWAN", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                AutoField("Nama", emp.name)
                AutoField("Email", emp.email)
                AutoField("Jabatan", emp.position.ifBlank { "—" })
                AutoField("No. HP", emp.phone.ifBlank { "—" })
                AutoField("Tanggal", today)

                Text("Alasan", color = Navy, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("sakit", "izin", "cuti").forEach { opt ->
                        FilterChip(
                            selected = reason == opt,
                            onClick = { reason = opt },
                            label = { Text(opt.replaceFirstChar { it.uppercase() }) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Teal,
                                selectedLabelColor = androidx.compose.ui.graphics.Color.White
                            )
                        )
                    }
                }
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("Keterangan / alasan detail") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3
                )

                Text("Surat keterangan / bukti", color = Navy, fontWeight = FontWeight.SemiBold)
                Text(photoLabel ?: "Belum ada foto (opsional, disarankan untuk sakit)", color = Muted, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(
                    onClick = { pickImage.launch("image/*") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
                ) { Text("Pilih foto / buka galeri atau kamera") }

                if (error != null) Text(error!!, color = androidx.compose.ui.graphics.Color(0xFFB22222))

                Button(
                    onClick = {
                        if (note.isBlank() && reason != "cuti") {
                            error = "Isi keterangan alasan."
                            return@Button
                        }
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                var path: String? = null
                                val bytes = photoBytes
                                if (bytes != null) {
                                    val ym = today.take(7)
                                    path = "leaves/$ym/${emp.uid}_${today.replace("-", "")}.jpg"
                                    SupabaseStorage.upload(path, bytes)
                                }
                                Repo.submitLeave(emp, today, reason, note.trim(), path)
                                onSubmitted("Pengajuan tidak masuk terkirim. Menunggu tinjauan HR.")
                            } catch (e: Exception) {
                                error = "Gagal mengirim: ${e.message}"
                            } finally {
                                busy = false
                            }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = androidx.compose.ui.graphics.Color(0xFFB22222)),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
                ) { Text(if (busy) "Mengirim…" else "Kirim pengajuan", fontWeight = FontWeight.Bold) }
            }
        }
    }
}

@Composable
private fun AutoField(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = Muted, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
        Text(value, color = Navy, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun OvertimeFormScreen(
    emp: Employee,
    onBack: () -> Unit,
    onSubmitted: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var date by remember { mutableStateOf(java.time.LocalDate.now(Config.ZONE).toString()) }
    var start by remember { mutableStateOf(emp.workEnd.ifBlank { "17:00" }) }
    var end by remember { mutableStateOf("20:00") }
    var reason by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun parseHm(s: String): java.time.LocalTime? = try {
        val p = s.trim().split(":")
        if (p.size != 2) null else java.time.LocalTime.of(p[0].toInt(), p[1].toInt())
    } catch (_: Exception) { null }

    val hours: Double = run {
        val a = parseHm(start); val b = parseHm(end)
        if (a == null || b == null) 0.0
        else {
            var m = java.time.Duration.between(a, b).toMinutes().toDouble()
            if (m < 0) m += 24 * 60
            m / 60.0
        }
    }

    PageShell {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            BrandHeader("LEMBUR")
            TextButton(onClick = onBack) { Text("Kembali", color = Muted) }
        }
        Text("Ajukan lembur", color = Navy, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("Isi tanggal, jam mulai–selesai, dan alasan. HR akan meninjau di desktop.", color = Muted)

        Card(
            colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, Line)
        ) {
            Column(Modifier.padding(17.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("DATA KARYAWAN", color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                AutoField("Nama", emp.name)
                AutoField("Jabatan", emp.position.ifBlank { "—" })
                AutoField("Email", emp.email)

                OutlinedTextField(date, { date = it }, label = { Text("Tanggal (yyyy-MM-dd)") }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(start, { start = it }, label = { Text("Mulai (HH:mm)") }, modifier = Modifier.weight(1f))
                    OutlinedTextField(end, { end = it }, label = { Text("Selesai (HH:mm)") }, modifier = Modifier.weight(1f))
                }
                Text("Durasi terhitung: ${"%.1f".format(hours)} jam", color = Ink, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    reason, { reason = it },
                    label = { Text("Alasan / pekerjaan lembur") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3
                )
                if (error != null) Text(error!!, color = androidx.compose.ui.graphics.Color(0xFFB22222))

                Button(
                    onClick = {
                        if (parseHm(start) == null || parseHm(end) == null) {
                            error = "Format jam harus HH:mm, contoh 17:00"
                            return@Button
                        }
                        if (hours <= 0) {
                            error = "Jam selesai harus setelah jam mulai."
                            return@Button
                        }
                        if (reason.isBlank()) {
                            error = "Isi alasan lembur."
                            return@Button
                        }
                        if (!Regex("""\d{4}-\d{2}-\d{2}""").matches(date.trim())) {
                            error = "Tanggal harus yyyy-MM-dd"
                            return@Button
                        }
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                Repo.submitOvertime(emp, date.trim(), start.trim(), end.trim(), hours, reason.trim())
                                onSubmitted("Pengajuan lembur terkirim (${"%.1f".format(hours)} jam). Menunggu tinjauan HR.")
                            } catch (e: Exception) {
                                error = "Gagal mengirim: ${e.message}"
                            } finally {
                                busy = false
                            }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Amber),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
                ) { Text(if (busy) "Mengirim…" else "Kirim pengajuan lembur", fontWeight = FontWeight.Bold) }
            }
        }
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
