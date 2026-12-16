package com.belgindorayaabsen

import java.time.DayOfWeek
import java.time.ZoneId

object Config {
    /** Web client ID dari Firebase Console > Authentication > Google (lihat README). */
    const val WEB_CLIENT_ID = "892028468317-c2jg4qdf5ukquoj31dqog6tqf9fdvffo.apps.googleusercontent.com"

    const val SUPABASE_URL = "https://hxklalphvqoogynlsgks.supabase.co"
    const val SUPABASE_KEY = "sb_publishable_6TDXmPzXYCdrdoLAqBvStA_n6iVpXjA" // kunci publik (aman di app)
    const val BUCKET = "absensi"

    val ZONE: ZoneId = ZoneId.of("Asia/Jakarta")

    /** Hari kerja untuk pengingat harian. Ubah sesuai kebijakan perusahaan. */
    val WORK_DAYS = setOf(
        DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
        DayOfWeek.THURSDAY, DayOfWeek.FRIDAY, DayOfWeek.SATURDAY
    )
}
