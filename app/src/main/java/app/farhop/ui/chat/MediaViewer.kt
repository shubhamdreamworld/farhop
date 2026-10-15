package app.farhop.ui.chat

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.farhop.data.MessagesRepository
import app.farhop.protocol.Media
import java.io.File

/**
 * Full-screen photo or clip. Bytes are decrypted into memory for photos; a
 * clip is decrypted to a short-lived cache file for the system player and
 * deleted the moment this closes.
 */
@Composable
fun MediaViewer(repo: MessagesRepository, mediaId: String, mime: String, onClose: () -> Unit) {
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var file by remember { mutableStateOf<File?>(null) }
    var failed by remember { mutableStateOf(false) }
    val video = Media.isVideo(mime)

    LaunchedEffect(mediaId) {
        if (video) {
            file = repo.playable(mediaId)
            if (file == null) failed = true
        } else {
            val bytes = repo.loadMedia(mediaId)
            bitmap = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            if (bitmap == null) failed = true
        }
    }
    DisposableEffect(mediaId) { onDispose { if (video) repo.discardPlayable(mediaId) } }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
            when {
                failed -> Text("Could not open this.", color = Color.White, style = MaterialTheme.typography.bodyLarge)
                video && file != null -> AndroidView(
                    factory = { ctx ->
                        VideoView(ctx).apply {
                            setVideoPath(file!!.absolutePath)
                            setOnPreparedListener { it.isLooping = true; start() }
                            setOnErrorListener { _, _, _ -> failed = true; true }
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                bitmap != null -> Image(bitmap!!.asImageBitmap(), contentDescription = "Photo", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                else -> CircularProgressIndicator(color = Color.White)
            }
            IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).windowInsetsPadding(WindowInsets.statusBars).padding(8.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Color.White)
            }
        }
    }
}
