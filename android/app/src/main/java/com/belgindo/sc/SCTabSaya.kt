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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import java.io.File
import java.time.LocalDate

/** Kartu kehadiran hari ini milik security (masuk/pulang + terlambat). */
@Composable
private fun KehadiranHariIni(today: DocumentSnapshot?, workStart: String) {
    val inTs = today?.getTimestamp("checkIn.ts")
    val outTs = today?.getTimestamp("checkOut.ts")
    Card(
        colors = CardDefaults.cardColors(containerColor = Color.White),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, Line)
    ) {
        Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AttendanceTime("MASUK", inTs?.let { Repo.fmt(it) } ?: "—", Modifier.weight(1f))
                AttendanceTime("PULANG", outTs?.let { Repo.fmt(it) } ?: "—", Modifier.weight(1f))
            }
            if (inTs != null) {
                val l = Repo.lateMinutes(inTs, workStart)
                if (l > 0) Text("Terlambat $l menit", color = Color(0xFFB42318), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/**
 * Tab Saya: profil ringkas security (nama, divisi, foto, status), absen sendiri
 * (wajah + GPS), izin & cuti miliknya sendiri dengan riwayat ringkas.
 */
@Composable
internal fun SayaTab(
    emp: Employee,
    today: DocumentSnapshot?,
    history: List<DayRecord>,
    permissions: List<PermissionRecord>,
    onIn: () -> Unit,
    onOut: () -> Unit,
    onRequest: (String, String, String, String, String, String?, List<ByteArray>) -> Unit,
    onLogout: () -> Unit
) {
    val ctx = LocalContext.current
    var showIzin by remember { mutableStateOf(false) }
    var masterPhotoUrl by remember(emp.masterPhoto) { mutableStateOf<String?>(null) }
    LaunchedEffect(emp.uid, emp.masterPhoto) {
        masterPhotoUrl = if (emp.masterPhoto.isNotBlank()) runCatching { Repo.myMasterPhotoUrl() }.getOrNull() else null
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Profil ringkas: tanpa NIK, alamat, telepon, dan kontak darurat.
        Card(
            colors = CardDefaults.cardColors(containerColor = Color.White),
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, Line)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!masterPhotoUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = masterPhotoUrl,
                        contentDescription = "Foto profil ${emp.name}",
                        modifier = Modifier.width(92.dp).aspectRatio(3f / 4f).clip(RoundedCornerShape(10.dp)),
                        contentScale = ContentScale.Crop,
                        placeholder = painterResource(R.drawable.employee_profile),
                        error = painterResource(R.drawable.employee_profile)
                    )
                } else {
                    Surface(
                        modifier = Modifier.width(92.dp).aspectRatio(3f / 4f),
                        color = Teal,
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(emp.name.take(1).uppercase(), color = Color.White, style = MaterialTheme.typography.headlineLarge)
                        }
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(emp.name.ifBlank { "Petugas Security" }, color = Navy, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 2)
                    IdCardField("Jabatan", emp.position.ifBlank { "Security" })
                    IdCardField("Divisi", emp.workArea.ifBlank { emp.position })
                    IdCardField("ID", emp.employeeId.ifBlank { "Belum diterbitkan" })
                    Surface(color = Color(0xFFE7F5F2), shape = RoundedCornerShape(8.dp)) {
                        Text(
                            "Status: ${if (emp.active) "Aktif" else emp.status}",
                            color = Teal, fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }

        Text("ABSEN SAYA", color = Teal, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        KehadiranHariIni(today, WorkSchedule.startTime(LocalDate.now(Config.ZONE), emp.workStart, emp.shiftLabel))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onIn, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Teal)) { Text("ABSEN MASUK") }
            Button(onClick = onOut, enabled = today?.getTimestamp("checkIn.ts") != null, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Teal)) { Text("ABSEN PULANG") }
        }

        Button(
            onClick = { showIzin = true },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Teal),
            shape = RoundedCornerShape(12.dp)
        ) { Text("PENGAJUAN IZIN / CUTI SAYA", fontWeight = FontWeight.Bold) }

        Text("RIWAYAT IZIN & CUTI SAYA", color = Teal, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        if (permissions.isEmpty()) Text("Belum ada pengajuan izin.", color = Muted)
        permissions.take(15).forEach { a ->
            BarisRiwayat("${a.category} ${a.date}", a.status.uppercase()) {
                Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${a.category}${if (a.leaveType.isNotBlank()) " · ${a.leaveType}" else ""} · ${a.date}${if (a.endDate != a.date) " – ${a.endDate}" else ""}", color = Navy, fontWeight = FontWeight.Bold)
                    Text(
                        when (a.status) {
                            "pending" -> "MENUNGGU PERSETUJUAN HR"
                            "cancelled" -> "DIBATALKAN"
                            else -> a.status.uppercase()
                        },
                        color = when (a.status) {
                            "approved" -> Teal
                            "rejected", "cancelled" -> Color(0xFFB42318)
                            else -> Color(0xFFB7791F)
                        }, fontWeight = FontWeight.SemiBold
                    )
                    if (!a.requestedTime.isNullOrBlank()) Text("Waktu diminta: ${a.requestedTime} WIB", color = Muted)
                    Text(a.reason, color = Ink)
                }
            }
        }

        Text("RIWAYAT ABSENSI SAYA", color = Teal, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        val hariIni = LocalDate.now(Config.ZONE).toString()
        val ringkas = history.filter { it.date != hariIni }.take(10)
        if (ringkas.isEmpty()) Text("Belum ada riwayat.", color = Muted)
        ringkas.forEach { day ->
            BarisRiwayat(day.date, "${day.inTime ?: "—"} → ${day.outTime ?: "—"}") {
                Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(day.date, color = Navy, fontWeight = FontWeight.SemiBold)
                        if (day.lateMinutes > 0) Text("Terlambat ${day.lateMinutes} menit", color = Color(0xFF9E3A38), style = MaterialTheme.typography.bodySmall)
                        if (day.keterangan.isNotBlank()) Text(day.keterangan, color = Navy, style = MaterialTheme.typography.bodySmall)
                        if (day.outTime == null) Text("Belum ada absen pulang", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Text("${day.inTime ?: "—"} → ${day.outTime ?: "—"}", color = Ink)
                }
            }
        }

        OutlinedButton(
            onClick = onLogout,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp)
        ) { Text("Keluar", color = Color(0xFFB42318)) }
    }

    if (showIzin) UnifiedIzinDialog(
        onDismiss = { showIzin = false },
        onSubmit = { category, leaveType, startDate, endDate, reason, requestedTime, photos ->
            showIzin = false
            onRequest(category, leaveType, startDate, endDate, reason, requestedTime, photos)
        }
    )
}

