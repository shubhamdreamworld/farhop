package app.farhop.ui.walkie

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.farhop.AppContainer
import app.farhop.audio.AudioOutput
import app.farhop.audio.PttEngine
import app.farhop.audio.WalkieController
import app.farhop.ui.MeshUiState
import app.farhop.ui.Permissions
import app.farhop.ui.components.Avatar
import app.farhop.ui.components.LiveDot
import app.farhop.ui.components.OnAccentInk
import app.farhop.ui.components.SectionLabel
import app.farhop.ui.components.SheetHandle
import app.farhop.ui.components.SignalRings
import app.farhop.ui.components.glow
import app.farhop.ui.group.GroupAvatar
import app.farhop.ui.theme.FarhopMotion
import app.farhop.ui.theme.farhop
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The walkie-talkie face: one huge button, the channel in big letters, who
 * can hear you, battery and link bars. High contrast, big targets (gloves),
 * screen stays on, and the layout turns sideways in landscape. The hardware
 * talk key works here too; this screen is just the picture of it.
 */
@Composable
fun WalkieScreen(container: AppContainer, state: MeshUiState, onClose: () -> Unit) {
    val walkie = container.walkie
    val ptt = container.ptt
    val ws by walkie.state.collectAsStateWithLifecycle()
    val pttState by ptt.state.collectAsStateWithLifecycle()
    val m = MaterialTheme.farhop
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    // Screen stays on and VOX may arm only while this screen is open.
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        walkie.setScreenOpen(true)
        onDispose { view.keepScreenOn = false; walkie.setScreenOpen(false) }
    }

    var micOk by remember { mutableStateOf(Permissions.micGranted(context)) }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { micOk = Permissions.micGranted(context) }

    // Short radio notices ("Busy", "Nobody in range").
    var notice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        walkie.events.collect {
            notice = when (it) {
                WalkieController.Event.BUSY -> "Busy · someone is talking"
                WalkieController.Event.OUT_OF_RANGE -> "Nobody in range"
                WalkieController.Event.NO_MIC -> "Open Farhop once to use the talk key"
            }
        }
    }
    LaunchedEffect(notice) { if (notice != null) { delay(2_500); notice = null } }

    var picking by remember { mutableStateOf(false) }

    val mode = pttState.mode
    val links = state.authenticatedLinks
    val talkerName = if (mode == PttEngine.Mode.RECEIVING) links.firstOrNull { it.endpointId == pttState.peerEndpointId }?.peerName ?: "Someone" else null
    val accent = when (mode) {
        PttEngine.Mode.TALKING -> m.signal
        PttEngine.Mode.RECORDING -> m.queued
        PttEngine.Mode.RECEIVING, PttEngine.Mode.REPLAY -> m.verified
        PttEngine.Mode.VOX -> m.queued
        PttEngine.Mode.IDLE -> if (ws.inRange) m.signal else m.textMuted
    }
    val caption = when {
        notice != null -> notice!!
        mode == PttEngine.Mode.TALKING -> if (ws.latched) "Transmitting · tap to stop" else "Transmitting"
        mode == PttEngine.Mode.RECORDING -> "Recording · sent as text"
        mode == PttEngine.Mode.RECEIVING -> "$talkerName is talking"
        mode == PttEngine.Mode.REPLAY -> "Replaying"
        mode == PttEngine.Mode.VOX -> "Listening for your voice"
        !micOk -> "Microphone needed"
        !ws.inRange -> if (ws.channel?.isGroup == false && ptt.voiceToTextAvailable()) "Out of range · hold to send as text" else "Out of range"
        else -> "Hold to talk"
    }
    val captionColor = if (notice != null) m.queued else accent

    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        val landscape = maxWidth > maxHeight
        val buttonSize = minOf(maxWidth, maxHeight) * 0.52f

        val header: @Composable () -> Unit = {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose, modifier = Modifier.size(56.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close walkie", modifier = Modifier.size(28.dp))
                }
                Spacer(Modifier.weight(1f))
                Battery(ws.battery, ws.charging)
                Spacer(Modifier.width(10.dp))
                LinkBars(ws.bars, accent = if (ws.inRange) m.signal else m.textFaint)
                Spacer(Modifier.width(8.dp))
            }
        }

        val channelBlock: @Composable () -> Unit = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .clickable { picking = true }
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        ws.channelName,
                        style = MaterialTheme.typography.displayMedium.copy(fontSize = if (landscape) 30.sp else 36.sp, lineHeight = if (landscape) 34.sp else 42.sp),
                        color = MaterialTheme.colorScheme.onBackground,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(6.dp))
                    Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Change channel", tint = m.signal, modifier = Modifier.size(32.dp))
                }
                val who = when {
                    ws.channel == null -> "Add a friend to get a channel"
                    ws.linkedNames.isEmpty() -> "Nobody in range"
                    ws.channel?.isGroup == true -> "${ws.linkedNames.size} of ${(ws.channel?.memberIds?.size ?: 1) - 1} can hear you · ${ws.linkedNames.joinToString(", ")}"
                    else -> "In range"
                }
                Text(
                    who,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (ws.inRange) m.signal else m.queued,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        val button: @Composable () -> Unit = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                BigButton(
                    size = buttonSize,
                    mode = mode,
                    level = pttState.level,
                    accent = accent,
                    enabled = micOk,
                    onDown = {
                        if (!micOk) micLauncher.launch(Permissions.microphone.toTypedArray()) else walkie.buttonDown()
                    },
                    onUp = { walkie.buttonUp() },
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    caption.uppercase(),
                    style = MaterialTheme.typography.headlineSmall,
                    color = captionColor,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                if (!micOk) {
                    TextButton(onClick = { micLauncher.launch(Permissions.microphone.toTypedArray()) }) { Text("Allow microphone", color = m.signal, style = MaterialTheme.typography.titleMedium) }
                }
            }
        }

        val controls: @Composable () -> Unit = {
            val s = ws.settings
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            ) {
                // Tablets have no earpiece: then there is nothing to switch, so the chip is not shown at all.
                val earpieceOk = remember { walkie.hasEarpiece() }
                if (earpieceOk) BigChip(
                    label = if (s.output == AudioOutput.EARPIECE) "Earpiece" else "Speaker",
                    icon = if (s.output == AudioOutput.EARPIECE) Icons.Rounded.Hearing else Icons.Rounded.VolumeUp,
                    active = s.output == AudioOutput.EARPIECE,
                    enabled = true,
                    modifier = Modifier.weight(1f),
                ) { scope.launch { walkie.setOutput(if (s.output == AudioOutput.EARPIECE) AudioOutput.SPEAKER else AudioOutput.EARPIECE) } }
                BigChip(label = "Loud", icon = Icons.Rounded.Campaign, active = s.loud, enabled = s.output == AudioOutput.SPEAKER, modifier = Modifier.weight(1f)) {
                    scope.launch { walkie.setLoud(!s.loud) }
                }
                val replayMs = pttState.replayMs
                BigChip(
                    label = if (replayMs > 0) "Replay ${(replayMs + 500) / 1000}s" else "Replay",
                    icon = Icons.Rounded.Replay,
                    active = mode == PttEngine.Mode.REPLAY,
                    enabled = replayMs > 0 && (mode == PttEngine.Mode.IDLE || mode == PttEngine.Mode.REPLAY),
                    modifier = Modifier.weight(1f),
                ) { if (mode == PttEngine.Mode.REPLAY) ptt.stopReplay() else ptt.replayLast() }
            }
        }

        if (landscape) {
            Column(Modifier.fillMaxSize()) {
                header()
                Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        channelBlock()
                        Spacer(Modifier.height(16.dp))
                        controls()
                    }
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) { button() }
                }
            }
        } else {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                header()
                Spacer(Modifier.height(4.dp))
                channelBlock()
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { button() }
                controls()
                Spacer(Modifier.height(6.dp))
            }
        }
    }

    if (picking) {
        ChannelSheet(container, state, current = ws.channel?.key, onPick = { key -> scope.launch { walkie.setChannel(key) }; picking = false }, onDismiss = { picking = false })
    }
}

