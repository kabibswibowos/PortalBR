package com.belgindo.portal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import kotlinx.coroutines.launch
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject

@Composable
fun TombolKehadiranTim() {
    var buka by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { buka = true }, modifier = Modifier.fillMaxWidth()) {
        Text("Kehadiran Tim Hari Ini", fontWeight = FontWeight.SemiBold)
    }
    if (!buka) return
    var rows by remember { mutableStateOf<List<JSONObject>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        try {
            val a = Api.call("kehadiran_tim").optJSONArray("rows")
            rows = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "Gagal memuat" }
    }
    var pilih by remember { mutableStateOf<JSONObject?>(null) }
    pilih?.let { FormBuatkanIzin(it) { pilih = null } }
    AlertDialog(
        onDismissRequest = { buka = false },
        confirmButton = { TextButton(onClick = { buka = false }) { Text("Tutup") } },
        title = { Text("Kehadiran Tim", color = Navy, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val data = rows
                if (error != null) Text(error!!, color = Muted)
                else if (data == null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Teal)
                else {
                    val hadir = data.count { it.optBoolean("hadir") }
                    Text("Ketuk nama untuk buatkan izin.", color = Muted)
                    Text("Hadir $hadir, belum/tidak hadir ${data.size - hadir}", color = Muted)
                    data.forEach {
                        Row(Modifier.fillMaxWidth().clickable { pilih = it }.padding(vertical = 6.dp)) {
                            Text(it.optString("name"), Modifier.weight(1f))
                            Text(it.optString("status"), color = if (it.optBoolean("hadir")) Teal else Muted)
                        }
                    }
                }
            }
        }
    )
}

@Composable
private fun FormBuatkanIzin(orang: JSONObject, tutup: () -> Unit) {
    var jenis by remember { mutableStateOf("Datang Terlambat") }
    var jam by remember { mutableStateOf("") }
    var sampai by remember { mutableStateOf("") }
    var alasan by remember { mutableStateOf("") }
    var pesan by remember { mutableStateOf("") }
    var sibuk by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = tutup,
        title = { Text("Izin untuk ${orang.optString("name")}") },
        text = {
            Column {
                listOf("Datang Terlambat", "Pulang Cepat", "Izin Keluar Sementara").forEach {
                    TextButton(onClick = { jenis = it }) { Text((if (jenis == it) "● " else "○ ") + it) }
                }
                OutlinedTextField(jam, { jam = it }, label = { Text("Jam (HH:mm)") })
                if (jenis == "Izin Keluar Sementara") OutlinedTextField(sampai, { sampai = it }, label = { Text("Kembali (HH:mm)") })
                OutlinedTextField(alasan, { alasan = it }, label = { Text("Alasan") })
                if (pesan.isNotEmpty()) Text(pesan)
            }
        },
        confirmButton = {
            TextButton(enabled = !sibuk && alasan.isNotBlank() && jam.isNotBlank(), onClick = {
                sibuk = true
                scope.launch {
                    try {
                        Api.call("buatkan_izin", JSONObject().put("uid", orang.getString("uid")).put("jenis", jenis)
                            .put("jam", jam).put("sampai", sampai).put("reason", alasan))
                        tutup()
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { pesan = e.message ?: "Gagal mengirim" }
                    finally { sibuk = false }
                }
            }) { Text("Kirim ke HR") }
        },
        dismissButton = { TextButton(onClick = tutup) { Text("Batal") } }
    )
}
