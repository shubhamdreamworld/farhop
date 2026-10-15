package app.farhop.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.farhop.service.MeshService
import app.farhop.transport.TransportState
import app.farhop.ui.MeshUiState
import app.farhop.ui.Permissions
import app.farhop.ui.theme.farhop

/**
 * Screen title plus the mesh status capsule. Tapping the capsule toggles the
 * mesh service; if permissions are missing it asks for them first.
 */
@Composable
fun MeshHeader(
    title: String,
    state: MeshUiState,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onSubtitleClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val m = MaterialTheme.farhop
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (Permissions.meshGranted(context)) MeshService.start(context)
    }

    Column(
        modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onBackground)
                if (subtitle != null) Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (onSubtitleClick != null) m.signal else m.textMuted,
                    modifier = if (onSubtitleClick != null) Modifier.clickable(onClick = onSubtitleClick) else Modifier,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
            val (label, color, active) = when {
                !state.running -> Triple("Mesh off", m.textMuted, false)
                state.transport == TransportState.ERROR -> Triple("Radio error", m.danger, false)
                state.transport == TransportState.STARTING -> Triple("Starting…", m.queued, true)
                state.authenticatedLinks.isNotEmpty() -> Triple("${state.authenticatedLinks.size} linked", m.signal, true)
                state.anonymousLinks.isNotEmpty() -> Triple("${state.anonymousLinks.size} relaying", m.signal, true)
                state.discovering > 0 -> Triple("Connecting…", m.queued, true)
                state.schedule.advertiseOnly -> Triple("Battery saver", m.queued, false)
                !state.scanning -> Triple("Resting", m.textMuted, true)
                else -> Triple("Listening", m.signal, true)
            }
            Row(
                Modifier
                    .then(if (active && color == m.signal) Modifier.glow(color, radius = 4.dp, alpha = 0.3f) else Modifier)
                    .clip(RoundedCornerShape(999.dp))
                    .background(m.surface3)
                    .border(1.dp, if (active) color.copy(alpha = 0.45f) else m.line, RoundedCornerShape(999.dp))
                    .heightIn(min = 40.dp)
                    .clickable {
                        if (state.running) {
                            MeshService.stop(context)
                        } else if (Permissions.meshGranted(context)) {
                            MeshService.start(context)
                        } else {
                            launcher.launch(Permissions.mesh().toTypedArray())
                        }
                    }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LiveDot(active = active, color = color)
                Text(label, style = MaterialTheme.typography.labelMedium, color = color, fontWeight = FontWeight.SemiBold)
            }
            if (trailing != null) {
                Spacer(Modifier.width(10.dp))
                trailing()
            }
        }
    }
}
