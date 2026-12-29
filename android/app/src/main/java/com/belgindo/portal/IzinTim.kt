package com.belgindo.portal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
fun TombolIzinTim() {
    var buka by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { buka = true }, modifier = Modifier.fillMaxWidth()) { Text("Pengajuan Izin Tim") }
    if (!buka) return
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf(listOf<JSONObject>()) }
    var kabag by remember { mutableStateOf(false) }
    var pesan by remember { mutableStateOf("Memuat...") }
    var sibuk by remember { mutableStateOf(false) }
    fun muat(data: JSONObject) {
        sibuk = true
        scope.launch {
            try {
                val hasil = Api.call("izin_tim", data)
                val a = hasil.getJSONArray("rows")
                rows = (0 until a.length()).map { a.getJSONObject(it) }
                kabag = hasil.optBoolean("kabag")
                pesan = if (rows.isEmpty()) "Tidak ada pengajuan." else ""
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { pesan = e.message ?: "Gagal memuat" }
            finally { sibuk = false }
        }
    }
    LaunchedEffect(Unit) { muat(JSONObject()) }
    AlertDialog(
        onDismissRequest = { buka = false },
        confirmButton = { TextButton(onClick = { buka = false }) { Text("Tutup") } },
        title = { Text("Pengajuan Izin Tim") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (pesan.isNotEmpty()) Text(pesan)
                rows.forEach { r ->
                    Text("${r.optString("name")}: ${r.optString("category")} ${r.optString("date")}")
                    Row {
                        TextButton(enabled = !sibuk, onClick = { muat(JSONObject().put("id", r.getString("id")).put("setuju", true)) }) {
                            Text(if (kabag) "Setujui & teruskan ke HR" else "Setujui")
                        }
                        if (!kabag) TextButton(enabled = !sibuk, onClick = { muat(JSONObject().put("id", r.getString("id")).put("setuju", false)) }) { Text("Tolak") }
                    }
                }
            }
        }
    )
}

@Composable
fun PopupIzinMandor() {
    var antrean by remember { mutableStateOf(listOf<JSONObject>()) }
    var pesan by remember { mutableStateOf("") }
    var sibuk by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    suspend fun muat(data: JSONObject) {
        try {
            val hasil = Api.call("izin_tim", data)
            val a = hasil.getJSONArray("rows")
            antrean = if (hasil.optBoolean("kabag")) emptyList() else (0 until a.length()).map { a.getJSONObject(it) }
            pesan = ""
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { pesan = e.message ?: "Gagal memuat" }
    }
    LaunchedEffect(Unit) {
        while (true) { muat(JSONObject()); kotlinx.coroutines.delay(60_000) }
    }
    val r = antrean.firstOrNull() ?: return
    fun putuskan(setuju: Boolean) {
        sibuk = true
        scope.launch {
            try { muat(JSONObject().put("id", r.getString("id")).put("setuju", setuju)) }
            finally { sibuk = false }
        }
    }
    AlertDialog(
        onDismissRequest = { antrean = emptyList() },
        title = { Text("Persetujuan Izin") },
        text = { Text("${r.optString("name")}: ${r.optString("category")} ${r.optString("date")}\n$pesan") },
        confirmButton = { TextButton(enabled = !sibuk, onClick = { putuskan(true) }) { Text("Setuju") } },
        dismissButton = { TextButton(enabled = !sibuk, onClick = { putuskan(false) }) { Text("Tolak") } }
    )
}
