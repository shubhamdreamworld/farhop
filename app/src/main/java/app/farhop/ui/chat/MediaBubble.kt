package app.farhop.ui.chat

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import app.farhop.data.MediaUi
import app.farhop.protocol.Media
import app.farhop.ui.theme.farhop

/**
 * A photo or clip inside a bubble: the thumbnail at once, a progress ring
 * while slices arrive, a play badge for clips, and a plain note when a clip
 * is waiting for a direct link.
 */
@Composable
fun MediaBubble(media: MediaUi, linked: Boolean, width: androidx.compose.ui.unit.Dp) {
    val m = MaterialTheme.farhop
    val thumb = remember(media.thumb) { media.thumb?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }
    val ratio = if (media.width > 0 && media.height > 0) (media.width.toFloat() / media.height).coerceIn(0.5f, 2f) else 1f
    val video = Media.isVideo(media.mime)
    if (Media.isAudio(media.mime)) {
        // A voice note: play button, duration, arrival progress.
        Row(Modifier.width(width).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(if (media.complete) m.signal else m.surface3), contentAlignment = Alignment.Center) {
                if (media.complete) Icon(Icons.Rounded.PlayArrow, contentDescription = "Play", tint = m.onSignal, modifier = Modifier.size(26.dp))
                else CircularProgressIndicator(progress = { if (media.chunks > 0) media.received.toFloat() / media.chunks else 0f }, color = m.signal, trackColor = m.line, modifier = Modifier.size(28.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column {
                Text("Voice note", style = MaterialTheme.typography.titleSmall)
                Text(if (media.complete) "${(media.durationMs + 500) / 1000} s · tap to play" else "Arriving ${media.received}/${media.chunks}", style = MaterialTheme.typography.labelSmall, color = m.textMuted)
            }
        }
        return
    }
    Column {
        Box(
            Modifier
                .width(width)
                .aspectRatio(ratio)
                .clip(RoundedCornerShape(14.dp))
                .background(m.surface3),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null) {
                Image(thumb.asImageBitmap(), contentDescription = if (video) "Clip" else "Photo", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            when {
                !media.complete -> {
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
                    val fraction = if (media.chunks > 0) media.received.toFloat() / media.chunks else 0f
                    CircularProgressIndicator(progress = { fraction }, color = m.signal, trackColor = Color.White.copy(alpha = 0.25f), modifier = Modifier.size(40.dp))
                }
                video -> {
                    Box(Modifier.size(44.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = "Play", tint = Color.White, modifier = Modifier.size(28.dp))
                    }
                }
            }
            if (video && media.durationMs > 0) {
                Text(
                    "${(media.durationMs + 500) / 1000}s",
                    style = MaterialTheme.typography.labelSmall, color = Color.White,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.5f)).padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
        }
        val note = when {
            media.complete -> null
            media.outgoing && media.direct && !linked -> "Clip · sends when you are linked"
            media.outgoing -> null
            media.direct && !linked -> "Clip · arrives when you are linked (${media.received}/${media.chunks})"
            else -> "Receiving ${media.received}/${media.chunks}"
        }
        if (note != null) {
            Spacer(Modifier.padding(top = 4.dp))
            Row { Text(note, style = MaterialTheme.typography.labelSmall, color = m.textMuted) }
        }
    }
}
