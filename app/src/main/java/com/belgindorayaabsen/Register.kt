package com.belgindorayaabsen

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File
import java.time.LocalDate

/** Isian pendaftaran. Sebagian besar terisi dari pindai KTP. birth berformat dd/MM/yyyy; address = satu kolom 5 baris. */
internal data class Draft(
    val name: String = "", val phone: String = "", val address: String = "", val birth: String = "",
    val nik: String = "", val birthPlace: String = "", val gender: String = "", val religion: String = "",
    val nikConfirmed: Boolean = false
)

/** Tanggal lahir yang masuk akal: ada, bukan masa depan, tahun >= 1900. Mengembalikan yyyy-MM-dd atau null. */
internal fun validBirth(text: String): String? {
    val iso = normBirth(text) ?: return null
    val d = try { LocalDate.parse(iso) } catch (e: Exception) { return null }
    return if (d.year >= 1900 && !d.isAfter(LocalDate.now(Config.ZONE))) iso else null
}

@Composable
private fun SectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, Line), modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, color = Teal, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun F(
    label: String, value: String, onChange: (String) -> Unit,
    keyboard: KeyboardType = KeyboardType.Text, placeholder: String = ""
) {
    OutlinedTextField(
        value, onChange, label = { Text(label) }, placeholder = { if (placeholder.isNotEmpty()) Text(placeholder) },
        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard)
    )
}