@Composable
private fun BigButton(size: androidx.compose.ui.unit.Dp, mode: PttEngine.Mode, level: Float, accent: Color, enabled: Boolean, onDown: () -> Unit, onUp: () -> Unit) {
    val m = MaterialTheme.farhop
    val live = mode != PttEngine.Mode.IDLE
    val pressed = mode == PttEngine.Mode.TALKING || mode == PttEngine.Mode.RECORDING
    val lvl by animateFloatAsState(level, animationSpec = tween(FarhopMotion.fast), label = "level")
    val pressScale by animateFloatAsState(if (pressed) 1.06f else 1f, animationSpec = tween(FarhopMotion.normal), label = "press")
    val ring by animateColorAsState(if (live) accent else m.lineBright, animationSpec = tween(FarhopMotion.normal), label = "ring")
    Box(Modifier.size(size * 1.3f), contentAlignment = Alignment.Center) {
        SignalRings(Modifier.size(size * 1.3f).scale(1f + lvl * 0.06f), color = accent, rings = 3, active = live)
        Box(Modifier.size(size * (0.8f + 0.3f * lvl)).background(accent.copy(alpha = if (live) 0.16f else 0.05f), CircleShape))
        Box(
            Modifier
                .size(size)
                .scale(pressScale)
                .then(if (live) Modifier.glow(accent, radius = 18.dp, alpha = 0.5f) else Modifier)
                .clip(CircleShape)
                .background(
                    when (mode) {
                        PttEngine.Mode.TALKING -> Brush.radialGradient(listOf(Color(0xFF9DF7FF), m.signal))
                        PttEngine.Mode.RECORDING, PttEngine.Mode.VOX -> Brush.radialGradient(listOf(m.queued, m.queued.copy(alpha = 0.7f)))
                        PttEngine.Mode.RECEIVING, PttEngine.Mode.REPLAY -> Brush.radialGradient(listOf(m.verified, m.verified.copy(alpha = 0.65f)))
                        PttEngine.Mode.IDLE -> Brush.radialGradient(listOf(m.surface4, m.surface3))
                    },
                )
                .border(4.dp, ring, CircleShape)
                .pointerInput(enabled) {
                    detectTapGestures(onPress = {
                        onDown()
                        try { tryAwaitRelease() } finally { onUp() }
                    })
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                when (mode) {
                    PttEngine.Mode.RECEIVING, PttEngine.Mode.REPLAY -> Icons.Rounded.GraphicEq
                    PttEngine.Mode.VOX -> Icons.Rounded.Hearing
                    else -> Icons.Rounded.Mic
                },
                contentDescription = "Push to talk",
                tint = if (live) OnAccentInk else MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.size(size * 0.36f),
            )
        }
    }
}

