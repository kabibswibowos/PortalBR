package com.belgindorayaabsen

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Satu resolver jadwal harian untuk tampilan, keterlambatan, lembur, dan pengingat. */
object WorkSchedule {
    private val fmt = DateTimeFormatter.ofPattern("HH:mm")
    data class Daily(val label: String, val start: String, val end: String, val workDay: Boolean)

    fun normalizeLabel(raw: String?): String = when (raw.orEmpty().trim().lowercase()
        .replace(" ", "").replace("_", "").replace("-", "")) {
        "shift1", "1", "pagi" -> "shift1"
        "shift2", "2", "siang", "sore" -> "shift2"
        else -> "normal"
    }

    fun resolve(date: LocalDate, normalStart: String = "08:00", normalEnd: String = "16:00", label: String = "normal"): Daily {
        if (date.dayOfWeek == DayOfWeek.SUNDAY) return Daily(normalizeLabel(label), normalStart, normalEnd, false)
        val kind = normalizeLabel(label)
        if (kind == "shift1" || kind == "shift2") {
            val times = when (date.dayOfWeek) {
                DayOfWeek.SATURDAY -> if (kind == "shift1") ("06:00" to "11:30") else ("11:30" to "16:00")
                else -> if (kind == "shift1") ("06:00" to "14:00") else ("14:00" to "22:00")
            }
            return Daily(kind, times.first, times.second, true)
        }
        val end = when (date.dayOfWeek) {
            DayOfWeek.FRIDAY -> "16:30"
            DayOfWeek.SATURDAY -> "13:00"
            else -> normalEnd
        }
        return Daily("normal", normalStart, end, true)
    }

    fun isWorkDay(date: LocalDate, workDays: List<Int> = emptyList()): Boolean =
        date.dayOfWeek != DayOfWeek.SUNDAY && (workDays.isEmpty() || date.dayOfWeek.value in workDays)

    fun startTime(date: LocalDate, fallback: String = "08:00", label: String = "normal"): String =
        resolve(date, fallback, "16:00", label).start

    fun endTime(date: LocalDate, fallback: String = "16:00", label: String = "normal"): String =
        resolve(date, "08:00", fallback, label).end

    fun overtimeDefaultEnd(date: LocalDate, fallback: String = "16:00", label: String = "normal"): String =
        runCatching { LocalTime.parse(endTime(date, fallback, label)).plusHours(4).format(fmt) }.getOrDefault("20:00")
}
