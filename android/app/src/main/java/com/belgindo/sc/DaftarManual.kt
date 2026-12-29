package com.belgindo.sc

import android.app.DatePickerDialog
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.launch

/** Isian pendaftaran karyawan absensi manual (dipindai dari KTP). birth berformat dd/MM/yyyy. */
internal data class ManualDraft(
    val name: String = "",
    val phone: String = "",
    val address: String = "",
    val birth: String = "",
    val nik: String = "",
    val birthPlace: String = "",
    val gender: String = "",
    val nikConfirmed: Boolean = false
)

/** Terima 17-08-1990, 17/08/1990, atau 1990-08-17; kembalikan yyyy-MM-dd atau null. */
internal fun normBirth(s: String): String? {
    val t = s.trim().replace('/', '-').replace('.', '-')
    val p = t.split('-')
    if (p.size != 3) return null
    return try {
        if (p[0].length == 4) LocalDate.of(p[0].toInt(), p[1].toInt(), p[2].toInt()).toString()
        else LocalDate.of(p[2].toInt(), p[1].toInt(), p[0].toInt()).toString()
    } catch (e: Exception) { null }
}

/** Tanggal lahir yang masuk akal: ada, bukan masa depan, tahun >= 1900. Mengembalikan yyyy-MM-dd atau null. */
internal fun validBirth(text: String): String? {
    val iso = normBirth(text) ?: return null
    val d = try { LocalDate.parse(iso) } catch (e: Exception) { return null }
    return if (d.year >= 1900 && !d.isAfter(LocalDate.now(Config.ZONE))) iso else null
}

internal fun ageFromBirth(value: String, today: LocalDate = LocalDate.now(Config.ZONE)): Int? {
    val iso = normBirth(value) ?: return null
    return runCatching {
        val born = LocalDate.parse(iso)
        if (born.isAfter(today)) null else java.time.Period.between(born, today).years
    }.getOrNull()
}

@Composable
private fun DMField(
    label: String, value: String, onChange: (String) -> Unit,
    keyboard: KeyboardType = KeyboardType.Text, placeholder: String = ""
) {
    OutlinedTextField(
        value, onChange, label = { Text(label) }, placeholder = { if (placeholder.isNotEmpty()) Text(placeholder) },
        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard)
    )
}

/**
 * Dialog pendaftaran karyawan manual oleh Security: pindai KTP (OCR di perangkat),
 * periksa isian, kirim ke server. Karyawan baru masuk ke daftar tunggu HR.
 */
