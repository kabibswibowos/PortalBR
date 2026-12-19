package com.belgindorayaabsen

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.tasks.await

/** Hasil pindai KTP: data terbaca, gambar tegak (untuk disimpan), dan teks mentah hasil baca. */
class KtpScan(val data: KtpData, val upright: Bitmap, val rawText: String)

/** Baca KTP di perangkat (ML Kit, tanpa internet). Foto tidak dikirim ke mana pun saat dipindai. */
object KtpScanner {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    private class Pass(val data: KtpData, val bmp: Bitmap, val raw: String) {
        /** Skor kualitas: kolom terbaca + bonus NIK 16 digit & nama, dikurangi jumlah peringatan. */
        val score: Int get() = data.filled * 2 + (if (data.nik.length == 16) 3 else 0) + (if (data.name.isNotBlank()) 2 else 0) - data.warnings.size
        val good: Boolean get() = data.filled >= 8 && data.nik.length == 16 && data.name.isNotBlank()
    }

    private suspend fun run(bmp: Bitmap): Pass {
        val text = recognizer.process(InputImage.fromBitmap(bmp, 0)).await()
        val words = ArrayList<OcrWord>()
        for (block in text.textBlocks) for (line in block.lines) for (el in line.elements) {
            val r = el.boundingBox ?: continue
            words += OcrWord(el.text, r.left, r.top, r.right, r.bottom)
        }
        return Pass(KtpParser.parse(words, bmp.width, bmp.height), bmp, text.text)
    }

    private fun shrink(b: Bitmap, max: Int = 2200): Bitmap {
        val s = max.toFloat() / maxOf(b.width, b.height)
        return if (s >= 1f) b else Bitmap.createScaledBitmap(b, (b.width * s).toInt(), (b.height * s).toInt(), true)
    }

    /** Abu-abu + kontras lebih tinggi: membantu pada KTP berlatar biru/holografik. */
    private fun enhance(b: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        val gray = ColorMatrix().apply { setSaturation(0f) }
        val c = 1.6f
        val t = (-0.5f * c + 0.5f) * 255f
        gray.postConcat(ColorMatrix(floatArrayOf(c, 0f, 0f, 0f, t, 0f, c, 0f, 0f, t, 0f, 0f, c, 0f, t, 0f, 0f, 0f, 1f, 0f)))
        Canvas(out).drawBitmap(b, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(gray) })
        return out
    }

    private fun rotate(b: Bitmap, deg: Float) =
        Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(deg) }, true)

    /**
     * Beberapa percobaan berurutan: asli, kontras tinggi, lalu putar 90°/270° (KTP difoto tegak).
     * Berhenti begitu hasilnya baik; selain itu ambil percobaan dengan skor tertinggi.
     */
    suspend fun scan(src: Bitmap): KtpScan {
        val base = shrink(src)
        var best = run(base)
        if (!best.good) {
            val boosted = run(enhance(base))
            if (boosted.score > best.score) best = Pass(boosted.data, base, boosted.raw)
        }
        if (!best.good) {
            for (deg in listOf(90f, 270f)) {
                val rot = rotate(base, deg)
                var p = run(rot)
                if (!p.good) { val q = run(enhance(rot)); if (q.score > p.score) p = Pass(q.data, rot, q.raw) }
                if (p.score > best.score) best = p
                if (best.good) break
            }
        }
        return KtpScan(best.data, best.bmp, best.raw)
    }
}