/** 56 dp tall toggle chip, readable with gloves on. */
@Composable
private fun BigChip(label: String, icon: ImageVector, active: Boolean, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val m = MaterialTheme.farhop
    val tint = when { !enabled -> m.textFaint; active -> m.onSignal; else -> MaterialTheme.colorScheme.onBackground }
    Row(
        modifier
            .then(if (active && enabled) Modifier.glow(m.signal, radius = 4.dp, alpha = 0.3f) else Modifier)
            .clip(RoundedCornerShape(16.dp))
            .background(if (active && enabled) m.signal else m.surface3)
            .border(1.dp, if (active && enabled) m.signal else m.lineBright, RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.titleSmall, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Battery(pct: Int, charging: Boolean) {
    val m = MaterialTheme.farhop
    if (pct < 0) return
    val color = when { charging -> m.signal; pct <= 15 -> m.danger; pct <= 30 -> m.queued; else -> MaterialTheme.colorScheme.onBackground }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(if (charging) Icons.Rounded.BatteryChargingFull else Icons.Rounded.BatteryFull, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
        Text("$pct%", style = MaterialTheme.typography.titleMedium, color = color, fontWeight = FontWeight.SemiBold)
    }
}

/** Four bars, like a phone's signal meter. */
@Composable
private fun LinkBars(bars: Int, accent: Color) {
    val m = MaterialTheme.farhop
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        for (i in 1..4) {
            Box(Modifier.width(6.dp).height((6 + i * 5).dp).clip(RoundedCornerShape(2.dp)).background(if (i <= bars) accent else m.surface4))
        }
    }
}

/** Friends and groups in one list; a friend is a channel of one. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ChannelSheet(container: AppContainer, state: MeshUiState, current: String?, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val m = MaterialTheme.farhop
    val friends by remember() { container.messages.friends() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val groups by remember { container.db.groups().observeAll() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val linked = remember(state.links) { state.authenticatedLinks.filter { it.friend }.mapNotNull { it.nodeId }.toSet() }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = m.surface2, dragHandle = { SheetHandle() }) {
        LazyColumn(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            item { Text("Channel", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
            val joined = groups.filter { it.joined }
            if (joined.isNotEmpty()) {
                item { SectionLabel("Groups · everyone in range hears you", Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) }
                items(joined, key = { "g" + it.id }) { g ->
                    val key = WalkieController.groupKey(g.id)
                    ChannelRow(name = g.name, sub = "Group", selected = key == current, live = false, onClick = { onPick(key) }) { GroupAvatar(g.hue, 44.dp) }
                }
            }
            val people = friends.filter { !it.blocked }.sortedWith(compareByDescending<app.farhop.data.db.ContactEntity> { it.nodeId in linked }.thenByDescending { it.lastSeenAt })
            item { SectionLabel("Friends", Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) }
            items(people, key = { "c" + it.nodeId }) { c ->
                val key = WalkieController.channelKey(c.nodeId)
                val live = c.nodeId in linked
                ChannelRow(name = c.name, sub = if (live) "In range" else "Out of range", selected = key == current, live = live, onClick = { onPick(key) }) {
                    Avatar(name = c.name, hue = c.hue, size = 44.dp, verified = c.verified, live = live)
                }
            }
            if (people.isEmpty() && joined.isEmpty()) {
                item { Text("Add a friend first (Chats → +).", color = m.textMuted, modifier = Modifier.padding(20.dp)) }
            }
        }
    }
}

@Composable
private fun ChannelRow(name: String, sub: String, selected: Boolean, live: Boolean, onClick: () -> Unit, avatar: @Composable () -> Unit) {
    val m = MaterialTheme.farhop
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 64.dp).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        avatar()
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleLarge, color = if (selected) m.signal else MaterialTheme.colorScheme.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (live) { LiveDot(active = true); Spacer(Modifier.width(6.dp)) }
                Text(sub, style = MaterialTheme.typography.bodyMedium, color = if (live) m.signal else m.textMuted)
            }
        }
        if (selected) Text("✓", style = MaterialTheme.typography.headlineSmall, color = m.signal)
    }
}
