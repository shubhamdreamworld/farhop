package app.farhop.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AltRoute
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.farhop.data.db.MessageState
import app.farhop.ui.theme.farhop
import java.text.DateFormat
import java.util.Date

/** The one place that maps delivery states to words, icons and colours. */
object DeliveryUi {
    data class Look(val label: String, val icon: ImageVector)

    fun look(state: Int): Look = when (state) {
        MessageState.QUEUED -> Look("Queued", Icons.Rounded.Schedule)
        MessageState.SENT_TO_PEER -> Look("Sent", Icons.Rounded.Check)
        MessageState.RELAYED -> Look("Carried by relay", Icons.Rounded.AltRoute)
        MessageState.DELIVERED -> Look("Delivered", Icons.Rounded.DoneAll)
        MessageState.EXPIRED -> Look("Expired", Icons.Rounded.ErrorOutline)
        MessageState.FAILED -> Look("Failed", Icons.Rounded.ErrorOutline)
        else -> Look("", Icons.Rounded.Check)
    }

    @Composable
    fun color(state: Int): Color {
        val m = MaterialTheme.farhop
        return when (state) {
            MessageState.QUEUED, MessageState.RELAYED -> m.queued
            MessageState.DELIVERED -> m.signal
            MessageState.EXPIRED, MessageState.FAILED -> m.danger
            else -> m.textMuted
        }
    }
}

@Composable
fun DeliveryGlyph(state: Int, modifier: Modifier = Modifier, size: androidx.compose.ui.unit.Dp = 14.dp) {
    val look = DeliveryUi.look(state)
    Row(modifier) {
        Icon(look.icon, contentDescription = look.label, tint = DeliveryUi.color(state), modifier = Modifier.size(size))
    }
}

fun formatTime(at: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))

fun formatRelative(at: Long, now: Long = System.currentTimeMillis()): String {
    val d = now - at
    return when {
        d < 60_000 -> "now"
        d < 3_600_000 -> "${d / 60_000}m"
        d < 86_400_000 -> "${d / 3_600_000}h"
        d < 7 * 86_400_000L -> "${d / 86_400_000}d"
        else -> DateFormat.getDateInstance(DateFormat.SHORT).format(Date(at))
    }
}

fun formatBytes(b: Long): String = when {
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> "${b / 1024} KB"
    else -> String.format(java.util.Locale.US, "%.1f MB", b / (1024.0 * 1024.0))
}
