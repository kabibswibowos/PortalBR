package com.belgindo.portal

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Input tanggal dengan ikon kalender (bukan label teks) dan picker internal
 * bergaya sama dengan menu Kalender — bukan DatePickerDialog system Android.
 */
@Composable
fun AppDateField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    minDate: LocalDate? = null,
    maxDate: LocalDate? = null,
    enabled: Boolean = true,
    displayPattern: String = "dd MMMM yyyy"
) {
    val locale = Locale("id", "ID")
    val display = remember(value) {
        runCatching {
            LocalDate.parse(value.take(10)).format(DateTimeFormatter.ofPattern(displayPattern, locale))
        }.getOrElse { value.ifBlank { "—" } }
    }
    var open by remember { mutableStateOf(false) }

    OutlinedTextField(
        value = display,
        onValueChange = {},
        readOnly = true,
        enabled = enabled,
        label = { Text(label) },
        modifier = modifier
            .fillMaxWidth()
            .then(if (enabled) Modifier.clickable { open = true } else Modifier),
        trailingIcon = {
            IconButton(onClick = { if (enabled) open = true }, enabled = enabled) {
                androidx.compose.foundation.Image(
                    painter = painterResource(R.drawable.calendar_schedule),
                    contentDescription = "Pilih tanggal",
                    modifier = Modifier.size(24.dp)
                )
            }
        },
        singleLine = true
    )

    if (open) {
        AppDatePickerDialog(
            initial = runCatching { LocalDate.parse(value.take(10)) }.getOrElse { LocalDate.now(Config.ZONE) },
            minDate = minDate,
            maxDate = maxDate,
            onDismiss = { open = false },
            onConfirm = { picked ->
                onValueChange(picked.toString())
                open = false
            }
        )
    }
}

@Composable
fun AppDatePickerDialog(
    initial: LocalDate,
    minDate: LocalDate? = null,
    maxDate: LocalDate? = null,
    onDismiss: () -> Unit,
    onConfirm: (LocalDate) -> Unit
) {
    var month by remember { mutableStateOf(YearMonth.from(initial)) }
    var selected by remember { mutableStateOf(initial) }
    val locale = Locale("id", "ID")
    val today = LocalDate.now(Config.ZONE)
    val weekdays = listOf("Sen", "Sel", "Rab", "Kam", "Jum", "Sab", "Min")

    fun isAllowed(d: LocalDate): Boolean {
        if (minDate != null && d.isBefore(minDate)) return false
        if (maxDate != null && d.isAfter(maxDate)) return false
        return true
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.fillMaxWidth(0.96f),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = {
            Text(
                month.format(DateTimeFormatter.ofPattern("MMMM yyyy", locale))
                    .replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() },
                color = Navy,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { month = month.minusMonths(1) }) { Text("‹", color = Navy, style = MaterialTheme.typography.headlineSmall) }
                    TextButton(onClick = { month = month.plusMonths(1) }) { Text("›", color = Navy, style = MaterialTheme.typography.headlineSmall) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    weekdays.forEachIndexed { index, day ->
                        Text(
                            day,
                            modifier = Modifier.weight(1f),
                            color = if (index == 6) Color(0xFFB42318) else Muted,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                    }
                }
                val first = month.atDay(1)
                val startOffset = (first.dayOfWeek.value - 1) % 7
                val daysInMonth = month.lengthOfMonth()
                val cells = buildList {
                    repeat(startOffset) { add(null as LocalDate?) }
                    for (d in 1..daysInMonth) add(month.atDay(d))
                    while (size % 7 != 0) add(null)
                }
                cells.chunked(7).forEach { week ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        week.forEach { date ->
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1f)
                                    .padding(2.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            date == null -> Color.Transparent
                                            date == selected -> Teal
                                            date == today -> Color(0xFFE8F5F2)
                                            else -> Color.Transparent
                                        }
                                    )
                                    .then(
                                        if (date != null && isAllowed(date)) Modifier.clickable { selected = date }
                                        else Modifier
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (date != null) {
                                    Text(
                                        date.dayOfMonth.toString(),
                                        color = when {
                                            !isAllowed(date) -> Muted.copy(alpha = 0.4f)
                                            date == selected -> Color.White
                                            date.dayOfWeek.value == 7 -> Color(0xFFB42318)
                                            else -> Ink
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (date == selected || date == today) FontWeight.Bold else FontWeight.Normal
                                    )
                                }
                            }
                        }
                    }
                }
                Text(
                    "Dipilih: " + selected.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", locale)),
                    color = Muted,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (isAllowed(selected)) onConfirm(selected) },
                enabled = isAllowed(selected)
            ) { Text("Pilih") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } }
    )
}

/** Hitung hari kerja (Sen–Sab sesuai Config.WORK_DAYS) di rentang tanggal inklusif. */
fun countWorkDays(start: LocalDate, end: LocalDate, workDays: List<Int> = emptyList()): Int {
    if (end.isBefore(start)) return 0
    val allowed = if (workDays.isNotEmpty()) workDays.toSet() else Config.WORK_DAYS.map { it.value }.toSet()
    var count = 0
    var d = start
    while (!d.isAfter(end)) {
        if (d.dayOfWeek.value in allowed) count++
        d = d.plusDays(1)
    }
    return count
}
