package com.belgindorayaabsen

import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Unggah foto ke bucket Supabase "absensi" (hanya INSERT, lihat supabase_setup.sql). */
object SupabaseStorage {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .build()

    fun toJpeg(bmp: Bitmap, maxSide: Int = 720, quality: Int = 75): ByteArray {
        val scale = maxSide.toFloat() / maxOf(bmp.width, bmp.height)
        val b = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
    }

    suspend fun upload(path: String, jpeg: ByteArray) = uploadDocument(path, jpeg, "image/jpeg")

    suspend fun uploadDocument(path: String, bytes: ByteArray, contentType: String) = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${Config.SUPABASE_URL}/storage/v1/object/${Config.BUCKET}/$path")
            .header("apikey", Config.SUPABASE_KEY)
            .post(bytes.toRequestBody(contentType.toMediaType()))
            .build()
        http.newCall(req).execute().use {
            if (!it.isSuccessful) {
                val body = it.body?.string().orEmpty()
                if (it.code == 409 || body.contains("Duplicate") || body.contains("already exists")) return@use // sudah terunggah sebelumnya
                throw IOException("Unggah foto gagal (${it.code}): $body")
            }
        }
    }
}