@Composable
internal fun DaftarManualDialog(
    busy: Boolean,
    message: String?,
    onSubmit: (ManualDraft, Bitmap) -> Unit,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var d by remember { mutableStateOf(ManualDraft()) }
    var ktp by remember { mutableStateOf<Bitmap?>(null) }
    var ktpBusy by remember { mutableStateOf(false) }
    var ktpWarnings by remember { mutableStateOf<List<String>>(emptyList()) }
    var ktpRaw by remember { mutableStateOf("") }
    var showRaw by remember { mutableStateOf(false) }
    var readError by remember { mutableStateOf<String?>(null) }
    var camUri by remember { mutableStateOf<Uri?>(null) }

    fun onKtpPicked(bmp: Bitmap) = scope.launch {
        ktpBusy = true
        readError = null
        ktp = bmp // tampilkan langsung foto yang dipilih; diganti versi tegak bila OCR berhasil
        try {
            val res = KtpScanner.scan(bmp)
            val k = res.data
            ktp = res.upright
            ktpWarnings = k.warnings
            ktpRaw = res.rawText
            d = d.copy(
                nik = k.nik.ifBlank { d.nik },
                name = if (k.name.isNotBlank()) NameFmt.title(k.name) else d.name,
                birthPlace = k.birthPlace.ifBlank { d.birthPlace },
                birth = if (k.birthDate.isNotBlank()) k.birthDate.replace('-', '/') else d.birth,
                gender = k.gender.ifBlank { d.gender },
                address = k.addressBlock().ifBlank { d.address },
                nikConfirmed = false
            )
        } catch (e: Exception) {
            ktpWarnings = listOf("Gagal membaca KTP otomatis (${e.message}). Isi data secara manual.")
        } finally { ktpBusy = false }
    }

    fun deliver(b: Bitmap?) {
        if (b == null) readError = "Gambar tidak dapat dibaca. Coba lagi."
        else onKtpPicked(b)
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) deliver(camUri?.let { ImageUtil.decodeUri(ctx, it) })
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) deliver(ImageUtil.decodeUri(ctx, uri))
    }
    fun takePhoto() {
        val f = File(ctx.cacheDir, "ktp_${System.currentTimeMillis()}.jpg")
        val u = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
        camUri = u
        camera.launch(u)
    }
    fun pickDate() {
        val init = validBirth(d.birth)?.let { LocalDate.parse(it) } ?: LocalDate.of(1990, 1, 1)
        DatePickerDialog(ctx, { _, y, m, day ->
            d = d.copy(birth = "%02d/%02d/%04d".format(day, m + 1, y), nikConfirmed = false)
        }, init.year, init.monthValue - 1, init.dayOfMonth).apply {
            datePicker.maxDate = System.currentTimeMillis()
        }.showWide()
    }

    val birthIso = validBirth(d.birth)
    val birthDmy = birthIso?.split("-")?.let { "${it[2]}-${it[1]}-${it[0]}" }
    val nikLen = d.nik.length == 16
    val nikMismatch = nikLen && birthDmy != null && !KtpParser.nikMatchesBirth(d.nik, birthDmy)
    val missing = buildList {
        if (ktp == null) add("foto KTP")
        if (!nikLen) add("NIK 16 digit")
        if (nikMismatch && !d.nikConfirmed) add("konfirmasi NIK")
        if (d.name.isBlank()) add("nama lengkap")
        if (birthIso == null) add("tanggal lahir (dd/mm/yyyy)")
        if (d.address.isBlank()) add("alamat")
    }
    val ok = missing.isEmpty() && !ktpBusy && !busy

    AlertDialog(
        onDismissRequest = { if (!busy && !ktpBusy) onDismiss() },
        modifier = Modifier.fillMaxWidth(0.96f),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text("Daftarkan Karyawan Manual", color = Navy, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Karyawan tanpa HP dicatat lewat pindai KTP. Data masuk ke daftar tunggu HR untuk dilengkapi jabatan dan jadwal kerja.",
                    color = Muted, style = MaterialTheme.typography.bodySmall
                )
                val ktpBmp = ktp
                if (ktpBmp != null) {
                    Image(
                        ktpBmp.asImageBitmap(), contentDescription = "Foto KTP", contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp).background(Color(0xFFF1F5F8), RoundedCornerShape(12.dp))
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        { takePhoto() }, enabled = !ktpBusy && !busy, modifier = Modifier.weight(1f).height(46.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Teal), shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(painterResource(R.drawable.ic_camera), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (ktp == null) "Foto KTP" else "Foto ulang", fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton({ gallery.launch("image/*") }, enabled = !ktpBusy && !busy, modifier = Modifier.weight(1f).height(46.dp), shape = RoundedCornerShape(12.dp)) {
                        Icon(painterResource(R.drawable.ic_gallery), contentDescription = null, modifier = Modifier.size(18.dp), tint = Navy)
                        Spacer(Modifier.width(6.dp))
                        Text("Galeri", color = Navy)
                    }
                }
                if (ktpBusy) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = Teal, strokeWidth = 2.dp)
                    Text("Membaca KTP...", color = Ink)
                }
                readError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (ktpWarnings.isNotEmpty()) {
                    Surface(color = AmberPale, shape = RoundedCornerShape(12.dp)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            ktpWarnings.forEach { Text("• $it", color = Ink, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
                if (ktpRaw.isNotBlank()) TextButton({ showRaw = true }) { Text("Lihat teks yang terbaca dari KTP", color = Muted) }

                DMField("NIK (16 digit)", d.nik, { d = d.copy(nik = it.filter { c -> c.isDigit() }.take(16), nikConfirmed = false) }, KeyboardType.Number)
                if (nikMismatch) {
                    Surface(color = AmberPale, shape = RoundedCornerShape(12.dp)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Tanggal lahir di dalam NIK tidak cocok dengan tanggal lahir yang diisi. Periksa NIK atau tanggal lahir.", color = Ink, style = MaterialTheme.typography.bodySmall)
                            Row(Modifier.clickable { d = d.copy(nikConfirmed = !d.nikConfirmed) }, verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(d.nikConfirmed, { d = d.copy(nikConfirmed = it) }, colors = CheckboxDefaults.colors(checkedColor = Teal))
                                Text("NIK sudah saya periksa dan sesuai KTP fisik", color = Ink, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                DMField("Nama lengkap", d.name, { d = d.copy(name = NameFmt.title(it)) })
                DMField("Tempat lahir", d.birthPlace, { d = d.copy(birthPlace = it.uppercase()) })
                MaskedField(
                    value = d.birth, onValueChange = { d = d.copy(birth = it, nikConfirmed = false) }, mask = "##/##/####",
                    label = "Tanggal lahir", placeholder = "dd/mm/yyyy", modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        IconButton(onClick = { pickDate() }) {
                            Image(
                                painter = painterResource(R.drawable.calendar_schedule),
                                contentDescription = "Pilih tanggal",
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                )
                Text("Umur: ${ageFromBirth(d.birth)?.let { "$it tahun" } ?: "Belum tersedia"}", color = Muted, style = MaterialTheme.typography.bodySmall)
                Text("Jenis kelamin", color = Muted, style = MaterialTheme.typography.labelMedium)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (g in listOf("LAKI-LAKI", "PEREMPUAN")) {
                        val sel = d.gender == g
                        Box(
                            Modifier.weight(1f).height(44.dp).background(if (sel) Teal else Color(0xFFF1F5F8), RoundedCornerShape(12.dp))
                                .clickable { d = d.copy(gender = g) },
                            contentAlignment = Alignment.Center
                        ) { Text(g, color = if (sel) Color.White else Navy, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall) }
                    }
                }
                OutlinedTextField(
                    d.address, { d = d.copy(address = it.uppercase()) }, label = { Text("Alamat (sesuai KTP)") },
                    modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), minLines = 3, maxLines = 5
                )
                DMField("Nomor telepon (opsional)", d.phone, { d = d.copy(phone = it.filter { c -> c.isDigit() || c == '+' }.take(16)) }, KeyboardType.Phone, "08xxxxxxxxxx")
                if (missing.isNotEmpty()) Text("Lengkapi: ${missing.joinToString(", ")}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                message?.let { Text(it, color = Teal, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton({ val bmp = ktp; if (bmp != null) onSubmit(d, bmp) }, enabled = ok) { Text(if (busy) "Mengirim…" else "Kirim ke HR") }
        },
        dismissButton = {
            TextButton({ if (!busy) onDismiss() }, enabled = !busy) { Text("Batal") }
        }
    )

    if (showRaw) AlertDialog(
        onDismissRequest = { showRaw = false }, title = { Text("Teks yang terbaca") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(ktpRaw, style = MaterialTheme.typography.bodySmall) } },
        confirmButton = { TextButton({ showRaw = false }) { Text("Tutup") } }
    )
}
