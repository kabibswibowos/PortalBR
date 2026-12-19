package com.belgindorayaabsen

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri

object ImageUtil {
    /** Baca gambar dari Uri dengan pengecilan hemat memori dan koreksi orientasi EXIF. */
    fun decodeUri(ctx: Context, uri: Uri, max: Int = 2400): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / sample > max * 2 || bounds.outHeight / sample > max * 2) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
            val orient = ctx.contentResolver.openInputStream(uri)?.use {
                android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)
            } ?: 1
            val deg = when (orient) { 6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f }
            if (deg == 0f) bmp else Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(deg) }, true)
        } catch (e: Exception) { null }
    }

    /** Kompres JPEG hingga <= maxBytes (turunkan kualitas, lalu perkecil dimensi bila perlu). */
    fun compressJpeg(src: Bitmap, maxBytes: Int = 2 * 1024 * 1024): ByteArray {
        var bmp = src
        var quality = 90
        while (true) {
            val out = java.io.ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (out.size() <= maxBytes) return out.toByteArray()
            if (quality > 45) quality -= 10
            else {
                bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * 0.8f).toInt().coerceAtLeast(200), (bmp.height * 0.8f).toInt().coerceAtLeast(200), true)
                quality = 80
            }
        }
    }
}
