package com.belgindo.portal

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/** Pengingat absensi mengikuti kalender kerja: Senin-Kamis 16.00, Jumat 16.30,
 * Sabtu 13.00, dan tidak ada alarm pada hari Minggu. */
object Reminders {
    private const val PREFS = "att"
    private const val CHANNEL = "reminder"
    private fun p(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun remindIn(ctx: Context) = p(ctx).getBoolean("remindIn", true)
    fun remindOut(ctx: Context) = p(ctx).getBoolean("remindOut", true)
    fun setRemindIn(ctx: Context, v: Boolean) { p(ctx).edit().putBoolean("remindIn", v).apply(); scheduleAll(ctx) }
    fun setRemindOut(ctx: Context, v: Boolean) { p(ctx).edit().putBoolean("remindOut", v).apply(); scheduleAll(ctx) }
    fun saveSchedule(ctx: Context, workStart: String, workEnd: String, shiftLabel: String = "normal", workDays: List<Int> = emptyList()) {
        p(ctx).edit().putString("workStart", workStart).putString("workEnd", workEnd)
            .putString("shiftLabel", WorkSchedule.normalizeLabel(shiftLabel))
            .putStringSet("workDays", workDays.map { it.toString() }.toMutableSet()).apply()
        scheduleAll(ctx)
    }
    fun markDone(ctx: Context, type: String) {
        p(ctx).edit().putString(if (type == "checkIn") "lastIn" else "lastOut", LocalDate.now(Config.ZONE).toString()).apply()
    }
    fun syncFromServer(ctx: Context, hasIn: Boolean, hasOut: Boolean) {
        if (hasIn) markDone(ctx, "checkIn")
        if (hasOut) markDone(ctx, "checkOut")
    }
    fun clear(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        for (t in listOf("in", "out")) am.cancel(pending(ctx, t))
    }
    private fun pending(ctx: Context, type: String): PendingIntent = PendingIntent.getBroadcast(
        ctx, if (type == "in") 1001 else 1002, Intent(ctx, AlarmReceiver::class.java).putExtra("type", type),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    private fun nextAlarm(type: String, baseStart: String, baseEnd: String, shiftLabel: String, workDays: List<Int>): ZonedDateTime? {
        val now = ZonedDateTime.now(Config.ZONE)
        for (offset in 0..7) {
            val date = now.toLocalDate().plusDays(offset.toLong())
            if (!WorkSchedule.isWorkDay(date, workDays)) continue
            val time = if (type == "in") WorkSchedule.startTime(date, baseStart, shiftLabel, workDays)
                else WorkSchedule.endTime(date, baseEnd, shiftLabel, workDays)
            val candidate = date.atTime(LocalTime.parse(time)).atZone(Config.ZONE)
            if (candidate.isAfter(now)) return candidate
        }
        return null
    }
    fun scheduleAll(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val sp = p(ctx)
        val baseStart = sp.getString("workStart", "08:00") ?: "08:00"
        val baseEnd = sp.getString("workEnd", "16:00") ?: "16:00"
        val shiftLabel = sp.getString("shiftLabel", "normal") ?: "normal"
        val workDays = sp.getStringSet("workDays", mutableSetOf())?.mapNotNull { it.toIntOrNull() } ?: emptyList()
        for ((type, enabled) in listOf("in" to remindIn(ctx), "out" to remindOut(ctx))) {
            val pi = pending(ctx, type); am.cancel(pi)
            if (!enabled) continue
            val at = runCatching { nextAlarm(type, baseStart, baseEnd, shiftLabel, workDays) }.getOrNull() ?: continue
            val triggerAt = at.toInstant().toEpochMilli()
            val exact = Build.VERSION.SDK_INT < 31 || runCatching { am.canScheduleExactAlarms() }.getOrDefault(false)
            try {
                if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } catch (_: SecurityException) {
                // Izin exact alarm dapat dicabut di antara pemeriksaan dan penjadwalan.
                // Turun ke alarm non-exact agar pengingat tetap terjadwal.
                runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi) }
            }
        }
    }
    class AlarmReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val type = intent.getStringExtra("type") ?: return
            scheduleAll(ctx)
            val today = LocalDate.now(Config.ZONE)
            val sp = p(ctx)
            val workDays = sp.getStringSet("workDays", emptySet())?.mapNotNull { it.toIntOrNull() } ?: emptyList()
            if (!WorkSchedule.isWorkDay(today, workDays)) return
            if (sp.getString("uid", null) == null) return
            val done = sp.getString(if (type == "in") "lastIn" else "lastOut", "") == today.toString()
            if (done) return
            val text = if (type == "in") "Anda belum absen masuk hari ini. Segera lakukan absen."
                else "Anda belum absen pulang hari ini. Jangan lupa absen sebelum pulang."
            notify(ctx, if (type == "in") "Pengingat absen masuk" else "Pengingat absen pulang", text)
        }
    }
    class BootReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) { scheduleAll(ctx) }
    }
    fun setUid(ctx: Context, uid: String?) { p(ctx).edit().apply { if (uid == null) remove("uid") else putString("uid", uid) }.apply() }
    private fun notify(ctx: Context, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Pengingat absen", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true).setContentIntent(open).build()
        nm.notify(if (title.contains("masuk")) 11 else 12, n)
    }
}
