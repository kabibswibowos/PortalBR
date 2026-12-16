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
import androidx.compose.foundation.layout.*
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
    var pendingLoc by remember { mutableStateOf<Pair<android.location.Location, Double>?>(null) }
    var draft by remember { mutableStateOf(Draft(name = Repo.user?.displayName ?: "")) }

    suspend fun loadHome(emp: Employee) {
        try {
            today = Repo.today(emp.uid)
            Reminders.syncFromServer(ctx, today?.get("checkIn") != null, today?.get("checkOut") != null)
            history = Repo.history(emp.uid, emp)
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
                try {
                    val path = "attempts/${ym.take(7)}/${emp.uid}_${tag}_${System.currentTimeMillis()}.jpg"
                    SupabaseStorage.upload(path, SupabaseStorage.toJpeg(r.photo, 480, 60))
                    Repo.logAttempt(emp.uid, mapOf("type" to type, "reason" to fail, "faceScore" to best.toDouble(),
                        "spoofScore" to r.spoofScore.toDouble(), "photo" to path, "distanceM" to dist))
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
            Screen.Login -> Centered("Absensi Karyawan", "Masuk dengan akun Google Anda untuk mendaftar atau absen.") {
                Button({ googleSignIn() }) { Text("Masuk dengan Google") }
            }
            Screen.Register -> RegisterForm(draft, { draft = it }, onNext = { capture = Mode.REGISTER }, onLogout = { signOut() })
            is Screen.Pending -> Centered("Menunggu HR", "Pendaftaran Anda sudah diterima.\nHR akan mengisi jabatan dan mengaktifkan akun.\n\nKontak HR: ${office.hrContact}") {
                Button({ scope.launch { busy = true; refresh(); busy = false } }) { Text("Periksa lagi") }
                Spacer(Modifier.height(8.dp)); OutlinedButton({ signOut() }) { Text("Keluar") }
            }
            is Screen.Home -> HomeScreen(s.emp, today, history,
                onIn = { startAttendance(Mode.CHECK_IN, s.emp) }, onOut = { startAttendance(Mode.CHECK_OUT, s.emp) },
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

@Composable
private fun Centered(title: String, body: String, content: @Composable ColumnScope.() -> Unit = {}) {
    Column(Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()), Arrangement.Center, Alignment.CenterHorizontally) {
        Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        if (body.isNotEmpty()) { Spacer(Modifier.height(12.dp)); Text(body) }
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
    Column(Modifier.fillMaxSize().padding(20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Pendaftaran Karyawan", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("Akun: ${Repo.user?.email ?: ""}")
        OutlinedTextField(d.name, { set(d.copy(name = it)) }, label = { Text("Nama lengkap") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(d.phone, { set(d.copy(phone = it)) }, label = { Text("No. HP") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(d.address, { set(d.copy(address = it)) }, label = { Text("Alamat") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(d.birth, { set(d.copy(birth = it)) }, label = { Text("Tanggal lahir (mis. 17-08-1990)") }, modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.Top) {
            Checkbox(d.consent, { set(d.copy(consent = it)) })
            Text("Saya menyetujui perusahaan memproses foto dan pola wajah saya untuk keperluan absensi, sesuai kebijakan privasi perusahaan.", Modifier.padding(top = 12.dp))
        }
        if (!ok) Text("Belum lengkap: ${missing.joinToString(", ")}", color = MaterialTheme.colorScheme.error)
        Button(onNext, enabled = ok, modifier = Modifier.fillMaxWidth()) { Text("Lanjut: Daftarkan Wajah") }
        OutlinedButton(onLogout, modifier = Modifier.fillMaxWidth()) { Text("Keluar") }
    }
}

@Composable
private fun HomeScreen(
    emp: Employee, today: com.google.firebase.firestore.DocumentSnapshot?, history: List<DayRecord>,
    onIn: () -> Unit, onOut: () -> Unit, onLogout: () -> Unit
) {
    val ctx = LocalContext.current
    var rIn by remember { mutableStateOf(Reminders.remindIn(ctx)) }
    var rOut by remember { mutableStateOf(Reminders.remindOut(ctx)) }
    val inTs = today?.getTimestamp("checkIn.ts")
    val outTs = today?.getTimestamp("checkOut.ts")
    Column(Modifier.fillMaxSize().padding(20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text(emp.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("${emp.position} • ${emp.workStart}–${emp.workEnd} WIB")
                Spacer(Modifier.height(8.dp))
                Text("Hari ini: masuk ${inTs?.let { Repo.fmt(it) } ?: "—"} | pulang ${outTs?.let { Repo.fmt(it) } ?: "—"}")
                if (inTs != null) { val l = Repo.lateMinutes(inTs, emp.workStart); if (l > 0) Text("Terlambat $l menit", color = MaterialTheme.colorScheme.error) }
            }
        }
        // Satu tombol: otomatis masuk / pulang. Setelah itu kamera terbuka, cukup angguk — tanpa klik lagi.
        val label = when { inTs == null -> "ABSEN SEKARANG (MASUK)"; outTs == null -> "ABSEN SEKARANG (PULANG)"; else -> "ABSEN HARI INI SELESAI" }
        Button({ if (inTs == null) onIn() else onOut() }, enabled = outTs == null, modifier = Modifier.fillMaxWidth().height(64.dp)) { Text(label) }

        Text("Pengaturan peringatan harian", fontWeight = FontWeight.SemiBold)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(rIn, { rIn = it; Reminders.setRemindIn(ctx, it) }); Text("Ingatkan jam ${emp.workStart} jika belum absen masuk")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(rOut, { rOut = it; Reminders.setRemindOut(ctx, it) }); Text("Ingatkan jam ${emp.workEnd} jika belum absen pulang")
        }

        Text("Riwayat kehadiran", fontWeight = FontWeight.SemiBold)
        if (history.isEmpty()) Text("Belum ada riwayat.")
        history.forEach {
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(it.date)
                    Text("${it.inTime ?: "—"} → ${it.outTime ?: "—"}" + if (it.lateMinutes > 0) "  (telat ${it.lateMinutes}m)" else "")
                }
            }
        }
        OutlinedButton(onLogout, modifier = Modifier.fillMaxWidth()) { Text("Keluar") }
    }
}
