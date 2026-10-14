package app.farhop.ui.talk

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.SettingsVoice
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.farhop.AppContainer
import app.farhop.audio.PttEngine
import app.farhop.ui.MeshUiState
import app.farhop.ui.Permissions
import app.farhop.ui.components.Avatar
import app.farhop.ui.components.EmptyState
import app.farhop.ui.components.MeshHeader
import app.farhop.ui.components.SignalRings
import app.farhop.ui.theme.farhop

@Composable
fun TalkScreen(container: AppContainer, state: MeshUiState) {
    val ptt = container.ptt
    val pttState by ptt.state.collectAsStateWithLifecycle()
    val contacts by container.messages.contacts().collectAsStateWithLifecycle(initialValue = emptyList())
    val m = MaterialTheme.farhop
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current

    val links = state.authenticatedLinks
    var selected by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(links) {
        if (selected == null || links.none { it.endpointId == selected }) selected = links.firstOrNull()?.endpointId
    }
    var micOk by remember { mutableStateOf(Permissions.micGranted(context)) }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { micOk = Permissions.micGranted(context) }

    Column(Modifier.fillMaxSize()) {
        MeshHeader(title = "Talk", state = state, subtitle = "Half-duplex push-to-talk · encrypted per frame")

        if (links.isEmpty()) {
            EmptyState(
                icon = Icons.Rounded.SettingsVoice,
                title = "No one in range",
                body = "Push-to-talk needs a direct link. When another Farhop phone links with you, pick them here and hold to speak.",
                modifier = Modifier.weight(1f),
            )
            return@Column
        }

        // Peer picker
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(links, key = { it.endpointId }) { link ->
                val c = contacts.firstOrNull { it.nodeId == link.nodeId }
                val isSel = link.endpointId == selected
                Row(
                    Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (isSel) m.signal.copy(alpha = 0.16f) else m.surface2)
                        .border(1.dp, if (isSel) m.signal else m.line, RoundedCornerShape(999.dp))
                        .clickable { selected = link.endpointId }
                        .padding(start = 6.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(name = c?.name ?: link.peerName ?: "?", hue = c?.hue ?: 180f, size = 30.dp, verified = c?.verified == true)
                    Spacer(Modifier.width(8.dp))
                    Text(c?.name ?: link.peerName ?: "Unknown", style = MaterialTheme.typography.labelLarge, color = if (isSel) m.signal else MaterialTheme.colorScheme.onSurface)
                }
            }
        }

        val target = links.firstOrNull { it.endpointId == selected }
        val targetContact = contacts.firstOrNull { it.nodeId == target?.nodeId }
        val receivingFrom = pttState.peerEndpointId?.let { ep -> links.firstOrNull { it.endpointId == ep } }
        val receivingContact = contacts.firstOrNull { it.nodeId == receivingFrom?.nodeId }

        Column(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            val mode = pttState.mode
            val caption = when (mode) {
                PttEngine.Mode.TALKING -> "Transmitting to ${targetContact?.name ?: target?.peerName ?: "…"}"
                PttEngine.Mode.RECEIVING -> "${receivingContact?.name ?: receivingFrom?.peerName ?: "Someone"} is talking"
                PttEngine.Mode.IDLE -> if (micOk) "Hold to talk to ${targetContact?.name ?: target?.peerName ?: "…"}" else "Microphone permission needed"
            }
            val accent = when (mode) {
                PttEngine.Mode.TALKING -> m.signal
                PttEngine.Mode.RECEIVING -> m.verified
                PttEngine.Mode.IDLE -> m.textMuted
            }

            val level by animateFloatAsState(pttState.level, animationSpec = spring(stiffness = 600f), label = "level")
            val pressScale by animateFloatAsState(if (mode == PttEngine.Mode.TALKING) 1.08f else 1f, animationSpec = spring(dampingRatio = 0.6f), label = "press")

            Box(Modifier.size(300.dp), contentAlignment = Alignment.Center) {
                SignalRings(
                    Modifier.size(300.dp).scale(1f + level * 0.08f),
                    color = accent,
                    rings = 3,
                    active = mode != PttEngine.Mode.IDLE,
                )
                // Level halo
                Box(
                    Modifier
                        .size(190.dp + (70.dp * level))
                        .background(accent.copy(alpha = if (mode == PttEngine.Mode.IDLE) 0.04f else 0.14f), CircleShape),
                )
                // The button
                Box(
                    Modifier
                        .size(176.dp)
                        .scale(pressScale)
                        .clip(CircleShape)
                        .background(
                            when (mode) {
                                PttEngine.Mode.TALKING -> Brush.radialGradient(listOf(Color(0xFF7CF2DD), m.signal))
                                PttEngine.Mode.RECEIVING -> Brush.radialGradient(listOf(m.verified.copy(alpha = 0.9f), m.verified.copy(alpha = 0.55f)))
                                PttEngine.Mode.IDLE -> Brush.radialGradient(listOf(m.surface4, m.surface3))
                            },
                        )
                        .border(2.dp, if (mode == PttEngine.Mode.IDLE) m.line else Color.White.copy(alpha = 0.35f), CircleShape)
                        .pointerInput(target?.endpointId, micOk) {
                            detectTapGestures(
                                onPress = {
                                    val ep = target?.endpointId ?: return@detectTapGestures
                                    if (!micOk) {
                                        micLauncher.launch(Permissions.microphone.toTypedArray())
                                        return@detectTapGestures
                                    }
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    ptt.startTalking(ep)
                                    try {
                                        tryAwaitRelease()
                                    } finally {
                                        ptt.stopTalking()
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (mode == PttEngine.Mode.RECEIVING) Icons.Rounded.GraphicEq else Icons.Rounded.Mic,
                        contentDescription = "Push to talk",
                        tint = if (mode == PttEngine.Mode.IDLE) m.textMuted else Color(0xFF0B1220),
                        modifier = Modifier.size(56.dp),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(caption, style = MaterialTheme.typography.titleMedium, color = accent, textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(
                when (mode) {
                    PttEngine.Mode.TALKING -> "${pttState.framesSent * PttEngine.FRAME_MS / 1000}s · ${pttState.framesSent} frames"
                    PttEngine.Mode.RECEIVING -> "Release-to-listen · ${pttState.framesReceived} frames"
                    PttEngine.Mode.IDLE -> if (targetContact?.verified == true) "Verified contact · direct link" else "Direct link · not verified in person"
                },
                style = MaterialTheme.typography.bodySmall,
                color = m.textFaint,
                textAlign = TextAlign.Center,
            )
            if (!micOk) {
                TextButton(onClick = { micLauncher.launch(Permissions.microphone.toTypedArray()) }) { Text("Allow microphone", color = m.signal) }
            }
        }
    }
}
