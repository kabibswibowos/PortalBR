package com.belgindorayaabsen

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import kotlin.math.abs

class CaptureResult(
    val photo: Bitmap,
    val embeddings: List<FloatArray>,
    val spoofScore: Float,
    val startSimilarity: Float,
    val luma: Float
)

/**
 * Alur: (0) wajah stabil, terang, lurus -> (1..2) dua tantangan acak (kedip / toleh / senyum)
 * -> (3) kembali lurus, ambil sampel -> analisis tekstur + embedding.
 */
class LivenessAnalyzer(
    private val engine: FaceEngine,
    private val samplesNeeded: Int,
    private val challenges: List<Challenge>,
    private val onMessage: (String) -> Unit,
    private val onDone: (CaptureResult) -> Unit
) : ImageAnalysis.Analyzer {

    enum class Challenge(val text: String) {
        NOD("Anggukkan kepala"), BLINK("Kedipkan mata"), TURN("Tengokkan wajah ke samping"), SMILE("Tersenyum lebar")
    }

    private var phase = 0
    private var stable = 0
    private var blinkState = 0
    private var nodState = 0
    private var basePitch = 0f
    private var pitchSum = 0f
    private var phaseStart = 0L
    @Volatile private var finished = false
    private var startEmb: FloatArray? = null
    private var firstPhoto: Bitmap? = null
    private var lastSampleAt = 0L
    private val embs = mutableListOf<FloatArray>()
    private val spoofs = mutableListOf<Float>()
    private var lumaSum = 0f

    override fun analyze(proxy: ImageProxy) {
        if (finished) { proxy.close(); return }
        val bmp: Bitmap = try {
            val raw = proxy.toBitmap()
            val m = Matrix().apply { postRotate(proxy.imageInfo.rotationDegrees.toFloat()) }
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
        } catch (e: Exception) { proxy.close(); return }
        proxy.close()
        val faces = try {
            Tasks.await(engine.detector.process(InputImage.fromBitmap(bmp, 0)))
        } catch (e: Exception) { return }
        try { handle(bmp, faces) } catch (e: Exception) { onMessage("Terjadi kesalahan: ${e.message}") }
    }

    private fun handle(bmp: Bitmap, faces: List<Face>) {
        if (faces.size != 1) {
            stable = 0
            onMessage(if (faces.isEmpty()) "Wajah tidak terdeteksi. Hadapkan wajah ke kamera" else "Hanya satu wajah yang boleh terlihat")
            return
        }
        val f = faces[0]
        val crop = engine.crop(bmp, f.boundingBox, 0.2f)
        val luma = engine.luma(crop)
        val ratio = f.boundingBox.width().toFloat() / bmp.width
        when {
            luma < 70 -> { stable = 0; onMessage("Terlalu gelap. Cari tempat yang lebih terang"); return }
            luma > 215 -> { stable = 0; onMessage("Terlalu silau. Hindari cahaya langsung ke wajah"); return }
            ratio < 0.35f -> { stable = 0; onMessage("Dekatkan wajah ke kamera"); return }
            ratio > 0.85f -> { stable = 0; onMessage("Jauhkan sedikit wajah dari kamera"); return }
        }
        val yaw = f.headEulerAngleY
        val pitch = f.headEulerAngleX
        val l = f.leftEyeOpenProbability ?: 1f
        val r = f.rightEyeOpenProbability ?: 1f
        val frontal = abs(yaw) < 12 && abs(pitch) < 15
        val eyesOpen = l > 0.6f && r > 0.6f

        if (phase == 0) {
            if (!frontal || !eyesOpen) { stable = 0; onMessage("Hadap lurus ke kamera, lalu anggukkan kepala"); return }
            pitchSum += pitch
            if (++stable < 6) { onMessage("Tahan sebentar..."); return }
            basePitch = pitchSum / stable
            pitchSum = 0f
            startEmb = engine.embed(crop)
            phase = 1
            phaseStart = System.currentTimeMillis()
            return
        }

        if (phase in 1..challenges.size) {
            val c = challenges[phase - 1]
            if (System.currentTimeMillis() - phaseStart > 20_000) {
                phase = 0; stable = 0; blinkState = 0; nodState = 0; pitchSum = 0f
                onMessage("Waktu habis. Hadap lurus ke kamera, ulangi")
                return
            }
            onMessage("Langkah $phase/${challenges.size}: ${c.text}")
            val ok = when (c) {
                Challenge.BLINK -> {
                    val open = l > 0.7f && r > 0.7f
                    val closed = l < 0.25f && r < 0.25f
                    when (blinkState) {
                        0 -> { if (open) blinkState = 1; false }
                        1 -> { if (closed) blinkState = 2; false }
                        else -> open
                    }
                }
                Challenge.NOD -> {
                    val dev = abs(pitch - basePitch)
                    if (nodState == 0) { if (dev >= 12f) nodState = 1; false } else dev <= 6f
                }
                Challenge.TURN -> abs(yaw) >= 22
                Challenge.SMILE -> (f.smilingProbability ?: 0f) > 0.8f
            }
            if (ok) { phase++; blinkState = 0; nodState = 0; phaseStart = System.currentTimeMillis() }
            return
        }

        // Tahap akhir: wajah lurus, ambil sampel
        if (!frontal || !eyesOpen) { onMessage("Hadap lurus ke kamera, tahan..."); return }
        val now = System.currentTimeMillis()
        if (now - lastSampleAt < 300) return
        lastSampleAt = now
        onMessage("Mengambil gambar wajah ${embs.size + 1}/$samplesNeeded...")
        if (firstPhoto == null) firstPhoto = bmp
        spoofs += engine.spoofScore(crop)
        embs += engine.embed(crop)
        lumaSum += luma
        if (embs.size >= samplesNeeded) {
            finished = true
            onDone(
                CaptureResult(
                    photo = firstPhoto!!,
                    embeddings = embs.toList(),
                    spoofScore = spoofs.average().toFloat(),
                    startSimilarity = FaceEngine.cosine(startEmb!!, embs[0]),
                    luma = lumaSum / embs.size
                )
            )
        }
    }
}
