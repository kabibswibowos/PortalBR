package com.belgindo.portal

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

    /** Jika HR menetapkan workDays, daftar itu menjadi sumber utama termasuk hari Minggu.
     * Jika belum diisi, pola bawaan tetap Senin-Sabtu.
     */
    fun isWorkDay(date: LocalDate, workDays: List<Int> = emptyList()): Boolean =
        if (workDays.isNotEmpty()) date.dayOfWeek.value in workDays else date.dayOfWeek != DayOfWeek.SUNDAY

    fun resolve(date: LocalDate, normalStart: String = "08:00", normalEnd: String = "16:00", label: String = "normal", workDays: List<Int> = emptyList()): Daily {
        val kind = normalizeLabel(label)
        if (!isWorkDay(date, workDays)) return Daily(kind, normalStart, normalEnd, false)
        if (kind == "shift1" || kind == "shift2") {
            val times = when (date.dayOfWeek) {
                DayOfWeek.SATURDAY -> if (kind == "shift1") ("06:00" to "11:30") else ("11:30" to "17:00")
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

    fun startTime(date: LocalDate, fallback: String = "08:00", label: String = "normal", workDays: List<Int> = emptyList()): String =
        resolve(date, fallback, "16:00", label, workDays).start

    fun endTime(date: LocalDate, fallback: String = "16:00", label: String = "normal", workDays: List<Int> = emptyList()): String =
        resolve(date, "08:00", fallback, label, workDays).end

    fun overtimeDefaultEnd(date: LocalDate, fallback: String = "16:00", label: String = "normal", workDays: List<Int> = emptyList()): String =
        runCatching { LocalTime.parse(endTime(date, fallback, label, workDays)).plusHours(4).format(fmt) }.getOrDefault("20:00")
}