/** Dialog pengajuan izin/cuti milik security sendiri (kategori, tanggal, jam, alasan, foto). */
@Composable
private fun UnifiedIzinDialog(
    onDismiss: () -> Unit,
    onSubmit: (String, String, String, String, String, String?, List<ByteArray>) -> Unit
) {
    val ctx = LocalContext.current
    var kategori by remember { mutableStateOf("Tidak Masuk") }
    var leaveType by remember { mutableStateOf("Tahunan") }
    var startDate by remember { mutableStateOf(LocalDate.now(Config.ZONE).toString()) }
    var endDate by remember { mutableStateOf(LocalDate.now(Config.ZONE).toString()) }
    var jam by remember { mutableStateOf("") }
    var alasan by remember { mutableStateOf("") }
    var fotos by remember { mutableStateOf<List<ByteArray>>(emptyList()) }
    var camUri by remember { mutableStateOf<Uri?>(null) }
    var pesan by remember { mutableStateOf<String?>(null) }

    val kategoriList = listOf("Tidak Masuk", "Izin Keluar Sementara", "Pulang Cepat", "Datang Terlambat", "Cuti")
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

    val tanggalValid = startDate.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) && endDate.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) && endDate >= startDate
    val perluJam = kategori != "Tidak Masuk" && kategori != "Cuti"
    val ok = alasan.isNotBlank() && tanggalValid && (!perluJam || jam.trim().isNotBlank())

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.fillMaxWidth(0.96f),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text("Pengajuan Izin / Cuti", color = Navy, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    kategoriList.forEach { k ->
                        FilterChip(selected = kategori == k, onClick = { kategori = k }, label = { Text(k) })
                    }
                }
                if (kategori == "Cuti") {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Tahunan", "Melahirkan", "Menikah", "Keluarga Meninggal", "Lainnya").forEach { t ->
                            FilterChip(selected = leaveType == t, onClick = { leaveType = t }, label = { Text(t) })
                        }
                    }
                }
                AppDateField(value = startDate, onValueChange = { startDate = it; if (endDate < it) endDate = it }, label = "Mulai tanggal")
                AppDateField(value = endDate, onValueChange = { endDate = it }, label = "Sampai tanggal", minDate = runCatching { LocalDate.parse(startDate) }.getOrNull())
                if (perluJam) OutlinedTextField(
                    jam, { jam = it.take(5) }, label = { Text("Jam (HH:mm)") },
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
                pesan?.let { Text(it, color = Color(0xFFB42318), style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = ok,
                onClick = { onSubmit(kategori, if (kategori == "Cuti") leaveType else "", startDate.trim(), endDate.trim(), alasan.trim(), jam.trim().ifBlank { null }, fotos) }
            ) { Text("Kirim ke HR") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } }
    )
}
