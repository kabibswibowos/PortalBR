package com.belgindo.portal

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Log percobaan absen hari ini, disimpan di HP (tanpa foto/data wajah). */
object AbsenLog {
    data class Entry(val time: String, val type: String, val message: String, val spoof: Double?, val face: Double?)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("absen_log", Context.MODE_PRIVATE)
    private fun today() = LocalDate.now(Config.ZONE).toString()

    private fun load(ctx: Context, uid: String): JSONArray {
        val o = runCatching { JSONObject(prefs(ctx).getString(uid, "") ?: "") }.getOrNull()
        return if (o?.optString("date") == today()) o.optJSONArray("rows") ?: JSONArray() else JSONArray()
    }

    fun add(ctx: Context, uid: String, type: String, message: String, spoof: Double? = null, face: Double? = null) {
        val rows = load(ctx, uid)
        val row = JSONObject()
            .put("time", LocalTime.now(Config.ZONE).format(DateTimeFormatter.ofPattern("HH:mm:ss")))
            .put("type", type).put("message", message)
        if (spoof != null && spoof.isFinite()) row.put("spoof", spoof)
        if (face != null && face.isFinite()) row.put("face", face)
        rows.put(row)
        while (rows.length() > 30) rows.remove(0)
        prefs(ctx).edit().putString(uid, JSONObject().put("date", today()).put("rows", rows).toString()).apply()
    }

    fun read(ctx: Context, uid: String): List<Entry> {
        val rows = load(ctx, uid)
        return (0 until rows.length()).map { i ->
            val o = rows.getJSONObject(i)
            Entry(o.optString("time"), o.optString("type"), o.optString("message"),
                if (o.has("spoof")) o.getDouble("spoof") else null,
                if (o.has("face")) o.getDouble("face") else null)
        }
    }
}

private fun angka(v: Double?) = v?.let { String.format(java.util.Locale.US, "%.3f", it) } ?: "—"

@Composable
fun AbsenLogDialog(uid: String, ctx: Context, office: OfficeConfig, onDismiss: () -> Unit) {
    var server by remember { mutableStateOf<DocumentSnapshot?>(null) }
    var status by remember { mutableStateOf("Memeriksa server…") }
    val log = remember { AbsenLog.read(ctx, uid) }
    LaunchedEffect(uid) {
        try { server = Repo.todayServer(uid); status = "" }
        catch (e: Exception) { status = "Server tidak dapat dihubungi: ${e.message}" }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.fillMaxWidth(0.96f),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text("Log absen hari ini") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Data server (ambang spoof ${angka(office.spoofThreshold)}; di atas ambang ditolak)", fontWeight = FontWeight.Bold)
                if (status.isNotEmpty()) Text(status)
                server?.let { doc ->
                    listOf("checkIn" to "Masuk", "checkOut" to "Pulang").forEach { (key, label) ->
                        val ts = doc.getTimestamp("$key.ts")
                        if (ts == null) Text("$label: belum tercatat")
                        else Text("$label: tersimpan ${Repo.fmt(ts)}\nSpoof ${angka(doc.getDouble("$key.spoofScore"))} · Kemiripan wajah ${angka(doc.getDouble("$key.faceScore"))}")
                    }
                }
                HorizontalDivider()
                Text("Log di HP ini", fontWeight = FontWeight.Bold)
                if (log.isEmpty()) Text("Belum ada log. Pencatatan dimulai sejak versi ini dipasang.")
                log.asReversed().forEach { e ->
                    Text("${e.time} · ${e.type}\n${e.message}" +
                        (if (e.spoof != null) "\nSpoof ${angka(e.spoof)} · Kemiripan wajah ${angka(e.face)}" else ""),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Tutup") } }
    )
}
