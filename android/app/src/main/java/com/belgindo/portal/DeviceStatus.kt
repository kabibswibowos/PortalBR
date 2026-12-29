package com.belgindo.portal

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build

/** Pemeriksaan konektivitas untuk memberi status yang jujur; tidak menyimpan absensi offline. */
object DeviceStatus {
    fun hasValidatedInternet(context: Context): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (Build.VERSION.SDK_INT < 23 || capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
    }

    fun deviceLabel(): String = listOf(Build.MANUFACTURER, Build.MODEL).filter { it.isNotBlank() }
        .joinToString(" ").ifBlank { "Perangkat Android" }
}
