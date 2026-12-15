package com.belgindorayaabsen

import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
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
    var msg by remember { mutableStateOf("Memulai kamera...") }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val analyzer = remember {
        LivenessAnalyzer(engine, samples, challenges, { msg = it }, { r -> ContextCompat.getMainExecutor(ctx).execute { onResult(r) } })
    }
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    DisposableEffect(Unit) {
        onDispose { provider?.unbindAll(); executor.shutdown() }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(modifier = Modifier.fillMaxSize(), factory = { c ->
            val pv = PreviewView(c)
            val future = ProcessCameraProvider.getInstance(c)
            future.addListener({
                val prov: ProcessCameraProvider = future.get()
                provider = prov
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(pv.surfaceProvider) }
                @Suppress("DEPRECATION")
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(480, 640))
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build().also { it.setAnalyzer(executor, analyzer) }
                prov.unbindAll()
                prov.bindToLifecycle(owner, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis)
            }, ContextCompat.getMainExecutor(c))
            pv
        })
        Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color(0x99000000)).padding(16.dp)) {
            Text(title, color = Color.White, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(msg, color = Color.White, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Start)
        }
        Button(onClick = onCancel, modifier = Modifier.align(Alignment.BottomCenter).padding(24.dp)) { Text("Batal") }
    }
}
