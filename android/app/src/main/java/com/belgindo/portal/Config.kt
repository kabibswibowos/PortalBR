package com.belgindo.portal

import java.time.DayOfWeek
import java.time.ZoneId

object Config {
    val ZONE: ZoneId = ZoneId.of("Asia/Jakarta")

    /** Hari kerja untuk pengingat harian. Ubah sesuai kebijakan perusahaan. */
    val WORK_DAYS = setOf(
        DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
        DayOfWeek.THURSDAY, DayOfWeek.FRIDAY, DayOfWeek.SATURDAY
    )
}
