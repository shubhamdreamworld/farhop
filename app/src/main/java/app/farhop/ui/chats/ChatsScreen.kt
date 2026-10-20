package app.farhop.ui.chats

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.farhop.AppContainer
import app.farhop.data.Conversation
import app.farhop.data.db.MessageState
import app.farhop.identity.NodeId
import app.farhop.ui.MeshUiState
import app.farhop.ui.components.AddFriendSheet
import app.farhop.ui.components.Avatar
import app.farhop.ui.components.DeliveryGlyph
import app.farhop.ui.components.EmptyState
import app.farhop.ui.components.GlassCard
import app.farhop.ui.components.MeshHeader
import app.farhop.ui.components.SectionLabel
import app.farhop.ui.components.StatusSheet
import app.farhop.ui.components.formatBytes
import app.farhop.ui.components.formatRelative
import app.farhop.ui.components.OnAccentInk
import app.farhop.ui.components.glow
import app.farhop.ui.theme.farhop
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import kotlinx.coroutines.launch

@Composable
fun ChatsScreen(
    container: AppContainer,
    state: MeshUiState,
    onOpenChat: (String) -> Unit,
    onOpenGroup: (String) -> Unit,
    onFindPeople: () -> Unit,
    onCreateGroup: () -> Unit,
    onOpenChannel: (String) -> Unit = {},
) {
    val conversations by remember() { container.messages.conversations() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val channels by remember() { container.messages.channels() }.collectAsStateWithLifecycle(initialValue = emptyList())
    var showJoinChannel by remember { mutableStateOf(false) }
    if (showJoinChannel) app.farhop.ui.channel.JoinChannelSheet(container, onJoined = { showJoinChannel = false; onOpenChannel(it) }, onDismiss = { showJoinChannel = false })
    val contacts by remember() { container.messages.contacts() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val m = MaterialTheme.farhop
    val scope = rememberCoroutineScope()
    val liveIds = state.authenticatedLinks.mapNotNull { it.nodeId }.toSet()

    var showAddFriend by remember { mutableStateOf(false) }
    var showStatus by remember { mutableStateOf(false) }
    if (showAddFriend) AddFriendSheet(container, state.identity, onCreateGroup = { showAddFriend = false; onCreateGroup() }) { showAddFriend = false }
    if (showStatus) StatusSheet(state.settings.statusText, onSet = { s -> scope.launch { container.messages.setStatus(s) } }) { showStatus = false }

    Column(Modifier.fillMaxSize()) {
        MeshHeader(
            title = "Chats",
            state = state,
            subtitle = state.identity?.let { me ->
                val status = state.settings.statusText.ifBlank { "Set a status" }
                "${me.name} ${NodeId.handle(me.nodeId)} · $status"
            },
            onSubtitleClick = { showStatus = true },
            trailing = {
                Box(
                    Modifier.size(44.dp).glow(m.signal, radius = 6.dp, alpha = 0.45f).clip(CircleShape).background(m.signal).clickable { showAddFriend = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.PersonAdd, contentDescription = "Add a friend", tint = m.onSignal, modifier = Modifier.size(20.dp))
                }
            },
        )

        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Live strip: friends linked right now.
            val live = state.authenticatedLinks.filter { it.friend }
            if (live.isNotEmpty()) {
                item(key = "live") {
                    Column {
                        SectionLabel("Linked now")
                        Spacer(Modifier.height(8.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(live, key = { it.endpointId }) { link ->
                                val contact = contacts.firstOrNull { it.nodeId == link.nodeId }
                                Column(
                                    Modifier
                                        .clip(RoundedCornerShape(16.dp))
                                        .clickable(enabled = link.nodeId != null) { link.nodeId?.let(onOpenChat) }
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Avatar(name = contact?.name ?: link.peerName ?: "?", hue = contact?.hue ?: 180f, size = 52.dp, verified = contact?.verified == true, live = true)
                                    Spacer(Modifier.height(6.dp))
                                    Text((contact?.name ?: link.peerName ?: "…").take(10), style = MaterialTheme.typography.labelSmall, color = m.textMuted)
                                }
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                }
            }

            if (state.carried > 0 || state.ownQueued > 0) {
                item(key = "dtn") {
                    GlassCard(Modifier.fillMaxWidth().padding(bottom = 10.dp), padding = PaddingValues(14.dp), tone = m.queued.copy(alpha = if (m.isDark) 0.10f else 0.16f), accent = m.queued) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Inventory2, contentDescription = null, tint = m.queued, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    buildString {
                                        if (state.ownQueued > 0) append(if (state.ownQueued == 1) "1 message waiting to be delivered" else "${state.ownQueued} messages waiting to be delivered")
                                        if (state.ownQueued > 0 && state.carried > 0) append(" · ")
                                        if (state.carried > 0) append("carrying ${state.carried} for other people")
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text("They go out as soon as a phone that can take them comes in range · ${formatBytes(state.heldBytes)}", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
                            }
                        }
                    }
                }
            }

            val requests = conversations.filter { it.pendingMine && !it.blocked }
            if (requests.isNotEmpty()) {
                item(key = "req-label") { SectionLabel("Requests") }
                items(requests, key = { "req-" + it.id }) { c ->
                    ConversationRow(
                        c, live = c.id in liveIds,
                        onClick = { if (c.isGroup) onOpenGroup(c.id) else onOpenChat(c.id) },
                        onAccept = if (c.isGroup) ({ scope.launch { container.messages.joinGroup(c.id) } }) else ({ scope.launch { container.messages.befriend(c.id) } }),
                    )
                }
                item(key = "req-gap") { Spacer(Modifier.height(8.dp)) }
            }

            val rest = conversations.filter { !(it.pendingMine && !it.blocked) }
            if (conversations.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        icon = Icons.Rounded.Forum,
                        title = "Add your first friend",
                        body = "Stand next to them, show or scan a code once, and you can message and talk with no network — even when they're out of range, your messages ride along on other Farhop phones.",
                        action = {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                app.farhop.ui.onboarding.PrimaryButton(text = "Add a friend", onClick = { showAddFriend = true }, modifier = Modifier.width(220.dp))
                                TextButton(onClick = onFindPeople) {
                                    Icon(Icons.Rounded.Radar, contentDescription = null, tint = m.signal, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("See who's nearby", color = m.signal, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        },
                    )
                }
            } else {
                if (requests.isNotEmpty()) item(key = "chats-label") { SectionLabel("Chats") }
                items(rest, key = { (if (it.isGroup) "g-" else "c-") + it.id }) { c ->
                    ConversationRow(c, live = c.id in liveIds, onClick = { if (c.isGroup) onOpenGroup(c.id) else onOpenChat(c.id) })
                }
            }

            // Rooms: shared chats that vanish on a timer. Below the people, because people come first.
            item(key = "ch-label") {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("Rooms")
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { showJoinChannel = true }) { Text("+ Join a room", color = m.signal, fontWeight = FontWeight.SemiBold) }
                }
            }
            if (channels.isEmpty()) item(key = "ch-empty") { Text("A room is a group chat for a trip or an event. Anyone with its name and passphrase can join; it deletes itself when the time is up.", style = MaterialTheme.typography.bodySmall, color = m.textFaint, modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)) }
            items(channels, key = { "ch-" + it.id }) { ch ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).clickable { onOpenChannel(ch.id) }.heightIn(min = 56.dp).padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(44.dp).clip(CircleShape).background(app.farhop.ui.components.avatarColor(ch.hue, m.isDark)), contentAlignment = Alignment.Center) { Text("#", style = MaterialTheme.typography.titleMedium, color = OnAccentInk, fontWeight = FontWeight.Bold) }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(ch.name, style = MaterialTheme.typography.titleMedium)
                        val left = ch.expiresAt - System.currentTimeMillis()
                        Text(if (left > 3_600_000) "Closes in ${left / 3_600_000} h" else "Closes in ${(left / 60_000).coerceAtLeast(1)} min", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationRow(c: Conversation, live: Boolean, onClick: () -> Unit, onAccept: (() -> Unit)? = null) {
    val m = MaterialTheme.farhop
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(if (c.unread > 0) m.signal.copy(alpha = 0.05f) else Color.Transparent)
            .clickable(onClick = onClick)
            .heightIn(min = 64.dp)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (c.isGroup) {
            Box(Modifier.size(50.dp).clip(CircleShape).background(app.farhop.ui.components.avatarColor(c.hue, m.isDark)).border(1.dp, m.line, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Groups, contentDescription = null, tint = OnAccentInk, modifier = Modifier.size(26.dp))
            }
        } else {
            Avatar(name = c.name, hue = c.hue, size = 50.dp, verified = c.verified, live = live)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(6.dp))
                Text(c.handle, style = MaterialTheme.typography.labelSmall, color = m.textFaint)
                Spacer(Modifier.width(8.dp))
                when {
                    c.blocked -> Tag("Blocked", m.danger)
                    c.pendingMine -> Tag(if (c.isGroup) "Invite" else "Request", m.queued)
                    c.pendingTheirs -> Tag("Waiting", m.textMuted)
                }
                Text(
                    c.lastAt?.let { formatRelative(it) } ?: formatRelative(c.lastSeenAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (c.unread > 0) m.signal else m.textFaint,
                )
            }
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (c.lastOutgoing && c.lastState != null && c.lastState != MessageState.RECEIVED) {
                    DeliveryGlyph(c.lastState, Modifier.padding(end = 5.dp), size = 13.dp)
                }
                Text(
                    when {
                        c.preview != null -> c.preview
                        c.blocked -> "Blocked"
                        c.pendingMine && c.isGroup -> "You've been invited — open to accept"
                        c.pendingMine -> "Wants to be friends"
                        c.pendingTheirs -> "Friend request sent"
                        !c.status.isNullOrBlank() -> c.status
                        else -> "Say hello"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (c.unread > 0) MaterialTheme.colorScheme.onSurface else m.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                    fontWeight = if (c.unread > 0) FontWeight.Medium else FontWeight.Normal,
                )
                if (c.unread > 0) {
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.size(20.dp).glow(m.signal, radius = 4.dp, alpha = 0.5f).background(m.signal, CircleShape), contentAlignment = Alignment.Center) {
                        Text(c.unread.coerceAtMost(99).toString(), style = MaterialTheme.typography.labelSmall, color = m.onSignal, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        if (onAccept != null) {
            // One tap says yes; the row itself still opens the chat for a look first.
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(m.signal)
                    .clickable(onClick = onAccept)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("Accept", style = MaterialTheme.typography.labelLarge, color = m.onSignal, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun Tag(text: String, color: Color) {
    Box(Modifier.clip(RoundedCornerShape(999.dp)).background(color.copy(alpha = 0.14f)).border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(999.dp)).padding(horizontal = 8.dp, vertical = 2.dp)) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = color, fontWeight = FontWeight.SemiBold)
    }
    Spacer(Modifier.width(8.dp))
}
