package com.belgindorayaabsen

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

/** Pengingat harian jam masuk & jam pulang bila belum ada riwayat absen hari itu. */
object Reminders {
    private const val PREFS = "att"
    private const val CHANNEL = "reminder"

    private fun p(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun remindIn(ctx: Context) = p(ctx).getBoolean("remindIn", true)
    fun remindOut(ctx: Context) = p(ctx).getBoolean("remindOut", true)

    fun setRemindIn(ctx: Context, v: Boolean) { p(ctx).edit().putBoolean("remindIn", v).apply(); scheduleAll(ctx) }
    fun setRemindOut(ctx: Context, v: Boolean) { p(ctx).edit().putBoolean("remindOut", v).apply(); scheduleAll(ctx) }

    fun saveSchedule(ctx: Context, workStart: String, workEnd: String) {
        p(ctx).edit().putString("workStart", workStart).putString("workEnd", workEnd).apply()
        scheduleAll(ctx)
    }

    fun markDone(ctx: Context, type: String) {
        p(ctx).edit().putString(if (type == "checkIn") "lastIn" else "lastOut", LocalDate.now(Config.ZONE).toString()).apply()
    }

    /** Sinkronkan dari server (mis. absen dilakukan sebelum instal ulang). */
    fun syncFromServer(ctx: Context, hasIn: Boolean, hasOut: Boolean) {
        if (hasIn) markDone(ctx, "checkIn")
        if (hasOut) markDone(ctx, "checkOut")
    }

    fun clear(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        for (t in listOf("in", "out")) am.cancel(pending(ctx, t))
    }

    private fun pending(ctx: Context, type: String): PendingIntent = PendingIntent.getBroadcast(
        ctx, if (type == "in") 1001 else 1002,
        Intent(ctx, AlarmReceiver::class.java).putExtra("type", type),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    fun scheduleAll(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val sp = p(ctx)
        for ((type, enabled, time) in listOf(
            Triple("in", remindIn(ctx), sp.getString("workStart", "08:00")!!),
            Triple("out", remindOut(ctx), sp.getString("workEnd", "16:00")!!)
        )) {
            val pi = pending(ctx, type)
            am.cancel(pi)
            if (!enabled) continue
            val t = LocalTime.parse(time)
            var at = ZonedDateTime.now(Config.ZONE).with(t).withSecond(0).withNano(0)
            if (!at.isAfter(ZonedDateTime.now(Config.ZONE))) at = at.plusDays(1)
            val ms = at.toInstant().toEpochMilli()
            val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
        }
    }

    class AlarmReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val type = intent.getStringExtra("type") ?: return
            scheduleAll(ctx) // jadwalkan untuk hari berikutnya
            val today = LocalDate.now(Config.ZONE)
            if (today.dayOfWeek !in Config.WORK_DAYS) return
            val sp = p(ctx)
            if (sp.getString("uid", null) == null) return // belum login / terdaftar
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
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Pengingat absen", NotificationManager.IMPORTANCE_HIGH)
        )
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true).setContentIntent(open).build()
        nm.notify(if (title.contains("masuk")) 11 else 12, n)
    }
}
