package com.belgindorayaabsen

import android.graphics.Bitmap
import android.util.Base64
import com.google.firebase.functions.FirebaseFunctions
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream

/** Upload dokumen privat melalui Cloud Functions; tidak memakai kunci Supabase di APK. */
object SupabaseStorage {
    fun toJpeg(bmp: Bitmap, maxSide: Int = 720, quality: Int = 75): ByteArray {
        val scale = maxSide.toFloat() / maxOf(bmp.width, bmp.height)
        val b = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
    }

    suspend fun upload(path: String, jpeg: ByteArray) = uploadDocument(path, jpeg, "image/jpeg")

    suspend fun uploadDocument(path: String, bytes: ByteArray, contentType: String) {
        require(contentType == "image/jpeg" && bytes.isNotEmpty() && bytes.size <= 2 * 1024 * 1024) { "Lampiran harus JPEG maksimal 2 MB." }
        val payload = mapOf("path" to path, "contentType" to contentType, "fileBase64" to Base64.encodeToString(bytes, Base64.NO_WRAP))
        withTimeout(65_000) {
            FirebaseFunctions.getInstance("asia-southeast1").getHttpsCallable("uploadEmployeeFile")
                .withTimeout(60, java.util.concurrent.TimeUnit.SECONDS).call(payload).await()
        }
    }
}
