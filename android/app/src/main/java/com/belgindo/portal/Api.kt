package com.belgindo.portal

import android.content.Context
import io.appwrite.Client
import io.appwrite.enums.ExecutionMethod
import io.appwrite.services.Account
import io.appwrite.services.Functions
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class ApiError(msg: String) : Exception(msg)

/** Satu pintu ke Appwrite: function "api" menjalankan semua aturan di server. */
object Api {
    private const val ENDPOINT = "https://sgp.cloud.appwrite.io/v1"
    private const val PROJECT = "6b28d1ee00115d5b8027"
    private var c: Client? = null
    @Volatile var lastSuccessMillis: Long = 0L
        private set
    @Volatile var lastError: String? = null
        private set
    val client: Client get() = c ?: error("Api belum diinisialisasi")
    val account get() = Account(client)

    fun init(ctx: Context) {
        if (c != null) return
        val cl = Client(ctx.applicationContext).setEndpoint(ENDPOINT).setProject(PROJECT)
        try { // batas waktu bawaan SDK (10 detik) terlalu pendek untuk kirim foto
            Client::class.java.getDeclaredField("http").apply {
                isAccessible = true
                set(cl, (get(cl) as okhttp3.OkHttpClient).newBuilder()
                    .readTimeout(60, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build())
            }
        } catch (_: Exception) { }
        c = cl
    }

    suspend fun call(aksi: String, data: JSONObject = JSONObject()): JSONObject {
        data.remove("action")
        data.put("aksi", aksi)
        try {
            val r = Functions(client).createExecution("api", data.toString(), method = ExecutionMethod.POST)
            val body = try { JSONObject(r.responseBody.ifBlank { "{}" }) } catch (_: Exception) { JSONObject() }
            if (r.responseStatusCode !in 200..299) throw ApiError(body.optString("error", "Kesalahan server (${r.responseStatusCode})"))
            lastSuccessMillis = System.currentTimeMillis()
            lastError = null
            return body
        } catch (e: Exception) {
            lastError = e.message ?: e.javaClass.simpleName
            throw e
        }
    }
}
