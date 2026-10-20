package app.farhop.ui.talk

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.SettingsVoice
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import app.farhop.audio.Transcriber
import app.farhop.ui.MeshUiState
import app.farhop.ui.Permissions
import app.farhop.ui.components.Avatar
import app.farhop.ui.components.EmptyState
import app.farhop.ui.components.MeshHeader
import app.farhop.ui.components.SignalRings
import app.farhop.ui.theme.farhop
import app.farhop.ui.theme.LocalReducedMotion
import app.farhop.ui.components.OnAccentInk
import app.farhop.ui.components.glow
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Push-to-talk. A contact with a direct link gets live voice; one that is out
 * of range gets the burst transcribed on this phone and sent as a text bundle
 * through the mesh (see [PttEngine.startRecording]). After a live burst the
 * same transcript can be sent on demand with "Send as message".
 */
@Composable
fun TalkScreen(container: AppContainer, state: MeshUiState, onOpenWalkie: () -> Unit = {}) {
    val ptt = container.ptt
    val pttState by ptt.state.collectAsStateWithLifecycle()
    val lastBurst by ptt.lastBurst.collectAsStateWithLifecycle()
    val transcribing by ptt.transcribing.collectAsStateWithLifecycle()
    val contacts by remember() { container.messages.contacts() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val m = MaterialTheme.farhop
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val links = state.authenticatedLinks
    val voiceToText = remember { ptt.voiceToTextAvailable() }

    // Everyone we can talk to: linked contacts first, then the rest by recency. Blocked contacts stay out.
    val entries = remember(contacts, links) {
        val linked = links.mapNotNull { it.nodeId }.toSet()
        contacts.filter { !it.blocked && it.mutual }.sortedWith(compareByDescending<app.farhop.data.db.ContactEntity> { it.nodeId in linked }.thenByDescending { it.lastSeenAt })
    }
    // The person picked here is the walkie channel too, so the Field tab's big button and the
    // volume key talk to the same friend. Groups chosen on the Walkie screen stay as they are.
    val walkieState by container.walkie.state.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(entries, walkieState.channel?.key) {
        val fromWalkie = walkieState.channel?.takeIf { !it.isGroup }?.memberIds?.firstOrNull()
        if (fromWalkie != null && entries.any { it.nodeId == fromWalkie }) selected = fromWalkie
        if (selected == null || entries.none { it.nodeId == selected }) selected = entries.firstOrNull()?.nodeId
    }
    val pick: (String) -> Unit = { id ->
        selected = id
        scope.launch { container.walkie.setChannel(app.farhop.audio.WalkieController.channelKey(id)) }
    }
    var micOk by remember { mutableStateOf(Permissions.micGranted(context)) }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { micOk = Permissions.micGranted(context) }

    // Outcome of the last voice-to-text attempt, shown for a few seconds.
    var notice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { ptt.notices.collect { notice = it } }
    LaunchedEffect(notice) {
        if (notice != null) {
            delay(5_000)
            notice = null
        }
    }

    Column(Modifier.fillMaxSize()) {
        MeshHeader(title = "Talk", state = state, subtitle = "Pick a friend, hold the button, speak, let go")

        // The walkie face: big button, channels, hardware key. One tap away, always.
        val walkieOn by container.walkie.settings.collectAsStateWithLifecycle()
        Row(
            Modifier
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(m.surface2)
                .border(1.dp, if (walkieOn.enabled) m.signal.copy(alpha = 0.55f) else m.lineBright, RoundedCornerShape(16.dp))
                .clickable(onClick = onOpenWalkie)
                .heightIn(min = 56.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Radio, contentDescription = null, tint = m.signal, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Full-screen walkie", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (walkieOn.enabled) "Walkie mode is on · the volume key talks" else "Bigger button, groups, replay · the volume key can talk too (Settings → Voice)",
                    style = MaterialTheme.typography.bodySmall, color = m.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = m.signal)
        }

        if (entries.isEmpty()) {
            EmptyState(
                icon = Icons.Rounded.SettingsVoice,
                title = "No friends to talk to yet",
                body = "Add a friend first (Chats → +). Then hold the button to talk when they're in range; when they're not, your words go as a text message.",
                modifier = Modifier.weight(1f),
            )
            return@Column
        }

        // Peer picker
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(entries, key = { it.nodeId }) { c ->
                val isSel = c.nodeId == selected
                val live = links.any { it.nodeId == c.nodeId }
                Row(
                    Modifier
                        .then(if (isSel) Modifier.glow(m.signal, radius = 4.dp, alpha = 0.3f) else Modifier)
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (isSel) m.signal.copy(alpha = 0.16f) else m.surface2)
                        .border(1.dp, if (isSel) m.signal else m.lineBright, RoundedCornerShape(999.dp))
                        .clickable { pick(c.nodeId) }
                        .heightIn(min = 48.dp)
                        .padding(start = 6.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(name = c.name, hue = c.hue, size = 30.dp, verified = c.verified, live = live)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        c.name,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isSel) m.signal else if (live) MaterialTheme.colorScheme.onSurface else m.textMuted,
                    )
                }
            }
        }

        val targetContact = entries.firstOrNull { it.nodeId == selected }
        val targetLink = links.firstOrNull { it.nodeId == selected }
        val targetName = targetContact?.name ?: "…"
        val receivingFrom = pttState.peerEndpointId?.let { ep -> links.firstOrNull { it.endpointId == ep } }
        val receivingContact = contacts.firstOrNull { it.nodeId == receivingFrom?.nodeId }
        // Out of range and nothing on this phone can turn speech into text: say so instead of recording into the void.
        val canRecordForText = targetLink != null || voiceToText

        Column(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            val mode = pttState.mode
            val caption = when {
                mode == PttEngine.Mode.TALKING -> "Transmitting to $targetName"
                mode == PttEngine.Mode.RECORDING -> "Recording for $targetName"
                mode == PttEngine.Mode.RECEIVING -> "${receivingContact?.name ?: receivingFrom?.peerName ?: "Someone"} is talking"
                transcribing -> "Turning speech into text…"
                !micOk -> "Microphone permission needed"
                targetLink != null -> "Hold to talk to $targetName"
                canRecordForText -> "Hold to speak · sent to $targetName as text"
                else -> "$targetName is out of range"
            }
            val accent = when (mode) {
                PttEngine.Mode.TALKING -> m.signal
                PttEngine.Mode.RECORDING -> m.queued
                PttEngine.Mode.RECEIVING, PttEngine.Mode.REPLAY -> m.verified
                PttEngine.Mode.VOX -> m.queued
                PttEngine.Mode.IDLE -> if (transcribing) m.queued else m.textMuted
            }

            val level by animateFloatAsState(pttState.level, animationSpec = spring(stiffness = 600f), label = "level")
            val pressed = mode == PttEngine.Mode.TALKING || mode == PttEngine.Mode.RECORDING
            val pressScale by animateFloatAsState(if (pressed) 1.08f else 1f, animationSpec = spring(dampingRatio = 0.6f), label = "press")

            // Zello-style ring: the colour is the state, and while you hold the button a second ring pulses outward.
            val reduced = LocalReducedMotion.current
            val pulseT = rememberInfiniteTransition(label = "ptt")
            val pulseAnim by pulseT.animateFloat(0f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart), label = "pulse")
            val pulse = if (reduced) 0.5f else pulseAnim
            Box(Modifier.size(300.dp), contentAlignment = Alignment.Center) {
                SignalRings(
                    Modifier.size(300.dp).scale(1f + level * 0.08f),
                    color = accent,
                    rings = 3,
                    active = mode != PttEngine.Mode.IDLE || transcribing,
                )
                // Level halo
                Box(
                    Modifier
                        .size(190.dp + (70.dp * level))
                        .background(accent.copy(alpha = if (mode == PttEngine.Mode.IDLE) 0.04f else 0.14f), CircleShape),
                )
                if (pressed) {
                    Box(
                        Modifier.size(176.dp).drawBehind {
                            val r = size.minDimension / 2f * (1.02f + 0.22f * pulse)
                            drawCircle(accent.copy(alpha = (1f - pulse) * 0.7f), radius = r, style = Stroke(3.dp.toPx()))
                        },
                    )
                }
                // The button
                Box(
                    Modifier
                        .size(176.dp)
                        .scale(pressScale)
                        .then(if (mode != PttEngine.Mode.IDLE) Modifier.glow(accent, radius = 18.dp, alpha = 0.5f) else Modifier)
                        .clip(CircleShape)
                        .background(
                            when (mode) {
                                PttEngine.Mode.TALKING -> Brush.radialGradient(listOf(Color(0xFF7CF2DD), m.signal))
                                PttEngine.Mode.RECORDING, PttEngine.Mode.VOX -> Brush.radialGradient(listOf(m.queued.copy(alpha = 0.95f), m.queued.copy(alpha = 0.6f)))
                                PttEngine.Mode.RECEIVING, PttEngine.Mode.REPLAY -> Brush.radialGradient(listOf(m.verified.copy(alpha = 0.9f), m.verified.copy(alpha = 0.55f)))
                                PttEngine.Mode.IDLE -> Brush.radialGradient(listOf(m.surface4, m.surface3))
                            },
                        )
                        .border(3.dp, if (mode == PttEngine.Mode.IDLE) m.lineBright else accent, CircleShape)
                        .pointerInput(targetContact?.nodeId, targetLink?.endpointId, micOk, canRecordForText, transcribing) {
                            detectTapGestures(
                                onPress = {
                                    val contactId = targetContact?.nodeId ?: return@detectTapGestures
                                    if (!canRecordForText || transcribing) return@detectTapGestures
                                    if (!micOk) {
                                        micLauncher.launch(Permissions.microphone.toTypedArray())
                                        return@detectTapGestures
                                    }
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    val ep = targetLink?.endpointId
                                    if (ep != null) ptt.startTalking(ep, contactId) else ptt.startRecording(contactId)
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
                        tint = if (mode == PttEngine.Mode.IDLE) m.textMuted else OnAccentInk,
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
                    PttEngine.Mode.RECORDING -> "${pttState.capturedMs / 1000}s of ${Transcriber.MAX_BURST_MS / 1000}s · transcribed on this phone when you let go"
                    PttEngine.Mode.RECEIVING -> "Release-to-listen · ${pttState.framesReceived} frames"
                    PttEngine.Mode.REPLAY -> "Replaying the last transmission"
                    PttEngine.Mode.VOX -> "Voice-activated · open the Walkie screen to see it"
                    PttEngine.Mode.IDLE -> when {
                        notice != null -> notice!!
                        targetLink != null && targetContact?.verified == true -> "Verified contact · direct link"
                        targetLink != null -> "Direct link · not verified in person"
                        voiceToText -> "Out of range · speech becomes a text message that travels through the mesh"
                        else -> "Out of range · offline voice-to-text is not available on this phone (needs Android 13+ with on-device recognition)"
                    }
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (mode == PttEngine.Mode.IDLE && notice != null) m.queued else m.textFaint,
                textAlign = TextAlign.Center,
            )
            if (!micOk) {
                TextButton(onClick = { micLauncher.launch(Permissions.microphone.toTypedArray()) }) { Text("Allow microphone", color = m.signal) }
            }

            // After a live burst: the same words can also go as a message (useful when the peer missed it or walks away).
            val burst = lastBurst
            val offerSend = mode == PttEngine.Mode.IDLE && !transcribing && burst != null && burst.contactId == selected && targetLink != null && voiceToText
            AnimatedVisibility(visible = offerSend) {
                Row(
                    Modifier
                        .padding(top = 8.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(m.surface2)
                        .border(1.dp, m.signal.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                        .clickable { scope.launch { ptt.sendLastBurstAsText() } }
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, tint = m.signal, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Send as message · ${((burst?.durationMs ?: 0) + 500) / 1000}s", style = MaterialTheme.typography.labelLarge, color = m.signal)
                }
            }
        }
    }
}
