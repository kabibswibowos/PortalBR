package com.belgindorayaabsen

import android.util.Size
import android.view.View
import android.view.ViewOutlineProvider
import androidx.concurrent.futures.await
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.Executors

@Composable
fun FaceCaptureScreen(
    engine: FaceEngine,
    samples: Int,
    challenges: List<LivenessAnalyzer.Challenge>,
    title: String,
    onResult: (CaptureResult) -> Unit,
    onCancel: () -> Unit
) {
    val ctx = LocalContext.current
    val owner: LifecycleOwner = LocalLifecycleOwner.current
    var msg by remember { mutableStateOf("Posisikan wajah di tengah lingkaran") }
    val snackbarHostState = remember { SnackbarHostState() }
    val captureError = when (msg) {
        "Pengambilan gambar gagal, wajah kurang jelas." -> msg
        "Cahaya terlalu gelap, coba pindah ke tempat yang lebih terang." -> msg
        else -> null
    }
    LaunchedEffect(captureError) {
        if (captureError != null) snackbarHostState.showSnackbar(
            message = captureError,
            withDismissAction = true,
            duration = SnackbarDuration.Long
        )
    }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val analyzer = remember {
        LivenessAnalyzer(engine, samples, challenges, { msg = it }, { result ->
            ContextCompat.getMainExecutor(ctx).execute { onResult(result) }
        })
    }
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    val previewView = remember {
        PreviewView(ctx).apply {
            // TextureView-based preview supports the circular crop and Compose overlays.
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            provider?.unbindAll()
            executor.shutdown()
        }
    }

    LaunchedEffect(Unit) {
        try {
            val cameraProvider = ProcessCameraProvider.getInstance(ctx).await()
            provider = cameraProvider
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            @Suppress("DEPRECATION")
            val analysis = ImageAnalysis.Builder()
                .setTargetResolution(Size(480, 640))
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { it.setAnalyzer(executor, analyzer) }
            cameraProvider.unbindAll()
            cameraProvider.bindToLifecycle(
                owner,
                CameraSelector.DEFAULT_FRONT_CAMERA,
                preview,
                analysis
            )
        } catch (e: Exception) {
            msg = "Kamera tidak dapat dibuka: ${e.localizedMessage ?: "periksa izin kamera"}"
        }
    }

    val navy = Color(0xFF1769D2)
    val instruction = when {
        msg.contains("Kedip", ignoreCase = true) -> "Kedipkan Mata"
        msg.contains("Angguk", ignoreCase = true) -> "Anggukkan Kepala"
        msg.contains("samping", ignoreCase = true) || msg.contains("Tengok", ignoreCase = true) -> "Hadapkan Wajah ke Samping"
        msg.contains("senyum", ignoreCase = true) -> "Tersenyum"
        msg.contains("Mengambil gambar", ignoreCase = true) -> "Sedang Memverifikasi"
        msg.contains("Waktu habis", ignoreCase = true) -> "Ulangi Verifikasi"
        msg.contains("gelap", ignoreCase = true) || msg.contains("silau", ignoreCase = true) -> "Atur Pencahayaan"
        msg.contains("tidak terdeteksi", ignoreCase = true) -> "Posisikan Wajah"
        msg.contains("Dekatkan", ignoreCase = true) -> "Dekatkan Wajah"
        msg.contains("Jauhkan", ignoreCase = true) -> "Jauhkan Wajah"
        msg.contains("kamera", ignoreCase = true) && msg.contains("tidak dapat", ignoreCase = true) -> "Kamera Bermasalah"
        else -> "Hadapkan Wajah ke Depan"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFF8FAFC))
    ) {
      Column(
        modifier = Modifier.fillMaxSize()
      ) {
        // Header stays inside the app instead of replacing the whole screen with camera UI.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(navy)
                .padding(horizontal = 20.dp, vertical = 17.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = title,
                color = Color.White,
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(30.dp))
            Text(
                text = instruction,
                color = Color(0xFF527E99),
                fontSize = 23.sp,
                lineHeight = 29.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(9.dp))
            Text(
                text = "Posisikan wajah di dalam lingkaran",
                color = Color(0xFF64748B),
                fontSize = 14.sp,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(24.dp))

            // Live front-camera feed is constrained to a circular portrait frame.
            Box(
                modifier = Modifier
                    .size(252.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFE2E8F0))
                    .border(BorderStroke(5.dp, Color(0xFF5796C7)), CircleShape)
                    .padding(5.dp)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center
            ) {
                AndroidView(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(CircleShape),
                    factory = { previewView }
                )
            }

            Spacer(Modifier.height(24.dp))
            Text(
                text = if (captureError != null) "Posisikan wajah di tengah lingkaran" else msg,
                color = Color(0xFF334155),
                fontSize = 16.sp,
                lineHeight = 23.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White, RoundedCornerShape(14.dp))
                    .border(1.dp, Color(0xFFE2E8F0), RoundedCornerShape(14.dp))
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "Pastikan wajah terlihat jelas dan pencahayaan cukup.",
                color = Color(0xFF64748B),
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.weight(1f))
        }

        Button(
            onClick = onCancel,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 18.dp)
                .height(50.dp),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xFFE8EEF5),
                contentColor = Color(0xFF334155)
            )
        ) {
            Text("Batal", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
      }
      SnackbarHost(
          hostState = snackbarHostState,
          modifier = Modifier
              .align(Alignment.Center)
              .fillMaxWidth()
              .widthIn(max = 440.dp)
              .padding(horizontal = 24.dp)
      )
    }
}
