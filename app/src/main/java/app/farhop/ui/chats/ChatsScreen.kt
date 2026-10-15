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
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.farhop.AppContainer
import app.farhop.data.Conversation
import app.farhop.data.db.MessageState
import app.farhop.ui.MeshUiState
import app.farhop.ui.components.Avatar
import app.farhop.ui.components.DeliveryGlyph
import app.farhop.ui.components.EmptyState
import app.farhop.ui.components.GlassCard
import app.farhop.ui.components.MeshHeader
import app.farhop.ui.components.SectionLabel
import app.farhop.ui.components.formatBytes
import app.farhop.ui.components.formatRelative
import app.farhop.ui.theme.farhop

@Composable
fun ChatsScreen(
    container: AppContainer,
    state: MeshUiState,
    onOpenChat: (String) -> Unit,
    onFindPeople: () -> Unit,
) {
    val conversations by container.messages.conversations().collectAsStateWithLifecycle(initialValue = emptyList())
    val contacts by container.messages.contacts().collectAsStateWithLifecycle(initialValue = emptyList())
    val m = MaterialTheme.farhop
    val liveIds = state.authenticatedLinks.mapNotNull { it.nodeId }.toSet()

    var showAddFriend by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    if (showAddFriend) app.farhop.ui.components.AddFriendSheet(container, state.identity) { showAddFriend = false }

    Column(Modifier.fillMaxSize()) {
        MeshHeader(
            title = "Chats",
            state = state,
            subtitle = state.identity?.let { "You are ${it.name}" },
            trailing = {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(m.signal)
                        .clickable { showAddFriend = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(androidx.compose.material.icons.Icons.Rounded.PersonAdd, contentDescription = "Add a friend", tint = m.onSignal, modifier = Modifier.size(20.dp))
                }
            },
        )

        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Live strip: people linked right now.
            val live = state.authenticatedLinks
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
                                    Avatar(
                                        name = contact?.name ?: link.peerName ?: "?",
                                        hue = contact?.hue ?: 180f,
                                        size = 52.dp,
                                        verified = contact?.verified == true,
                                        live = true,
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        (contact?.name ?: link.peerName ?: "…").take(10),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = m.textMuted,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                }
            }

            // DTN summary when this phone is carrying anything.
            if (state.carried > 0 || state.ownQueued > 0) {
                item(key = "dtn") {
                    GlassCard(
                        Modifier.fillMaxWidth().padding(bottom = 10.dp),
                        padding = PaddingValues(14.dp),
                        tone = m.queued.copy(alpha = if (m.isDark) 0.10f else 0.16f),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Inventory2, contentDescription = null, tint = m.queued, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    buildString {
                                        if (state.ownQueued > 0) append("${state.ownQueued} of yours waiting")
                                        if (state.ownQueued > 0 && state.carried > 0) append(" · ")
                                        if (state.carried > 0) append("carrying ${state.carried} for others")
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text("Store-and-forward · ${formatBytes(state.heldBytes)} held", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
                            }
                        }
                    }
                }
            }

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
                items(conversations, key = { it.contactId }) { c ->
                    ConversationRow(c, live = c.contactId in liveIds, onClick = { onOpenChat(c.contactId) })
                }
            }
        }
    }
}

@Composable
private fun ConversationRow(c: Conversation, live: Boolean, onClick: () -> Unit) {
    val m = MaterialTheme.farhop
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(name = c.name, hue = c.hue, size = 50.dp, verified = c.verified, live = live)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    c.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(8.dp))
                if (!c.accepted && !c.blocked) {
                    Box(
                        Modifier.clip(RoundedCornerShape(999.dp)).background(m.queued.copy(alpha = 0.16f)).padding(horizontal = 8.dp, vertical = 2.dp),
                    ) { Text("Request", style = MaterialTheme.typography.labelSmall, color = m.queued, fontWeight = FontWeight.SemiBold) }
                    Spacer(Modifier.width(8.dp))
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
                    c.preview ?: if (c.blocked) "Blocked" else "Say hello",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (c.unread > 0) MaterialTheme.colorScheme.onSurface else m.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                    fontWeight = if (c.unread > 0) FontWeight.Medium else FontWeight.Normal,
                )
                if (c.unread > 0) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier.size(20.dp).background(m.signal, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(c.unread.coerceAtMost(99).toString(), style = MaterialTheme.typography.labelSmall, color = m.onSignal, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