@Composable
internal fun RegisterForm(
    d: Draft, set: (Draft) -> Unit, ktp: Bitmap?, ktpBusy: Boolean, ktpWarnings: List<String>, ktpRaw: String,
    onKtpPicked: (Bitmap) -> Unit, onSubmit: () -> Unit, onLogout: () -> Unit
) {
    val ctx = LocalContext.current
    var camUri by remember { mutableStateOf<Uri?>(null) }
    var readError by remember { mutableStateOf<String?>(null) }
    var showRaw by remember { mutableStateOf(false) }
    fun deliver(b: Bitmap?) {
        if (b == null) readError = "Gambar tidak dapat dibaca. Coba lagi."
        else { readError = null; onKtpPicked(b) }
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
            set(d.copy(birth = "%02d/%02d/%04d".format(day, m + 1, y), nikConfirmed = false))
        }, init.year, init.monthValue - 1, init.dayOfMonth).apply {
            datePicker.maxDate = System.currentTimeMillis()
        }.show()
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
        if (d.phone.isBlank()) add("nomor telepon / WhatsApp")
    }
    val ok = missing.isEmpty() && !ktpBusy

    PageShell {
        BrandHeader()
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("Pendaftaran karyawan", color = Navy, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("Foto KTP Anda, lalu data diri terisi otomatis.", color = Muted)
        }

        SectionCard("LANGKAH 1 · FOTO KTP") {
            Text("Akun Google: ${Repo.user?.email ?: ""}", color = Muted, style = MaterialTheme.typography.bodySmall)
            if (ktp != null) {
                Image(
                    ktp.asImageBitmap(), contentDescription = "Foto KTP", contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 200.dp).background(Color(0xFFF1F5F8), RoundedCornerShape(12.dp))
                )
            }
            Text(
                "Letakkan KTP rata di tempat terang, tanpa silau, seluruh kartu masuk bingkai. Foto KTP dikirim bersama formulir untuk diperiksa HR.",
                color = Muted, style = MaterialTheme.typography.bodySmall
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    { takePhoto() }, enabled = !ktpBusy, modifier = Modifier.weight(1f).height(48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Teal), shape = RoundedCornerShape(12.dp)
                ) { Text(if (ktp == null) "Foto KTP" else "Foto ulang", fontWeight = FontWeight.Bold) }
                OutlinedButton({ gallery.launch("image/*") }, enabled = !ktpBusy, modifier = Modifier.weight(1f).height(48.dp), shape = RoundedCornerShape(12.dp)) {
                    Text("Pilih dari galeri", color = Navy)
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
        }

        SectionCard("LANGKAH 2 · DATA DIRI") {
            F("NIK (16 digit)", d.nik, { set(d.copy(nik = it.filter { c -> c.isDigit() }.take(16), nikConfirmed = false)) }, KeyboardType.Number)
            if (nikMismatch) {
                Surface(color = AmberPale, shape = RoundedCornerShape(12.dp)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Tanggal lahir di dalam NIK tidak cocok dengan tanggal lahir yang diisi. Periksa NIK atau tanggal lahir.", color = Ink, style = MaterialTheme.typography.bodySmall)
                        Row(Modifier.clickable { set(d.copy(nikConfirmed = !d.nikConfirmed)) }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(d.nikConfirmed, { set(d.copy(nikConfirmed = it)) }, colors = CheckboxDefaults.colors(checkedColor = Teal))
                            Text("NIK sudah saya periksa dan sesuai KTP fisik", color = Ink, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            F("Nama lengkap", d.name, { set(d.copy(name = NameFmt.title(it))) })
            F("Tempat lahir", d.birthPlace, { set(d.copy(birthPlace = it.uppercase())) })
            MaskedField(
                value = d.birth, onValueChange = { set(d.copy(birth = it, nikConfirmed = false)) }, mask = "##/##/####",
                label = "Tanggal lahir", placeholder = "dd/mm/yyyy", modifier = Modifier.fillMaxWidth(),
                trailingIcon = { TextButton({ pickDate() }) { Text("Kalender", color = Teal, fontWeight = FontWeight.Bold) } }
            )
            Text("Jenis kelamin", color = Muted, style = MaterialTheme.typography.labelMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (g in listOf("LAKI-LAKI", "PEREMPUAN")) {
                    val sel = d.gender == g
                    Box(
                        Modifier.weight(1f).height(44.dp).background(if (sel) Teal else Color(0xFFF1F5F8), RoundedCornerShape(12.dp))
                            .clickable { set(d.copy(gender = g)) },
                        contentAlignment = Alignment.Center
                    ) { Text(g, color = if (sel) Color.White else Navy, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall) }
                }
            }
            F("Agama", d.religion, { set(d.copy(religion = it.uppercase())) })
            OutlinedTextField(
                d.address, { set(d.copy(address = it.uppercase())) }, label = { Text("Alamat (sesuai KTP)") },
                placeholder = { Text("Alamat\nRT/RW\nKel/Desa\nKecamatan\nKabupaten/Kota, Provinsi") },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), minLines = 5, maxLines = 5
            )
            F("Nomor telepon / WhatsApp aktif", d.phone, { set(d.copy(phone = it.filter { c -> c.isDigit() || c == '+' }.take(16))) }, KeyboardType.Phone, "08xxxxxxxxxx")
            Surface(color = Color(0xFFF1F5F8), shape = RoundedCornerShape(12.dp)) {
                Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("JABATAN", color = Muted, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    Text("Ditentukan oleh HR", color = Navy, fontWeight = FontWeight.SemiBold)
                    Text("Jabatan akan diisi setelah pengajuan Anda ditinjau.", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (missing.isNotEmpty()) Text("Lengkapi: ${missing.joinToString(", ")}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            Text("Tahap ini hanya mengirim data identitas dan KTP untuk pemeriksaan HR. Persetujuan dan pendaftaran wajah baru diminta jika HR mengundang Anda.", color = Muted, style = MaterialTheme.typography.bodySmall)
            Button(onSubmit, enabled = ok, modifier = Modifier.fillMaxWidth().height(52.dp), colors = ButtonDefaults.buttonColors(containerColor = Teal), shape = RoundedCornerShape(12.dp)) {
                Text("Kirim pendaftaran", fontWeight = FontWeight.Bold)
            }
            OutlinedButton(onLogout, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) { Text("Keluar") }
        }
    }

    if (showRaw) AlertDialog(
        onDismissRequest = { showRaw = false }, title = { Text("Teks yang terbaca") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(ktpRaw, style = MaterialTheme.typography.bodySmall) } },
        confirmButton = { TextButton({ showRaw = false }) { Text("Tutup") } }
    )
}
