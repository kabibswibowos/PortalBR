package com.belgindo.portal

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate

@Composable
fun BarisRiwayat(judul: String, ringkas: String, isi: @Composable () -> Unit) {
    var buka by remember(judul, ringkas) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().clickable { buka = true }, colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), border = BorderStroke(1.dp, Line)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(judul, color = Navy, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(ringkas, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (buka) AlertDialog(
        onDismissRequest = { buka = false },
        confirmButton = { TextButton(onClick = { buka = false }) { Text("Tutup") } },
        text = { Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) { isi() } }
    )
}

@Composable
private fun hariLibur(year: Int): Set<String>? {
    var libur by remember(year) { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(year) {
        try { libur = Repo.holidays(year).map { it["date"].toString().take(10) }.toSet() }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { libur = null }
    }
    return libur
}

/** Hari kerja lewat (sampai kemarin) tanpa absen, dihitung sejak absen pertama. */
private fun tidakMasuk(emp: Employee, rows: List<DayRecord>, dari: LocalDate, sampai: LocalDate, libur: Set<String>): Int {
    val pertama = rows.minOfOrNull { it.date } ?: return 0
    val hadir = rows.map { it.date }.toSet()
    var d = maxOf(dari, LocalDate.parse(pertama))
    val batas = minOf(sampai, LocalDate.now(Config.ZONE).minusDays(1))
    var n = 0
    while (!d.isAfter(batas)) {
        if (WorkSchedule.isWorkDay(d, emp.workDays) && d.toString() !in libur && d.toString() !in hadir) n++
        d = d.plusDays(1)
    }
    return n
}

@Composable
fun ChipTidakMasuk(emp: Employee, rows: List<DayRecord>, year: Int, modifier: Modifier) {
    val libur = hariLibur(year)
    val nilai = libur?.let { tidakMasuk(emp, rows, LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31), it).toString() } ?: "—"
    SummaryChip("Tidak Masuk", nilai, modifier)
}

@Composable
fun RingkasanBulan(emp: Employee, izin: List<PermissionRecord>) {
    val kini = LocalDate.now(Config.ZONE)
    var rows by remember(emp.uid) { mutableStateOf<List<DayRecord>?>(null) }
    LaunchedEffect(emp.uid, kini) {
        try { rows = Repo.historyForYear(emp.uid, emp, kini.year) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { rows = null }
    }
    val libur = hariLibur(kini.year)
    val awal = kini.withDayOfMonth(1)
    val data = rows
    val masuk = data?.count { it.date.startsWith(awal.toString().take(7)) }
    val absen = if (data != null && libur != null) tidakMasuk(emp, data, awal, kini, libur) else null
    val hariIzin = generateSequence(awal) { it.plusDays(1) }.takeWhile { it.month == awal.month }.count { d ->
        val s = d.toString()
        WorkSchedule.isWorkDay(d, emp.workDays) && s !in libur.orEmpty() &&
            izin.any { it.status == "approved" && s >= it.date && s <= it.endDate.ifBlank { it.date } }
    }
    Spacer(Modifier.height(10.dp))
    Text("Rekap Kehadiran " + kini.format(java.time.format.DateTimeFormatter.ofPattern("MMMM yyyy", java.util.Locale("id", "ID"))), color = Navy, fontWeight = FontWeight.Bold)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SummaryChip("Masuk", masuk?.toString() ?: "—", Modifier.weight(1f))
        SummaryChip("Izin", hariIzin.toString(), Modifier.weight(1f))
        SummaryChip("Tidak Masuk", absen?.toString() ?: "—", Modifier.weight(1f))
    }
}
