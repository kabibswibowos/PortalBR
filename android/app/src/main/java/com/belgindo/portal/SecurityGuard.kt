package com.belgindo.portal

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import java.io.File

/** Pemeriksaan otomatis: USB debugging, root, dan fake GPS. */
object SecurityGuard {

    /** Latch mock hanya berubah setelah hasil lokasi baru berhasil diterima. */
    @Volatile var mockLocationSeen = false

    fun recordLocationCheck(isMock: Boolean) { mockLocationSeen = isMock }

    data class Result(val usbDebug: Boolean, val root: Boolean, val fakeGps: Boolean, val fakeGpsApps: List<String>) {
        val ok get() = !usbDebug && !root && !fakeGps
        fun message(): String = buildString {
            append("Aplikasi tidak dapat digunakan karena:\n")
            if (usbDebug) append("\n• USB Debugging aktif. Matikan di Opsi Pengembang.")
            if (root) append("\n• Perangkat terdeteksi di-root. Absensi tidak diizinkan pada perangkat root.")
            if (fakeGps) {
                append("\n• Fake GPS / lokasi palsu terdeteksi.")
                if (fakeGpsApps.isNotEmpty()) append(" Hapus aplikasi: ${fakeGpsApps.joinToString()}.")
                else append(" Nonaktifkan aplikasi lokasi palsu di Opsi Pengembang.")
            }
            append("\n\nSetelah dibereskan, kembali ke aplikasi ini.")
        }
    }

    private val mockPackages = listOf(
        "com.lexa.fakegps", "com.incorporateapps.fakegps.fre", "com.fakegps.mock",
        "ru.gavrikov.mocklocations", "com.blogspot.newapphorizons.fakegps",
        "com.theappninjas.fakegpsjoystick", "com.evezzon.fakegps", "com.gsmartstudio.fakegps",
        "com.rosteam.gpsemulator", "com.fly.gps", "com.lkr.fakelocation", "com.hola.fakegps",
        "app.fakegps.joystick", "com.pe.fakegps", "com.fakegps.location"
    )

    fun check(ctx: Context): Result {
        val apps = installedMockApps(ctx)
        return Result(
            usbDebug = Settings.Global.getInt(ctx.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1,
            root = isRooted(ctx),
            fakeGps = mockLocationSeen || apps.isNotEmpty(),
            fakeGpsApps = apps
        )
    }

    private fun installedMockApps(ctx: Context): List<String> = mockPackages.filter {
        try { ctx.packageManager.getPackageInfo(it, 0); true } catch (_: PackageManager.NameNotFoundException) { false }
    }

    private fun isRooted(ctx: Context): Boolean {
        if (Build.TAGS?.contains("test-keys") == true) return true
        val paths = listOf(
            "/system/bin/su", "/system/xbin/su", "/sbin/su", "/system/su", "/su/bin/su",
            "/data/local/su", "/data/local/bin/su", "/data/local/xbin/su", "/system/sd/xbin/su",
            "/system/app/Superuser.apk", "/system/xbin/daemonsu", "/sbin/magisk", "/data/adb/magisk"
        )
        if (paths.any { File(it).exists() }) return true
        val pkgs = listOf(
            "com.topjohnwu.magisk", "eu.chainfire.supersu", "com.koushikdutta.superuser",
            "com.noshufou.android.su", "me.weishu.kernelsu", "com.thirdparty.superuser"
        )
        return pkgs.any {
            try { ctx.packageManager.getPackageInfo(it, 0); true } catch (_: Exception) { false }
        }
    }
}
