package app.farhop.ui.channel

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
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.farhop.AppContainer
import app.farhop.data.Message
import app.farhop.identity.NodeId
import app.farhop.ui.MeshUiState
import app.farhop.ui.components.Hairline
import app.farhop.ui.components.formatRelative
import app.farhop.ui.components.formatTime
import app.farhop.ui.theme.farhop
import kotlinx.coroutines.launch

/** Join or create: a name and a passphrase are the whole key. Pick how long it should live. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JoinChannelSheet(container: AppContainer, onJoined: (String) -> Unit, onDismiss: () -> Unit) {
    val m = MaterialTheme.farhop
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var hours by remember { mutableStateOf(24) }
    var error by remember { mutableStateOf<String?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = m.surface2) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
            Text("Join a channel", style = MaterialTheme.typography.headlineSmall)
            Text(
                "A channel is a shared room for a day or a trip: #basecamp, #medical, #bus3. Everyone who types the same name and passphrase is in. Messages are sealed with that passphrase, flood through every Farhop phone, and vanish when the timer runs out.",
                style = MaterialTheme.typography.bodyMedium, color = m.textMuted,
            )
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(value = name, onValueChange = { name = it.take(32); error = null }, label = { Text("Channel name") }, placeholder = { Text("basecamp") }, leadingIcon = { Icon(Icons.Rounded.Tag, contentDescription = null) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(value = pass, onValueChange = { pass = it.take(64); error = null }, label = { Text("Passphrase (4+ characters)") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(12.dp))
            Text("Lives for", style = MaterialTheme.typography.labelLarge, color = m.textMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                listOf(12, 24, 72).forEach { h ->
                    val sel = hours == h
                    Text("$h h", color = if (sel) m.onSignal else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(if (sel) m.signal else m.surface3).clickable { hours = h }.padding(horizontal = 14.dp, vertical = 8.dp))
                }
            }
            error?.let { Spacer(Modifier.height(8.dp)); Text(it, color = m.danger, style = MaterialTheme.typography.bodySmall) }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                TextButton(onClick = {
                    scope.launch {
                        val id = container.messages.joinChannel(name, pass, hours * 60L * 60 * 1000)
                        if (id == null) error = "Give it a name and a passphrase of at least 4 characters." else app.farhop.ui.onMain { onJoined(id) }
                    }
                }) { Text("Join", color = m.signal, fontWeight = FontWeight.SemiBold) }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** The channel room: who said what, how long the room has left, and a composer. */
@Composable
fun ChannelScreen(container: AppContainer, state: MeshUiState, channelId: String, onBack: () -> Unit) {
    val m = MaterialTheme.farhop
    val scope = rememberCoroutineScope()
    val channel by remember(channelId) { container.messages.channel(channelId) }.collectAsStateWithLifecycle(initialValue = null)
    val messages by remember(channelId) { container.messages.channelMessages(channelId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val contacts by remember() { container.messages.contacts() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val names = remember(contacts) { contacts.associate { it.nodeId to it.name } }
    val listState = rememberLazyListState()
    var draft by rememberSaveable { mutableStateOf("") }
    var confirmLeave by remember { mutableStateOf(false) }
    LaunchedEffect(messages.size) { if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1) }
    val me = state.identity?.nodeIdHex

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.fillMaxWidth().background(m.surface2).windowInsetsPadding(WindowInsets.statusBars).padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
            Column(Modifier.weight(1f)) {
                Text(channel?.name ?: "Channel", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val c = channel
                Text(
                    if (c == null) "" else {
                        val left = c.expiresAt - System.currentTimeMillis()
                        if (left <= 0) "Expired" else "Vanishes in ${if (left > 3_600_000) "${left / 3_600_000} h" else "${(left / 60_000).coerceAtLeast(1)} min"} · ${state.authenticatedLinks.size + state.anonymousLinks.size} links carrying it"
                    },
                    style = MaterialTheme.typography.labelSmall, color = m.textMuted,
                )
            }
            TextButton(onClick = { confirmLeave = true }) { Text("Leave", color = m.danger) }
        }
        Hairline()
        LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                Text("Anyone with the name and passphrase can read this room. Do not share secrets here; use a friend chat for those.", style = MaterialTheme.typography.labelSmall, color = m.textFaint, modifier = Modifier.padding(bottom = 10.dp))
            }
            items(messages, key = { it.id }) { msg -> ChannelBubble(msg, msg.outgoing || msg.contactId == me, names[msg.contactId] ?: "Someone ${NodeId.handleOfHex(msg.contactId)}") }
        }
        Column(Modifier.fillMaxWidth().background(m.surface2).windowInsetsPadding(WindowInsets.navigationBars).imePadding()) {
            Hairline()
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.Bottom) {
                Box(Modifier.weight(1f).clip(RoundedCornerShape(22.dp)).background(m.surface3).padding(horizontal = 16.dp, vertical = 12.dp)) {
                    if (draft.isEmpty()) Text("Message the room", style = MaterialTheme.typography.bodyLarge, color = m.textFaint)
                    BasicTextField(value = draft, onValueChange = { if (it.length <= 4000) draft = it }, textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface), cursorBrush = SolidColor(m.signal), maxLines = 6, modifier = Modifier.fillMaxWidth())
                }
                Spacer(Modifier.width(10.dp))
                val canSend = draft.isNotBlank() && channel != null
                Box(Modifier.size(46.dp).clip(CircleShape).background(if (canSend) m.signal else m.surface3).clickable(enabled = canSend) {
                    val t = draft; draft = ""
                    scope.launch { container.messages.sendToChannel(channelId, t) }
                }, contentAlignment = Alignment.Center) {
                    Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send", tint = if (canSend) m.onSignal else m.textFaint, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
    if (confirmLeave) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("Leave ${channel?.name ?: "this channel"}?") },
            text = { Text("The room and its messages are removed from this phone. You can join again with the same name and passphrase while it lives.") },
            confirmButton = { TextButton(onClick = { confirmLeave = false; scope.launch { container.messages.leaveChannel(channelId); app.farhop.ui.onMain(onBack) } }) { Text("Leave", color = m.danger) } },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Stay") } },
        )
    }
}

@Composable
private fun ChannelBubble(msg: Message, mine: Boolean, sender: String) {
    val m = MaterialTheme.farhop
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
        Column(Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(18.dp)).background(if (mine) m.bubbleOut else m.bubbleIn).padding(horizontal = 14.dp, vertical = 10.dp)) {
            if (!mine) Text(sender, style = MaterialTheme.typography.labelSmall, color = m.signal, fontWeight = FontWeight.SemiBold)
            Text(msg.body, style = MaterialTheme.typography.bodyLarge)
            Text(formatTime(msg.createdAt), style = MaterialTheme.typography.labelSmall, color = m.textFaint, modifier = Modifier.align(Alignment.End).padding(top = 4.dp))
        }
    }
}
