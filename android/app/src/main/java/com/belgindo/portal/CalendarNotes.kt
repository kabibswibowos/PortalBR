package com.belgindo.portal

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate

private data class Catatan(val id: String, val tanggal: String, val judul: String, val isi: String)

/** Catatan/rencana pribadi pada tanggal terpilih (tabel kalender_catatan). */
@Composable
fun CalendarNotes(date: LocalDate) {
    val bulan = date.toString().take(7)
    val scope = rememberCoroutineScope()
    var notes by remember(bulan) { mutableStateOf<List<Catatan>>(emptyList()) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    var editing by remember { mutableStateOf<Catatan?>(null) }

    LaunchedEffect(bulan, reload) {
        try {
            val arr = Api.call("catatan_daftar", JSONObject().put("bulan", bulan)).optJSONArray("rows")
            notes = (0 until (arr?.length() ?: 0)).map { i ->
                val o = arr!!.getJSONObject(i)
                Catatan(o.optString("id"), o.optString("tanggal"), o.optString("judul"), o.optString("isi"))
            }
            error = ""
        } catch (e: Exception) { error = "Catatan belum dapat dimuat." }
    }

    fun send(action: String, body: JSONObject) {
        busy = true
        scope.launch {
            try { Api.call(action, body); editing = null; reload++; error = "" }
            catch (e: Exception) { error = e.message ?: "Catatan gagal disimpan." }
            finally { busy = false }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        notes.filter { it.tanggal == date.toString() }.forEach { n ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(n.judul, color = Navy, fontWeight = FontWeight.SemiBold)
                    if (n.isi.isNotBlank()) Text(n.isi, color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { error = ""; editing = n }) { Text("Ubah") }
            }
        }
        TextButton(onClick = { error = ""; editing = Catatan("", date.toString(), "", "") }) { Text("+ Tambah catatan / rencana") }
        if (error.isNotBlank() && editing == null) Text(error, color = Muted, style = MaterialTheme.typography.bodySmall)
    }

    editing?.let { n ->
        var judul by remember(n) { mutableStateOf(n.judul) }
        var isi by remember(n) { mutableStateOf(n.isi) }
        AlertDialog(
            onDismissRequest = { if (!busy) editing = null },
            title = { Text(if (n.id.isEmpty()) "Catatan baru" else "Ubah catatan", color = Navy) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(judul, { judul = it.take(128) }, label = { Text("Judul") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(isi, { isi = it.take(2000) }, label = { Text("Isi catatan") }, minLines = 3, modifier = Modifier.fillMaxWidth())
                    if (error.isNotBlank()) Text(error, color = Muted, style = MaterialTheme.typography.bodySmall)
                    if (n.id.isNotEmpty()) TextButton(enabled = !busy, onClick = { send("catatan_hapus", JSONObject().put("id", n.id)) }) { Text("Hapus catatan") }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && judul.isNotBlank(), onClick = {
                    send("catatan_simpan", JSONObject().put("id", n.id).put("tanggal", n.tanggal).put("judul", judul.trim()).put("isi", isi.trim()))
                }) { Text("Simpan") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { editing = null }) { Text("Batal") } }
        )
    }
}
