package app.farhop.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.farhop.AppContainer
import app.farhop.data.Message
import app.farhop.data.db.MessageState
import app.farhop.protocol.VoiceText
import app.farhop.ui.MeshUiState
import app.farhop.ui.components.Avatar
import app.farhop.ui.components.DeliveryGlyph
import app.farhop.ui.components.DeliveryUi
import app.farhop.ui.components.Hairline
import app.farhop.ui.components.LiveDot
import app.farhop.ui.components.formatTime
import app.farhop.ui.components.ProtectionBadge
import app.farhop.ui.components.protectionWords
import app.farhop.ui.components.glow
import app.farhop.ui.theme.farhop
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import kotlinx.coroutines.launch

@Composable
fun ChatScreen(
    container: AppContainer,
    state: MeshUiState,
    contactId: String,
    onBack: () -> Unit,
    onOpenContact: () -> Unit,
) {
    val contact by container.messages.contact(contactId).collectAsStateWithLifecycle(initialValue = null)
    val messages by container.messages.conversation(contactId).collectAsStateWithLifecycle(initialValue = emptyList())
    val m = MaterialTheme.farhop
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var draft by remember { mutableStateOf("") }

    val link = state.authenticatedLinks.firstOrNull { it.nodeId == contactId }
    val relaysAvailable = state.authenticatedLinks.any { it.peerRelays && it.nodeId != contactId }

    var protection by remember { mutableStateOf(0) }
    LaunchedEffect(contactId, link, contact?.kemPub) { protection = container.messages.protectionFor(contactId) }
    LaunchedEffect(contactId) { container.messages.markRead(contactId) }
    LaunchedEffect(messages.size) {
        container.messages.markRead(contactId)
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // Header
        Row(
            Modifier
                .fillMaxWidth()
                .background(m.surface2)
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
            Row(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(onClick = onOpenContact)
                    .padding(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(name = contact?.name ?: "?", hue = contact?.hue ?: 180f, size = 40.dp, verified = contact?.verified == true, live = link != null)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(contact?.name ?: "…", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        Spacer(Modifier.width(6.dp))
                        Text(app.farhop.identity.NodeId.handleOfHex(contactId), style = MaterialTheme.typography.labelSmall, color = m.textFaint)
                    }
                    val peerStatus = contact?.status?.takeIf { it.isNotBlank() }
                    val (status, color) = when {
                        contact?.blocked == true -> "Blocked" to m.danger
                        contact?.mutual == false -> "Not friends yet" to m.queued
                        link != null -> (if (peerStatus != null) "$peerStatus · linked" else "Direct link · end-to-end encrypted") to m.signal
                        relaysAvailable -> (if (peerStatus != null) "$peerStatus · out of range, via mesh" else "Out of range · will travel through the mesh") to m.queued
                        else -> (if (peerStatus != null) "$peerStatus · out of range" else "Out of range · queued until a path appears") to m.textMuted
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LiveDot(active = link != null, color = color, size = 6.dp)
                        Text(status, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Hairline()

        // Consent bar: nothing flows until both sides have said yes.
        val c = contact
        if (c != null && !c.mutual && !c.blocked) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(m.queued.copy(alpha = if (m.isDark) 0.12f else 0.18f))
                    .drawBehind { drawRect(m.queued.copy(alpha = 0.6f), size = androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height)) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            c.consentTheirs -> "${c.name} wants to be friends"
                            c.consentMine -> "Waiting for ${c.name} to accept"
                            else -> "Not friends yet"
                        },
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        when {
                            c.consentTheirs -> "Accept and you can chat and talk. Nothing is shared until you do."
                            c.consentMine -> "Your request is on its way (it travels through the mesh like a message). Chat opens when they accept — or at once if they scan your code."
                            else -> "Send a friend request; chat opens once they accept."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = m.textMuted,
                    )
                }
                Spacer(Modifier.width(8.dp))
                if (c.consentTheirs) {
                    androidx.compose.material3.TextButton(modifier = Modifier.heightIn(min = 48.dp), onClick = { scope.launch { container.messages.setBlocked(contactId, true) } }) { Text("Block", color = m.danger) }
                    androidx.compose.material3.Button(
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(999.dp),
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = m.signal, contentColor = m.onSignal),
                        onClick = { scope.launch { container.messages.befriend(contactId) } },
                    ) { Text("Accept", fontWeight = FontWeight.SemiBold) }
                } else if (!c.consentMine) {
                    androidx.compose.material3.Button(
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(999.dp),
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = m.signal, contentColor = m.onSignal),
                        onClick = { scope.launch { container.messages.befriend(contactId) } },
                    ) { Text("Add friend", fontWeight = FontWeight.SemiBold) }
                }
            }
            Hairline()
        }

        // Messages
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item(key = "lock") {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 14.dp, top = 4.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ProtectionBadge(protection, size = 12.dp, tint = if (contact?.verified == true) m.verified else m.textFaint)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        (if (contact?.verified == true) "Verified in person" else "Not yet verified in person") + " · " + protectionWords(protection),
                        style = MaterialTheme.typography.labelSmall,
                        color = m.textFaint,
                    )
                }
            }
            items(messages, key = { it.id }) { msg ->
                val prev = messages.getOrNull(messages.indexOf(msg) - 1)
                val grouped = prev != null && prev.outgoing == msg.outgoing && msg.createdAt - prev.createdAt < 120_000
                Bubble(msg, grouped, protection)
            }
        }

        // Composer
        Column(Modifier.fillMaxWidth().background(m.surface2).windowInsetsPadding(WindowInsets.navigationBars).imePadding()) {
            Hairline()
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(22.dp))
                        .background(m.surface3)
                        .border(1.dp, m.lineBright, RoundedCornerShape(22.dp))
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    val canType = contact?.blocked != true && contact?.mutual == true
                    if (draft.isEmpty()) {
                        Text(
                            when {
                                contact?.blocked == true -> "Unblock to message"
                                contact?.mutual == false -> "Chat opens when you're both friends"
                                else -> "Message"
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            color = m.textFaint,
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { if (it.length <= 4000) draft = it },
                        enabled = canType,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(m.signal),
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.width(10.dp))
                val canSend = draft.isNotBlank() && contact?.blocked != true && contact?.mutual == true
                Box(
                    Modifier
                        .size(48.dp)
                        .then(if (canSend) Modifier.glow(m.signal, radius = 6.dp, alpha = 0.5f) else Modifier)
                        .clip(CircleShape)
                        .background(if (canSend) m.signal else m.surface3)
                        .border(1.dp, if (canSend) m.signal else m.lineBright, CircleShape)
                        .clickable(enabled = canSend) {
                            val text = draft
                            draft = ""
                            scope.launch { container.messages.send(contactId, text) }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send", tint = if (canSend) m.onSignal else m.textFaint, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
private fun Bubble(msg: Message, grouped: Boolean, protection: Int) {
    val m = MaterialTheme.farhop
    val shape = if (msg.outgoing) {
        RoundedCornerShape(topStart = 20.dp, topEnd = if (grouped) 20.dp else 6.dp, bottomStart = 20.dp, bottomEnd = 6.dp)
    } else {
        RoundedCornerShape(topStart = if (grouped) 20.dp else 6.dp, topEnd = 20.dp, bottomStart = 6.dp, bottomEnd = 20.dp)
    }
    Row(
        Modifier.fillMaxWidth().padding(top = if (grouped) 0.dp else 8.dp),
        horizontalArrangement = if (msg.outgoing) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            Modifier
                .widthIn(max = 300.dp)
                .clip(shape)
                .background(if (msg.outgoing) Brush.linearGradient(listOf(m.bubbleOut, m.bubbleOutDeep)) else SolidColor(m.bubbleIn))
                .border(1.dp, if (msg.outgoing) m.signal.copy(alpha = 0.22f) else m.line, shape)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            if (VoiceText.isVoice(msg.body)) {
                // A push-to-talk burst that was transcribed on the sender's phone.
                Row(verticalAlignment = Alignment.Top) {
                    Icon(
                        Icons.Rounded.Mic,
                        contentDescription = "Spoken message",
                        tint = m.signal,
                        modifier = Modifier.padding(top = 4.dp).size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(VoiceText.strip(msg.body), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                }
            } else {
                Text(msg.body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.align(Alignment.End)) {
                if (msg.outgoing) {
                    ProtectionBadge(protection, tint = m.signal.copy(alpha = 0.7f))
                    Spacer(Modifier.width(6.dp))
                }
                Text(formatTime(msg.createdAt), style = MaterialTheme.typography.labelSmall, color = m.textFaint)
                if (msg.outgoing) {
                    Spacer(Modifier.width(5.dp))
                    DeliveryGlyph(msg.state, size = 14.dp)
                    val label = DeliveryUi.look(msg.state).label
                    if (msg.state == MessageState.QUEUED || msg.state == MessageState.RELAYED || msg.state == MessageState.EXPIRED) {
                        Spacer(Modifier.width(4.dp))
                        Text(label, style = MaterialTheme.typography.labelSmall, color = DeliveryUi.color(msg.state), fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}
