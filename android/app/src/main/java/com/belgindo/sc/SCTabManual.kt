package com.belgindo.sc

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalTime
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val Hm: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private fun mnt(t: String): Int? = runCatching {
    val p = t.split(":")
    p[0].toInt() * 60 + p[1].toInt()
}.getOrNull()

private fun effectiveShiftMinute(start: String, end: String, now: Int): Int {
    val s = mnt(start) ?: return now
    val e = mnt(end) ?: return now
    return if (e <= s && now <= e) now + 1440 else now
}

/** Menit-dalam-hari ke "HH:mm" (aman untuk nilai negatif / lebih dari 24 jam). */
private fun jam(m: Int): String {
    val n = ((m % 1440) + 1440) % 1440
    return "%02d:%02d".format(n / 60, n % 60)
}

/** Status berwarna di kolom kanan. */
@Composable
private fun StatusChip(label: String) {
    val (bg, fg) = when {
        label == "Hadir" || label == "Sudah pulang" -> Color(0xFFE7F5F2) to Color(0xFF168C83)
        label == "Izin terlambat" -> Color(0xFFFFF4D6) to Color(0xFFB7791F)
        else -> Color(0xFFF1F5F8) to Color(0xFF627D98)
    }
    Surface(color = bg, shape = RoundedCornerShape(9.dp)) {
        Text(
            label, color = fg, fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        )
    }
}

/**
 * Tab Manual: daftar seluruh karyawan absensi manual (satu sumber data, tanpa pembagian
 * mandor/anak buah). Toggle Masuk/Pulang satu kali pakai dengan aturan kunci jadwal:
 * masuk terbuka 1 jam sebelum shift, pulang terbuka 5 menit sebelum jam pulang.
 * Toggle hanya penanda hadir/pulang — jam resmi tetap di Amano.
 */
