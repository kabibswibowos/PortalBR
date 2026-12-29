package com.belgindo.portal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * - ML Kit  : deteksi wajah, kedip, senyum, arah kepala (liveness aktif)
 * - MobileFaceNet (TFLite): vektor 192 dimensi untuk pencocokan wajah
 * - FaceAntiSpoofing (TFLite): analisis tekstur untuk mendeteksi foto cetak / layar HP
 */
class FaceEngine(ctx: Context) {
    val detector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .setMinFaceSize(0.18f)
            .build()
    )

    private val embedder = Interpreter(load(ctx, "MobileFaceNet.tflite"), Interpreter.Options().setNumThreads(2))
    private val spoofNet = Interpreter(load(ctx, "FaceAntiSpoofing.tflite"), Interpreter.Options().setNumThreads(2))

    private fun load(ctx: Context, name: String) = ctx.assets.openFd(name).use {
        FileInputStream(it.fileDescriptor).channel.map(FileChannel.MapMode.READ_ONLY, it.startOffset, it.declaredLength)
    }

    /** Potong persegi di sekitar wajah dengan margin relatif. */
    fun crop(src: Bitmap, box: Rect, margin: Float): Bitmap {
        val side = min((max(box.width(), box.height()) * (1f + margin)).toInt(), min(src.width, src.height))
        val left = (box.centerX() - side / 2).coerceIn(0, src.width - side)
        val top = (box.centerY() - side / 2).coerceIn(0, src.height - side)
        return Bitmap.createBitmap(src, left, top, side, side)
    }

    private fun fill(buf: ByteBuffer, bmp: Bitmap, size: Int, mean: Float, std: Float) {
        val b = Bitmap.createScaledBitmap(bmp, size, size, true)
        try {
            val px = IntArray(size * size)
            b.getPixels(px, 0, size, 0, 0, size, size)
            for (p in px) {
                buf.putFloat((((p shr 16) and 255) - mean) / std)
                buf.putFloat((((p shr 8) and 255) - mean) / std)
                buf.putFloat(((p and 255) - mean) / std)
            }
        } finally {
            if (b !== bmp && !b.isRecycled) b.recycle()
        }
    }

    /** Model MobileFaceNet ini berbentuk batch=2, jadi gambar yang sama diisi dua kali. */
    @Synchronized
    fun embed(face: Bitmap): FloatArray {
        val buf = ByteBuffer.allocateDirect(2 * 112 * 112 * 3 * 4).order(ByteOrder.nativeOrder())
        fill(buf, face, 112, 127.5f, 128f)
        buf.rewind()
        fill(buf, face, 112, 127.5f, 128f)
        buf.rewind()
        val out = Array(2) { FloatArray(Employee.DIM) }
        embedder.run(buf, out)
        return l2(out[0])
    }

    /** Skor spoof: makin tinggi makin mungkin foto/layar. Ambang awal 0.2 (kalibrasi di lapangan). */
    @Synchronized
    fun spoofScore(face: Bitmap): Float {
        val buf = ByteBuffer.allocateDirect(256 * 256 * 3 * 4).order(ByteOrder.nativeOrder())
        fill(buf, face, 256, 0f, 255f)
        buf.rewind()
        val a = Array(1) { FloatArray(8) }
        val b = Array(1) { FloatArray(8) }
        spoofNet.runForMultipleInputsOutputs(arrayOf<Any>(buf), mapOf(0 to a, 1 to b))
        var s = 0f
        for (i in 0 until 8) s += kotlin.math.abs(a[0][i]) * b[0][i]
        return s
    }

    /** Rata-rata kecerahan 0..255 pada area wajah. */
    fun luma(face: Bitmap): Float {
        val s = 32
        val b = Bitmap.createScaledBitmap(face, s, s, true)
        try {
            val px = IntArray(s * s)
            b.getPixels(px, 0, s, 0, 0, s, s)
            var sum = 0.0
            for (p in px) sum += 0.299 * ((p shr 16) and 255) + 0.587 * ((p shr 8) and 255) + 0.114 * (p and 255)
            return (sum / px.size).toFloat()
        } finally {
            if (b !== face && !b.isRecycled) b.recycle()
        }
    }

    companion object {
        fun l2(v: FloatArray): FloatArray {
            var n = 0f; for (x in v) n += x * x
            val d = sqrt(n).coerceAtLeast(1e-9f)
            return FloatArray(v.size) { v[it] / d }
        }

        fun cosine(a: FloatArray, b: FloatArray): Float {
            var s = 0f; for (i in a.indices) s += a[i] * b[i]
            return s
        }
    }
}
