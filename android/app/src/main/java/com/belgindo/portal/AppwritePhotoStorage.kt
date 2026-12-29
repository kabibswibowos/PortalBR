package com.belgindo.portal

import android.graphics.Bitmap
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Utilitas foto lokal dan unggah lampiran melalui Function Appwrite. */
object PhotoStorage {
    fun toJpeg(bmp: Bitmap, maxSide: Int = 720, quality: Int = 75): ByteArray {
        val scale = maxSide.toFloat() / maxOf(bmp.width, bmp.height)
        val b = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
    }

    suspend fun upload(path: String, jpeg: ByteArray): String = uploadDocument(path, jpeg, "image/jpeg")

    suspend fun uploadDocument(path: String, bytes: ByteArray, contentType: String): String {
        require(contentType == "image/jpeg" && bytes.isNotEmpty() && bytes.size <= 2 * 1024 * 1024) { "Lampiran harus JPEG maksimal 2 MB." }
        val result = Api.call("unggah", JSONObject().put("path", path).put("fileBase64", Base64.encodeToString(bytes, Base64.NO_WRAP)))
        return result.optString("fileId").ifBlank { throw ApiError("Server tidak mengembalikan ID lampiran.") }
    }
}
