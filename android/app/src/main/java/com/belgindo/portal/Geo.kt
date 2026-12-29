package com.belgindo.portal

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.os.Build
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.tasks.await
import kotlin.math.*

object Geo {
    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371000.0
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = p2 - p1; val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2 * r * asin(sqrt(a))
    }

    @SuppressLint("MissingPermission")
    suspend fun currentLocation(ctx: Context): Location? {
        val client = LocationServices.getFusedLocationProviderClient(ctx)
        val loc = client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, CancellationTokenSource().token).await()
        if (loc != null) {
            val mock = if (Build.VERSION.SDK_INT >= 31) loc.isMock else @Suppress("DEPRECATION") loc.isFromMockProvider
            // Hanya hasil lokasi baru yang berhasil diperoleh dapat memperbarui latch.
            // Jika lokasi null/gagal, deteksi mock sebelumnya tidak dihapus.
            SecurityGuard.recordLocationCheck(mock)
        }
        return loc
    }
}
