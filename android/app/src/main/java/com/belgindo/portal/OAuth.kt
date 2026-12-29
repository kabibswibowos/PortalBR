package com.belgindo.portal

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.browser.customtabs.CustomTabsIntent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Login Google memakai alur token Appwrite: browser tidak menyimpan sesi Appwrite, sehingga
 * akun Google berbeda tidak tertaut ke pengguna lama. Alamat callback dibedakan per aplikasi.
 */
object OAuth {
    private const val PROJECT = "6b28d1ee00115d5b8027"
    private const val CALLBACK = "appwrite-callback-$PROJECT://br"
    @Volatile var pending: CompletableDeferred<Uri>? = null

    suspend fun google(activity: ComponentActivity) {
        pending?.cancel()
        val result = CompletableDeferred<Uri>().also { pending = it }
        val url = Uri.parse("https://sgp.cloud.appwrite.io/v1/account/tokens/oauth2/google").buildUpon()
            .appendQueryParameter("project", PROJECT)
            .appendQueryParameter("success", CALLBACK)
            .appendQueryParameter("failure", CALLBACK)
            .build()
        // Pengguna menutup browser tanpa login: jangan biarkan tombol terus memuat.
        var left = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) left = true
            if (event == Lifecycle.Event.ON_RESUME && left) activity.lifecycleScope.launch {
                delay(1_500)
                result.completeExceptionally(IllegalStateException("Login dibatalkan"))
            }
        }
        activity.lifecycle.addObserver(observer)
        val uri = try {
            CustomTabsIntent.Builder().build().launchUrl(activity, url)
            result.await()
        } finally {
            activity.lifecycle.removeObserver(observer)
        }
        val userId = uri.getQueryParameter("userId")
        val secret = uri.getQueryParameter("secret")
        check(userId != null && secret != null) { "Login Google ditolak. Coba lagi." }
        Api.account.createSession(userId = userId, secret = secret)
    }
}

class OAuthCallbackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent?.data?.let { OAuth.pending?.complete(it) }
        startActivity(Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}