@Composable
internal fun ManualTab(
    emp: Employee,
    visible: Boolean,
    floatingNotice: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<ScPerson>>(emptyList()) }
    var batasLembur by remember { mutableIntStateOf(30) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var search by remember { mutableStateOf("") }
    var sortIdx by remember { mutableIntStateOf(0) }
    var busyId by remember { mutableStateOf<String?>(null) }
    var currentTime by remember { mutableStateOf(LocalTime.now(Config.ZONE)) }
    var reloadTick by remember { mutableIntStateOf(0) }

    // Dialog
    var konfirmasi by remember { mutableStateOf<Pair<ScPerson, String>?>(null) }
    var lemburAsk by remember { mutableStateOf<ScPerson?>(null) }
    var izinFor by remember { mutableStateOf<ScPerson?>(null) }
    var showDaftar by remember { mutableStateOf(false) }
    var daftarBusy by remember { mutableStateOf(false) }
    var daftarMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            currentTime = LocalTime.now(Config.ZONE)
            delay(20_000)
        }
    }
    suspend fun muat() {
        try {
            val (list, batas) = Repo.scManualList()
            rows = list
            batasLembur = batas
            error = null
        } catch (e: Exception) {
            error = e.message ?: "Gagal memuat daftar manual."
        } finally { loading = false }
    }
    LaunchedEffect(visible, reloadTick) {
        if (visible) {
            muat()
            while (visible) { delay(15_000); muat() }
        }
    }

    fun catat(p: ScPerson, jenis: String, lembur: String = "", konfirmasiServer: Boolean = false) {
        if (busyId != null) return
        busyId = "${p.uid}|$jenis"
        scope.launch {
            try {
                when (val r = Repo.scManualCatat(p.uid, jenis, lembur, konfirmasiServer)) {
                    is Repo.ScCatatResult.Ok -> {
                        floatingNotice(
                            if (jenis == "masuk") "${p.name}: hadir ditandai pukul ${r.waktu}."
                            else "${p.name}: pulang ditandai pukul ${r.waktu}." + (if (r.lembur == "ya") " Ditandai lembur (cocokkan jam di Amano)." else "")
                        )
                        reloadTick++
                    }
                    is Repo.ScCatatResult.PerluKonfirmasi -> konfirmasi = p to r.pesan
                    Repo.ScCatatResult.TanyaLembur -> lemburAsk = p
                }
            } catch (e: Exception) {
                floatingNotice(e.message ?: "Pencatatan gagal. Coba lagi.")
            } finally { busyId = null }
        }
    }

    val query = search.trim().lowercase()
    val list = remember(rows, query, sortIdx) {
        var l = rows.filter { query.isBlank() || it.name.lowercase().contains(query) || it.divisi.lowercase().contains(query) }
        l = when (sortIdx) {
            1 -> l.sortedWith(compareByDescending<ScPerson> { it.belumDirekap }.thenBy { it.name.lowercase() })
            2 -> l.sortedWith(compareBy<ScPerson> { if (it.izinTerlambat) 0 else 1 }.thenBy { it.name.lowercase() })
            else -> l.sortedBy { it.name.lowercase() }
        }
        l
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(color = Color(0xFFE7F5F2), shape = RoundedCornerShape(12.dp)) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("Absensi manual", color = Teal, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                Text(
                    "Toggle hanya penegasan bahwa karyawan benar-benar hadir/pulang. Masuk terbuka 1 jam sebelum shift, pulang terbuka 5 menit sebelum jam pulang, terkunci setelah ditekan. Batas lembur: $batasLembur menit setelah jam pulang.",
                    color = Ink, style = MaterialTheme.typography.bodySmall
                )
            }
        }
        OutlinedTextField(
            value = search, onValueChange = { search = it },
            label = { Text("Cari nama / divisi") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp), leadingIcon = { Icon(painterResource(R.drawable.ic_person), null, modifier = Modifier.size(20.dp)) }
        )
        OutlinedButton(
            onClick = { daftarMsg = null; showDaftar = true },
            modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)
        ) {
            Icon(painterResource(R.drawable.ic_camera), null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("DAFTARKAN KARYAWAN MANUAL (KTP)", fontWeight = FontWeight.Bold)
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Nama A-Z", "Belum direkap dulu", "Izin terlambat dulu").forEachIndexed { i, nama ->
                FilterChip(selected = sortIdx == i, onClick = { sortIdx = i }, label = { Text(nama) })
            }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Teal)
        error?.let { Text(it, color = Color(0xFFB42318), style = MaterialTheme.typography.bodySmall) }
        if (!loading && !error.isNullOrBlank() && list.isEmpty()) {
            Text("Tidak ada karyawan manual yang cocok.", color = Muted)
        }
        if (!loading && error == null && rows.isEmpty()) {
            Surface(color = Color.White, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, Line)) {
                Text(
                    "Belum ada karyawan yang terdaftar absensi manual.\nGunakan tombol DAFTARKAN KARYAWAN MANUAL (KTP), atau HR menandai kolom \"Absen manual\" pada karyawan di Desktop.",
                    color = Ink, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth().padding(14.dp)
                )
            }
        }
        list.forEach { p ->
            ScPersonCard(
                p = p,
                nowMinutes = currentTime.hour * 60 + currentTime.minute,
                busyKey = busyId,
                onMasuk = {
                    val start = mnt(p.scheduleStart) ?: 0
                    val now = effectiveShiftMinute(p.scheduleStart, p.scheduleEnd, currentTime.hour * 60 + currentTime.minute)
                    if (now > start + 5) {
                        konfirmasi = p to "Melewati jadwal masuk (${p.scheduleStart}). Aktifkan toggle Masuk sekarang pukul ${currentTime.format(Hm)}?"
                    } else catat(p, "masuk")
                },
                onPulang = {
                    val end = mnt(p.scheduleEnd) ?: 0
                    val now = effectiveShiftMinute(p.scheduleStart, p.scheduleEnd, currentTime.hour * 60 + currentTime.minute)
                    val endEffective = if (end <= (mnt(p.scheduleStart) ?: end)) end + 1440 else end
                    if (now > endEffective + batasLembur) lemburAsk = p
                    else catat(p, "pulang")
                },
                onIzin = { izinFor = p }
            )
        }
        if (!loading && rows.isNotEmpty() && list.isEmpty()) Text("Tidak ada hasil untuk pencarian ini.", color = Muted)
    }

    // Dialog konfirmasi masuk melewati jadwal
    konfirmasi?.let { (p, pesan) ->
        AlertDialog(
            onDismissRequest = { konfirmasi = null },
            title = { Text("Konfirmasi Absen Masuk", color = Navy, fontWeight = FontWeight.Bold) },
            text = { Text(pesan) },
            confirmButton = { Button(onClick = { konfirmasi = null; catat(p, "masuk", konfirmasiServer = true) }, colors = ButtonDefaults.buttonColors(containerColor = Teal)) { Text("Ya, Konfirmasi") } },
            dismissButton = { TextButton({ konfirmasi = null }) { Text("Tidak") } }
        )
    }

    // Dialog lembur: muncul bila pulang diaktifkan melewati batas
    lemburAsk?.let { p ->
        AlertDialog(
            onDismissRequest = { lemburAsk = null },
            title = { Text("Apakah karyawan ini lembur?", color = Navy, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${p.name} diaktifkan pulang pukul ${currentTime.format(Hm)}, lebih dari $batasLembur menit setelah jadwal ${p.scheduleEnd}.")
                    Text("Ya = lembur; HR mencocokkan jamnya di Amano. Tidak = pulang lewat jam (loyalitas/istirahat/ibadah), bukan lembur.", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { Button(onClick = { lemburAsk = null; catat(p, "pulang", lembur = "ya") }, colors = ButtonDefaults.buttonColors(containerColor = Teal)) { Text("Ya, Lembur") } },
            dismissButton = { TextButton({ lemburAsk = null; catat(p, "pulang", lembur = "tidak") }) { Text("Tidak, Pulang") } }
        )
    }

    izinFor?.let { p ->
        IzinManualDialog(
            emp = emp,
            target = p,
            onSubmit = { category, tanggal, jam, alasan, fotos ->
                izinFor = null
                scope.launch {
                    try {
                        val ids = mutableListOf<String>()
                        val folder = if (category == "Datang Terlambat") "late_permissions" else "absences"
                        val bulan = LocalDate.now(Config.ZONE).toString().take(7)
                        fotos.forEachIndexed { i, bytes ->
                            val path = "$folder/$bulan/${emp.uid}_${System.currentTimeMillis()}_$i.jpg"
                            ids += PhotoStorage.uploadDocument(path, bytes, "image/jpeg")
                        }
                        Repo.buatkanIzinSc(p.uid, category, tanggal, tanggal, alasan, jam, ids)
                        floatingNotice("Izin $category untuk ${p.name} dikirim ke HR.")
                    } catch (e: Exception) {
                        floatingNotice("Izin gagal dikirim: ${e.message}")
                    }
                }
            },
            onDismiss = { izinFor = null }
        )
    }

    if (showDaftar) {
        DaftarManualDialog(
            busy = daftarBusy,
            message = daftarMsg,
            onDismiss = { if (!daftarBusy) showDaftar = false },
            onSubmit = { d, ktp ->
                daftarBusy = true
                daftarMsg = null
                scope.launch {
                    try {
                        val ktpBase64 = android.util.Base64.encodeToString(PhotoStorage.toJpeg(ktp, 1280, 80), android.util.Base64.NO_WRAP)
                        Repo.daftarKaryawanManual(
                            mapOf(
                                "name" to NameFmt.title(d.name.trim()),
                                "nik" to d.nik.trim(),
                                "birthDate" to (validBirth(d.birth) ?: d.birth.trim()),
                                "birthPlace" to d.birthPlace.trim(),
                                "gender" to d.gender,
                                "address" to d.address.trim(),
                                "phone" to d.phone.trim(),
                                "ktpBase64" to ktpBase64
                            )
                        )
                        showDaftar = false
                        floatingNotice("Karyawan manual ${d.name} dikirim ke HR untuk dilengkapi.")
                        reloadTick++
                    } catch (e: Exception) {
                        daftarMsg = e.message ?: "Pendaftaran gagal dikirim."
                    } finally { daftarBusy = false }
                }
            }
        )
    }
}

@Composable
private fun ScPersonCard(
    p: ScPerson,
    nowMinutes: Int,
    busyKey: String?,
    onMasuk: () -> Unit,
    onPulang: () -> Unit,
    onIzin: () -> Unit
) {
    val startM = mnt(p.scheduleStart)
    val endM = mnt(p.scheduleEnd)
    val shiftNow = effectiveShiftMinute(p.scheduleStart, p.scheduleEnd, nowMinutes)
    val endEffective = if (startM != null && endM != null && endM <= startM) endM + 1440 else endM
    val masukOpen = startM != null && shiftNow >= startM - 60
    val pulangOpen = endEffective != null && shiftNow >= endEffective - 5
    val masukBusy = busyKey == "${p.uid}|masuk"
    val pulangBusy = busyKey == "${p.uid}|pulang"

    Card(
        colors = CardDefaults.cardColors(containerColor = Color.White),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, Line)
    ) {
        Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(p.name, color = Navy, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    Text(
                        listOf(p.divisi, p.position).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "—" },
                        color = Muted, style = MaterialTheme.typography.bodySmall
                    )
                }
                StatusChip(p.statusLabel)
            }
            Text(
                if (p.workDay) "Jadwal shift: ${p.scheduleStart} – ${p.scheduleEnd}" + (if (p.shiftLabel != "normal") " (${p.shiftLabel})" else "")
                else "Bukan hari kerja untuk jadwal ini (jadwal ${p.scheduleStart} – ${p.scheduleEnd})",
                color = Muted, style = MaterialTheme.typography.bodySmall
            )
            if (p.izinTerlambat) Text("Izin datang terlambat disetujui HR untuk hari ini.", color = Color(0xFFB7791F), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                // Toggle MASUK
                Column(Modifier.weight(1f).background(Color(0xFFF8F7F2), RoundedCornerShape(12.dp)).padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("MASUK", color = Muted, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
                    Switch(
                        checked = p.masuk != null,
                        onCheckedChange = { if (it) onMasuk() },
                        enabled = p.masuk == null && masukOpen && !masukBusy,
                        colors = SwitchDefaults.colors(checkedTrackColor = Teal)
                    )
                    Text(
                        when {
                            p.masuk != null -> "Tercatat ${p.masuk.waktu}" + (if (p.masuk.oleh.isNotBlank()) " · ${p.masuk.oleh}" else "")
                            masukOpen -> "Terbuka — tekan saat karyawan hadir"
                            startM != null -> "Terkunci · terbuka pukul ${jam(startM - 60)} (1 jam sebelum jadwal)"
                            else -> "Jadwal belum valid"
                        },
                        color = if (p.masuk != null) Teal else Muted,
                        style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold
                    )
                }
                // Toggle PULANG
                Column(Modifier.weight(1f).background(Color(0xFFF8F7F2), RoundedCornerShape(12.dp)).padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("PULANG", color = Muted, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
                        if (p.pulang?.lembur == "ya") {
                            Surface(color = Color(0xFFFFF4D6), shape = RoundedCornerShape(7.dp)) {
                                Text("Lembur", color = Color(0xFFB7791F), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                            }
                        }
                    }
                    Switch(
                        checked = p.pulang != null,
                        onCheckedChange = { if (it) onPulang() },
                        enabled = p.pulang == null && pulangOpen && !pulangBusy,
                        colors = SwitchDefaults.colors(checkedTrackColor = Teal)
                    )
                    Text(
                        when {
                            p.pulang != null -> "Tercatat ${p.pulang.waktu}" + (if (p.pulang.oleh.isNotBlank()) " · ${p.pulang.oleh}" else "")
                            pulangOpen -> "Terbuka — tetap tersedia sampai dicatat"
                            endM != null -> "Terkunci · terbuka pukul ${jam(endM - 5)} (5 menit sebelum jadwal)"
                            else -> "Jadwal belum valid"
                        },
                        color = if (p.pulang != null) Teal else Muted,
                        style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold
                    )
                }
            }
            OutlinedButton(onClick = onIzin, enabled = busyKey == null, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
                Icon(painterResource(R.drawable.leave_request), null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Ajukan Izin untuk ${p.name.split(" ").firstOrNull() ?: "karyawan"}", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** Dialog pengajuan izin untuk karyawan manual (kamera + lampiran foto). */
@Composable
private fun IzinManualDialog(
    emp: Employee,
    target: ScPerson,
    onSubmit: (category: String, tanggal: String, jam: String, alasan: String, fotos: List<ByteArray>) -> Unit,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    var kategori by remember { mutableStateOf("Datang Terlambat") }
    var tanggal by remember { mutableStateOf(LocalDate.now(Config.ZONE).toString()) }
    var jam by remember { mutableStateOf("") }
    var alasan by remember { mutableStateOf("") }
    var fotos by remember { mutableStateOf<List<ByteArray>>(emptyList()) }
    var camUri by remember { mutableStateOf<Uri?>(null) }
    var pesan by remember { mutableStateOf<String?>(null) }

    fun simpan(b: Bitmap?) {
        if (b == null) { pesan = "Gambar tidak dapat dibaca. Coba lagi."; return }
        if (fotos.size >= 3) { pesan = "Maksimal 3 lampiran foto."; return }
        fotos = fotos + PhotoStorage.toJpeg(b, 1280, 80)
        pesan = null
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) simpan(camUri?.let { ImageUtil.decodeUri(ctx, it) })
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) simpan(ImageUtil.decodeUri(ctx, uri))
    }
    fun takePhoto() {
        val f = File(ctx.cacheDir, "izin_${System.currentTimeMillis()}.jpg")
        val u = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
        camUri = u
        camera.launch(u)
    }

    val perluJam = kategori != "Tidak Masuk"
    val ok = alasan.isNotBlank() && (!perluJam || mnt(jam.trim()) != null) && tanggal.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.fillMaxWidth(0.96f),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text("Izin untuk ${target.name}", color = Navy, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Datang Terlambat", "Pulang Cepat", "Izin Keluar Sementara", "Tidak Masuk").forEach { k ->
                        FilterChip(selected = kategori == k, onClick = { kategori = k }, label = { Text(k) })
                    }
                }
                AppDateField(value = tanggal, onValueChange = { tanggal = it }, label = "Tanggal izin", minDate = LocalDate.now(Config.ZONE).minusDays(7))
                if (perluJam) OutlinedTextField(
                    jam, { jam = it.take(5) }, label = { Text(if (kategori == "Izin Keluar Sementara") "Jam keluar (HH:mm)" else "Jam (HH:mm)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)
                )
                OutlinedTextField(
                    alasan, { alasan = it.take(500) }, label = { Text("Alasan") }, minLines = 2,
                    modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton({ takePhoto() }, enabled = fotos.size < 3, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                        Icon(painterResource(R.drawable.ic_camera), null, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text("Foto")
                    }
                    OutlinedButton({ gallery.launch("image/*") }, enabled = fotos.size < 3, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                        Icon(painterResource(R.drawable.ic_gallery), null, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text("Galeri")
                    }
                }
                if (fotos.isNotEmpty()) Text("${fotos.size} lampiran foto siap dikirim.", color = Teal, style = MaterialTheme.typography.bodySmall)
                Text("Izin dikirim ke antrean HR dengan keterangan \"Dibuatkan oleh Security\".", color = Muted, style = MaterialTheme.typography.bodySmall)
                pesan?.let { Text(it, color = Color(0xFFB42318), style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(enabled = ok, onClick = { onSubmit(kategori, tanggal.trim(), jam.trim(), alasan.trim(), fotos) }) { Text("Kirim ke HR") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } }
    )
}
