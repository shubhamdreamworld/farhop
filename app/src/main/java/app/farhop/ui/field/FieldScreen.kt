package app.farhop.ui.field

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Sos
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.farhop.AppContainer
import app.farhop.audio.PttEngine
import app.farhop.ui.MeshUiState
import app.farhop.ui.MeshViewModel
import app.farhop.ui.Permissions
import app.farhop.ui.theme.farhop
import kotlinx.coroutines.delay

/**
 * The fast-action dashboard: three buttons big enough for gloves, cold
 * fingers and panic. Hold to talk, hold SOS for two seconds, open the radar.
 * A sun/moon toggle switches the night palette.
 */
@Composable
fun FieldScreen(container: AppContainer, state: MeshUiState, vm: MeshViewModel, onOpenRadar: () -> Unit, onOpenSos: () -> Unit) {
    val m = MaterialTheme.farhop
    val context = LocalContext.current
    val walkie by container.walkie.state.collectAsStateWithLifecycle()
    val ptt by container.ptt.state.collectAsStateWithLifecycle()
    val active by container.sos.active.collectAsStateWithLifecycle()
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }
    var arming by remember { mutableStateOf(false) }
    // Why a press bounced back: the walkie layer says so, the dashboard shows it.
    var notice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        container.walkie.events.collect {
            notice = when (it) {
                app.farhop.audio.WalkieController.Event.BUSY -> "Busy: someone is talking"
                app.farhop.audio.WalkieController.Event.OUT_OF_RANGE -> if (walkie.channel == null) "Pick a friend on the Talk tab first" else "${walkie.channel?.name} is out of range"
                app.farhop.audio.WalkieController.Event.NO_MIC -> "Allow the microphone to talk"
            }
        }
    }
    LaunchedEffect(notice) { if (notice != null) { delay(3_000); notice = null } }
    var armProgress by remember { mutableStateOf(0f) }

    LaunchedEffect(arming) {
        if (!arming) { armProgress = 0f; return@LaunchedEffect }
        val start = System.currentTimeMillis()
        while (arming && armProgress < 1f) {
            armProgress = ((System.currentTimeMillis() - start) / ARM_MS.toFloat()).coerceAtMost(1f)
            delay(30)
        }
        if (arming && armProgress >= 1f) {
            arming = false
            if (active == null) onOpenSos()
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).windowInsetsPadding(WindowInsets.statusBars).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Field", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    buildString {
                        append(if (state.authenticatedLinks.isEmpty()) "No one in range" else "${state.authenticatedLinks.size} in range")
                        walkie.channel?.let { append(" · ${it.name}") }
                    },
                    style = MaterialTheme.typography.bodySmall, color = m.textMuted,
                )
            }
            IconButton(onClick = { vm.setNightMode(!state.settings.nightMode) }) {
                Icon(if (state.settings.nightMode) Icons.Rounded.WbSunny else Icons.Rounded.DarkMode, contentDescription = if (state.settings.nightMode) "Day colours" else "Night mode", tint = m.signal)
            }
        }
        Spacer(Modifier.height(12.dp))

        // Hold to talk
        val talking = ptt.mode == PttEngine.Mode.TALKING
        val receiving = ptt.mode == PttEngine.Mode.RECEIVING
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1.4f)
                .clip(RoundedCornerShape(28.dp))
                .background(if (talking) m.signal else if (receiving) m.queued.copy(alpha = 0.25f) else m.surface2)
                .border(2.dp, if (talking) m.signal else m.lineBright, RoundedCornerShape(28.dp))
                .pointerInput(Unit) {
                    detectTapGestures(onPress = {
                        if (!Permissions.micGranted(context)) { micLauncher.launch(Permissions.microphone.toTypedArray()); return@detectTapGestures }
                        container.walkie.buttonDown()
                        tryAwaitRelease()
                        container.walkie.buttonUp()
                    })
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.Mic, contentDescription = null, tint = if (talking) m.onSignal else m.signal, modifier = Modifier.size(64.dp))
                Spacer(Modifier.height(8.dp))
                Text(if (talking) "TALKING" else if (receiving) "LISTENING" else notice ?: "HOLD TO TALK", fontSize = 28.sp, fontWeight = FontWeight.Black, color = if (talking) m.onSignal else MaterialTheme.colorScheme.onSurface, letterSpacing = 2.sp)
                Text(
                    when {
                        walkie.channel == null -> "Pick a friend on the Talk tab first"
                        walkie.endpoints.isEmpty() -> "${walkie.channel?.name} is out of range · words go as text if possible"
                        walkie.channel?.isGroup == true -> "Live to ${walkie.endpoints.size} in ${walkie.channel?.name}"
                        else -> "Live to ${walkie.channel?.name}"
                    },
                    style = MaterialTheme.typography.bodySmall, color = if (talking) m.onSignal.copy(alpha = 0.8f) else m.textMuted,
                )
            }
        }
        Spacer(Modifier.height(12.dp))

        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // SOS: hold two seconds
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxSize()
                    .clip(RoundedCornerShape(28.dp))
                    .background(if (active != null) m.danger else m.danger.copy(alpha = 0.18f))
                    .border(2.dp, m.danger, RoundedCornerShape(28.dp))
                    .pointerInput(active) {
                        detectTapGestures(
                            onPress = { if (active == null) { arming = true; tryAwaitRelease(); arming = false } },
                            onTap = { if (active != null) onOpenSos() },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (arming) Box(Modifier.fillMaxWidth(armProgress).fillMaxSize().background(m.danger.copy(alpha = 0.5f)))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Rounded.Sos, contentDescription = null, tint = if (active != null) Color.White else m.danger, modifier = Modifier.size(56.dp))
                    Spacer(Modifier.height(6.dp))
                    Text(if (active != null) "SOS ON" else "SOS", fontSize = 26.sp, fontWeight = FontWeight.Black, color = if (active != null) Color.White else m.danger, letterSpacing = 2.sp)
                    Text(if (active != null) "tap for details" else "hold 2 s", style = MaterialTheme.typography.bodySmall, color = if (active != null) Color.White.copy(alpha = 0.85f) else m.textMuted, textAlign = TextAlign.Center)
                }
            }
            // Radar
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxSize()
                    .clip(RoundedCornerShape(28.dp))
                    .background(m.surface2)
                    .border(2.dp, m.lineBright, RoundedCornerShape(28.dp))
                    .clickable(onClick = onOpenRadar),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Rounded.Explore, contentDescription = null, tint = m.signal, modifier = Modifier.size(56.dp))
                    Spacer(Modifier.height(6.dp))
                    Text("RADAR", fontSize = 26.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
                    Text("where friends are", style = MaterialTheme.typography.bodySmall, color = m.textMuted, textAlign = TextAlign.Center)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            if (state.settings.nightMode) "Night mode: black screen, red light. Tap the sun to go back." else "Volume key and headset button also talk while Walkie mode is on.",
            style = MaterialTheme.typography.labelSmall, color = m.textFaint, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
        )
    }
}

private const val ARM_MS = 2000L
