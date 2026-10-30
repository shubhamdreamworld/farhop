package app.farhop.ui.qr

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import android.util.Size
import app.farhop.ui.theme.FarhopTheme
import app.farhop.ui.theme.farhop
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Farhop's own QR scanner: the camera through CameraX, the decoding by ZXing, nothing leaves the
 * phone. It replaced Google's Play-services Code Scanner (`play-services-code-scanner`), which
 * carried Google's "Firelog" usage-reporting transport into the APK.
 *
 * Started by [Qr.scan]; the result is handed back through [pending] and the activity closes on
 * the first code read, on the close button, or on back.
 */
class ScanActivity : ComponentActivity() {
    private val delivered = AtomicBoolean(false)
    private var cameraAllowed by mutableStateOf(false)

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) cameraAllowed = true else deliver(Qr.ScanResult.CameraDenied)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            deliver(Qr.ScanResult.Unavailable("no camera"))
            return
        }
        setContent {
            FarhopTheme(darkTheme = true) {
                BackHandler { deliver(Qr.ScanResult.Cancelled) }
                ScanScreen(cameraAllowed = cameraAllowed, onText = { deliver(Qr.ScanResult.Scanned(it)) }, onClose = { deliver(Qr.ScanResult.Cancelled) })
            }
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) cameraAllowed = true
        else askCamera.launch(Manifest.permission.CAMERA)
    }

    private fun deliver(result: Qr.ScanResult) {
        if (!delivered.compareAndSet(false, true)) return
        pending?.complete(result)
        pending = null
        finish()
    }

    override fun onDestroy() {
        // Killed from outside (system, recents) without a result: the caller must not wait forever.
        if (delivered.compareAndSet(false, true)) { pending?.complete(Qr.ScanResult.Cancelled); pending = null }
        super.onDestroy()
    }

    companion object {
        /** Set by [Qr.scan] just before the activity starts; completed exactly once by it. */
        @Volatile var pending: CompletableDeferred<Qr.ScanResult>? = null
    }
}

@Composable
private fun ScanScreen(cameraAllowed: Boolean, onText: (String) -> Unit, onClose: () -> Unit) {
    val m = MaterialTheme.farhop
    val owner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(Unit) { onDispose { executor.shutdown() } }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (cameraAllowed) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PreviewView(ctx).also { view ->
                        view.scaleType = PreviewView.ScaleType.FILL_CENTER
                        bindCamera(ctx, owner, view, executor, onText)
                    }
                },
            )
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth()) {
                IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Color.White)
                }
            }
            Spacer(Modifier.weight(1f))
            Box(
                Modifier
                    .fillMaxWidth(0.72f)
                    .aspectRatio(1f)
                    .border(2.dp, m.signal, RoundedCornerShape(22.dp)),
            )
            Spacer(Modifier.height(28.dp))
            Text(
                if (cameraAllowed) "Point the camera at the code on your friend's screen." else "Farhop needs the camera to read the code.",
                style = MaterialTheme.typography.bodyLarge, color = Color.White, textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 32.dp),
            )
            Spacer(Modifier.height(6.dp))
            Text("Read on this phone only. Nothing is sent anywhere.", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.7f), textAlign = TextAlign.Center)
            Spacer(Modifier.weight(1.3f))
        }
    }
}

private fun bindCamera(ctx: android.content.Context, owner: LifecycleOwner, view: PreviewView, executor: ExecutorService, onText: (String) -> Unit) {
    val future = ProcessCameraProvider.getInstance(ctx)
    future.addListener({
        val provider = try { future.get() } catch (_: Exception) { return@addListener }
        val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
            .build()
        val found = AtomicBoolean(false)
        analysis.setAnalyzer(executor) { image ->
            try {
                if (!found.get()) QrDecoder.decode(lumaOf(image), image.width, image.height)?.let { text ->
                    if (found.compareAndSet(false, true)) view.post { onText(text) }
                }
            } finally {
                image.close()
            }
        }
        try {
            provider.unbindAll()
            provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
        } catch (_: Exception) {
            // No usable back camera: the frame stays, the user closes the screen.
        }
    }, ContextCompat.getMainExecutor(ctx))
}

/** The Y plane of a YUV_420_888 frame as one byte per pixel, row padding removed. */
private fun lumaOf(image: ImageProxy): ByteArray {
    val plane = image.planes[0]
    val buffer = plane.buffer
    val w = image.width
    val h = image.height
    val out = ByteArray(w * h)
    if (plane.rowStride == w && plane.pixelStride == 1) {
        buffer.get(out, 0, minOf(out.size, buffer.remaining()))
    } else {
        val row = ByteArray(plane.rowStride)
        for (y in 0 until h) {
            buffer.position(y * plane.rowStride)
            val n = minOf(row.size, buffer.remaining())
            buffer.get(row, 0, n)
            if (plane.pixelStride == 1) System.arraycopy(row, 0, out, y * w, minOf(w, n))
            else for (x in 0 until w) out[y * w + x] = row[x * plane.pixelStride]
        }
    }
    return out
}
