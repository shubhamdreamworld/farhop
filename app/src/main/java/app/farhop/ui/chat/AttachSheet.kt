package app.farhop.ui.chat

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.farhop.protocol.Media
import app.farhop.ui.theme.farhop
import java.io.File

enum class AttachChoice { PHOTO_GALLERY, PHOTO_CAMERA, CLIP_GALLERY, CLIP_CAMERA }

/** "Add a photo or clip": four plain choices with what each one costs. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttachSheet(directLink: Boolean, onPick: (AttachChoice) -> Unit, onDismiss: () -> Unit) {
    val m = MaterialTheme.farhop
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = m.surface2) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
            Text("Send a photo or clip", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                "Photos are shrunk to about ${Media.MAX_IMAGE_BYTES / 1024} KB and travel through the mesh like a message. " +
                    "Clips (up to ${Media.MAX_VIDEO_MS / 1000} s) only go when you are directly linked, so nobody else's phone carries them.",
                style = MaterialTheme.typography.bodyMedium, color = m.textMuted,
            )
            Spacer(Modifier.height(16.dp))
            Option(Icons.Rounded.PhotoCamera, "Take a photo", "Opens your camera", m) { onPick(AttachChoice.PHOTO_CAMERA) }
            Option(Icons.Rounded.Image, "Photo from gallery", "Pick one picture", m) { onPick(AttachChoice.PHOTO_GALLERY) }
            Option(
                Icons.Rounded.Videocam, "Record a short clip",
                if (directLink) "Up to ${Media.MAX_VIDEO_MS / 1000} seconds · you are linked now" else "Up to ${Media.MAX_VIDEO_MS / 1000} seconds · sends when you are directly linked",
                m,
            ) { onPick(AttachChoice.CLIP_CAMERA) }
            Option(Icons.Rounded.VideoLibrary, "Clip from gallery", "Must be short and under ${Media.MAX_VIDEO_BYTES / 1_000_000} MB", m) { onPick(AttachChoice.CLIP_GALLERY) }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun Option(icon: ImageVector, title: String, subtitle: String, m: app.farhop.ui.theme.FarhopExtras, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(m.surface3)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = m.signal, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = m.textMuted)
        }
    }
}

/** Where the camera app writes before Farhop shrinks and encrypts the result. */
object Capture {
    fun newTarget(context: Context, ext: String): Uri {
        val dir = File(context.cacheDir, "capture").apply { mkdirs() }
        dir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 60 * 60 * 1000) it.delete() }
        val f = File(dir, "cap_${System.currentTimeMillis()}.$ext")
        return FileProvider.getUriForFile(context, "${context.packageName}.files", f)
    }

    fun discard(context: Context, uri: Uri) {
        runCatching { context.contentResolver.delete(uri, null, null) }
    }

    /** Video capture with Farhop's limits: low quality, short, small. */
    class RecordClip : ActivityResultContract<Uri, Boolean>() {
        override fun createIntent(context: Context, input: Uri): Intent =
            Intent(MediaStore.ACTION_VIDEO_CAPTURE)
                .putExtra(MediaStore.EXTRA_OUTPUT, input)
                .putExtra(MediaStore.EXTRA_DURATION_LIMIT, Media.MAX_VIDEO_MS / 1000)
                .putExtra(MediaStore.EXTRA_VIDEO_QUALITY, 0)
                .putExtra(MediaStore.EXTRA_SIZE_LIMIT, Media.MAX_VIDEO_BYTES.toLong())
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)

        override fun parseResult(resultCode: Int, intent: Intent?): Boolean = resultCode == Activity.RESULT_OK
    }
}
