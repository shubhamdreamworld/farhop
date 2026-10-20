package app.farhop.ui.group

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
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.farhop.AppContainer
import app.farhop.data.Message
import app.farhop.data.db.MessageState
import app.farhop.identity.NodeId
import app.farhop.mesh.MeshEngine
import app.farhop.ui.MeshUiState
import app.farhop.ui.components.Avatar
import app.farhop.ui.components.DeliveryGlyph
import app.farhop.ui.components.GlassCard
import app.farhop.ui.components.Hairline
import app.farhop.ui.components.SectionLabel
import app.farhop.ui.components.avatarColor
import app.farhop.ui.components.formatTime
import app.farhop.ui.onboarding.PrimaryButton
import app.farhop.ui.components.OnAccentInk
import app.farhop.ui.components.ProtectionBadge
import app.farhop.ui.components.SubScreenBar
import app.farhop.ui.components.glow
import app.farhop.protocol.BundleMode
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import app.farhop.ui.theme.farhop
import kotlinx.coroutines.launch

// ---------------------------------------------------------------- create ----

/** Name the group, tick friends, done. Only friends (mutual consent) can be added. */
@Composable
fun CreateGroupScreen(container: AppContainer, onBack: () -> Unit, onCreated: (String) -> Unit) {
    val friends by remember() { container.messages.friends() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val m = MaterialTheme.farhop
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    val picked = remember { mutableStateOf(setOf<String>()) }
    var busy by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        SubScreenBar(title = "New group", onBack = onBack)
        Column(Modifier.padding(horizontal = 20.dp)) {
            OutlinedTextField(
                value = name,
                onValueChange = { if (it.length <= 32) name = it },
                singleLine = true,
                placeholder = { Text("Group name") },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = m.signal, unfocusedBorderColor = m.line, cursorColor = m.signal),
            )
            Spacer(Modifier.height(14.dp))
            SectionLabel("Friends to invite")
            Spacer(Modifier.height(6.dp))
        }
        if (friends.isEmpty()) {
            Text("You need at least one friend first (Chats → +).", style = MaterialTheme.typography.bodyMedium, color = m.textMuted, modifier = Modifier.padding(horizontal = 24.dp))
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 12.dp)) {
            items(friends, key = { it.nodeId }) { f ->
                val on = f.nodeId in picked.value
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (on) m.signal.copy(alpha = 0.08f) else Color.Transparent)
                        .clickable { picked.value = if (on) picked.value - f.nodeId else picked.value + f.nodeId }
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(name = f.name, hue = f.hue, size = 42.dp, verified = f.verified)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(f.name, style = MaterialTheme.typography.titleSmall)
                        Text(NodeId.handleOfHex(f.nodeId), style = MaterialTheme.typography.labelSmall, color = m.textFaint)
                    }
                    Checkbox(checked = on, onCheckedChange = null, colors = CheckboxDefaults.colors(checkedColor = m.signal, checkmarkColor = m.onSignal))
                }
            }
        }
        Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).imePadding().padding(20.dp)) {
            PrimaryButton(
                text = if (picked.value.isEmpty()) "Create group" else "Create group with ${picked.value.size}",
                enabled = name.trim().length >= 2 && picked.value.isNotEmpty() && !busy,
                busy = busy,
                onClick = {
                    busy = true
                    scope.launch {
                        val id = container.messages.createGroup(name, picked.value.toList())
                        busy = false
                        if (id != null) app.farhop.ui.onMain { onCreated(id) }
                    }
                },
            )
        }
    }
}

// ------------------------------------------------------------------ chat ----

@Composable
fun GroupChatScreen(container: AppContainer, state: MeshUiState, groupId: String, onBack: () -> Unit, onOpenInfo: () -> Unit) {
    val group by remember(groupId) { container.messages.group(groupId) }.collectAsStateWithLifecycle(initialValue = null)
    val members by remember(groupId) { container.messages.members(groupId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val messages by remember(groupId) { container.messages.groupConversation(groupId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val m = MaterialTheme.farhop
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var draft by remember { mutableStateOf("") }
    val me = state.identity?.nodeIdHex
    val names = remember(members) { members.associate { it.nodeId to it.name } }

    LaunchedEffect(groupId, messages.size) {
        container.messages.markGroupRead(groupId)
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(
            Modifier.fillMaxWidth().background(m.surface2).windowInsetsPadding(WindowInsets.statusBars).padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
            Row(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).clickable(onClick = onOpenInfo).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                GroupAvatar(group?.hue ?: 200f, 40.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(group?.name ?: "…", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val linkedCount = members.count { mm -> state.authenticatedLinks.any { it.nodeId == mm.nodeId } }
                    Text(
                        "${members.size} members" + (if (linkedCount > 0) " · $linkedCount nearby" else "") + " · each message sealed per member",
                        style = MaterialTheme.typography.labelSmall, color = m.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Hairline()

        val g = group
        if (g != null && !g.joined) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(m.queued.copy(alpha = if (m.isDark) 0.12f else 0.18f))
                    .drawBehind { drawRect(m.queued.copy(alpha = 0.6f), size = androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height)) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Group invite", style = MaterialTheme.typography.titleSmall)
                    Text("${names[g.invitedBy] ?: "A friend"} invited you. Nothing is shared with the group until you join.", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
                }
                TextButton(modifier = Modifier.heightIn(min = 48.dp), onClick = { scope.launch { container.messages.leaveGroup(groupId); app.farhop.ui.onMain(onBack) } }) { Text("Decline", color = m.danger) }
                androidx.compose.material3.Button(
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = RoundedCornerShape(999.dp),
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = m.signal, contentColor = m.onSignal),
                    onClick = { scope.launch { container.messages.joinGroup(groupId) } },
                ) { Text("Join", fontWeight = FontWeight.SemiBold) }
            }
            Hairline()
        }

        LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(messages, key = { it.id }) { msg ->
                val prev = messages.getOrNull(messages.indexOf(msg) - 1)
                val grouped = prev != null && prev.contactId == msg.contactId && msg.createdAt - prev.createdAt < 120_000
                GroupBubble(msg, grouped, senderName = if (msg.outgoing) "You" else (names[msg.contactId] ?: "Member"), senderHue = MeshEngine.hueOf(msg.contactId), targets = (members.size - 1).coerceAtLeast(1))
            }
        }

        Column(Modifier.fillMaxWidth().background(m.surface2).windowInsetsPadding(WindowInsets.navigationBars).imePadding()) {
            Hairline()
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.Bottom) {
                val canType = g?.joined == true
                Box(Modifier.weight(1f).clip(RoundedCornerShape(22.dp)).background(m.surface3).border(1.dp, m.lineBright, RoundedCornerShape(22.dp)).heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp)) {
                    if (draft.isEmpty()) Text(if (canType) "Message the group" else "Join to message", style = MaterialTheme.typography.bodyLarge, color = m.textFaint)
                    BasicTextField(
                        value = draft, onValueChange = { if (it.length <= 4000) draft = it }, enabled = canType,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface), cursorBrush = SolidColor(m.signal), maxLines = 6, modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.width(10.dp))
                val canSend = draft.isNotBlank() && canType
                Box(
                    Modifier.size(48.dp).then(if (canSend) Modifier.glow(m.signal, radius = 6.dp, alpha = 0.5f) else Modifier).clip(CircleShape).background(if (canSend) m.signal else m.surface3).border(1.dp, if (canSend) m.signal else m.lineBright, CircleShape).clickable(enabled = canSend) {
                        val text = draft; draft = ""
                        scope.launch { container.messages.sendToGroup(groupId, text) }
                    },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send", tint = if (canSend) m.onSignal else m.textFaint, modifier = Modifier.size(20.dp)) }
            }
        }
    }
    if (me == null) return
}

@Composable
private fun GroupBubble(msg: Message, grouped: Boolean, senderName: String, senderHue: Float, targets: Int) {
    val m = MaterialTheme.farhop
    val shape = if (msg.outgoing) RoundedCornerShape(topStart = 20.dp, topEnd = if (grouped) 20.dp else 6.dp, bottomStart = 20.dp, bottomEnd = 6.dp)
    else RoundedCornerShape(topStart = if (grouped) 20.dp else 6.dp, topEnd = 20.dp, bottomStart = 6.dp, bottomEnd = 20.dp)
    Row(Modifier.fillMaxWidth().padding(top = if (grouped) 0.dp else 8.dp), horizontalArrangement = if (msg.outgoing) Arrangement.End else Arrangement.Start) {
        Column(
            Modifier
                .widthIn(max = 300.dp)
                .clip(shape)
                .background(if (msg.outgoing) Brush.linearGradient(listOf(m.bubbleOut, m.bubbleOutDeep)) else SolidColor(m.bubbleIn))
                .border(1.dp, if (msg.outgoing) m.signal.copy(alpha = 0.22f) else m.line, shape)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            if (!msg.outgoing && !grouped) {
                Text(senderName, style = MaterialTheme.typography.labelMedium, color = avatarColor(senderHue, m.isDark), fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(2.dp))
            }
            Text(msg.body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.align(Alignment.End)) {
                if (msg.outgoing) {
                    // Group messages are sealed separately for every member with the static scheme.
                    ProtectionBadge(BundleMode.STATIC, tint = m.signal.copy(alpha = 0.7f))
                    Spacer(Modifier.width(6.dp))
                }
                Text(formatTime(msg.createdAt), style = MaterialTheme.typography.labelSmall, color = m.textFaint)
                if (msg.outgoing) {
                    Spacer(Modifier.width(5.dp))
                    DeliveryGlyph(msg.state, size = 14.dp)
                    Spacer(Modifier.width(4.dp))
                    Text(
                        when {
                            msg.state == MessageState.DELIVERED -> "all $targets"
                            msg.deliveredCount > 0 -> "${msg.deliveredCount}/$targets"
                            msg.state == MessageState.QUEUED -> "queued"
                            else -> "sent"
                        },
                        style = MaterialTheme.typography.labelSmall, color = m.textFaint,
                    )
                }
            }
        }
    }
}

// ------------------------------------------------------------------ info ----

@Composable
fun GroupInfoScreen(container: AppContainer, state: MeshUiState, groupId: String, onBack: () -> Unit, onLeft: () -> Unit) {
    val group by remember(groupId) { container.messages.group(groupId) }.collectAsStateWithLifecycle(initialValue = null)
    val members by remember(groupId) { container.messages.members(groupId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val friends by remember() { container.messages.friends() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val m = MaterialTheme.farhop
    val scope = rememberCoroutineScope()
    val me = state.identity?.nodeIdHex
    var confirmLeave by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    val isCreator = group?.creatorId == me

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        SubScreenBar(title = "Group", onBack = onBack)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    GroupAvatar(group?.hue ?: 200f, 84.dp)
                    Spacer(Modifier.height(12.dp))
                    Text(group?.name ?: "…", style = MaterialTheme.typography.headlineMedium)
                    Text("${members.size} members · created by ${members.firstOrNull { it.nodeId == group?.creatorId }?.name ?: "a friend"}", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
                    Spacer(Modifier.height(16.dp))
                }
            }
            item { SectionLabel("Members") }
            items(members, key = { it.nodeId }) { mm ->
                val live = state.authenticatedLinks.any { it.nodeId == mm.nodeId }
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(name = mm.name, hue = MeshEngine.hueOf(mm.nodeId), size = 42.dp, live = live)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (mm.nodeId == me) "${mm.name} (you)" else mm.name, style = MaterialTheme.typography.titleSmall)
                        Text(NodeId.handleOfHex(mm.nodeId) + (if (mm.nodeId == group?.creatorId) " · creator" else "") + (if (live) " · nearby" else ""), style = MaterialTheme.typography.labelSmall, color = m.textFaint)
                    }
                }
            }
            if (isCreator) {
                item {
                    TextButton(onClick = { adding = true }) {
                        Icon(Icons.Rounded.PersonAdd, contentDescription = null, tint = m.signal, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Add friends", color = m.signal, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            item {
                Spacer(Modifier.height(12.dp))
                GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(0.dp)) {
                    Row(Modifier.fillMaxWidth().clickable { confirmLeave = true }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Logout, contentDescription = null, tint = m.danger, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(14.dp))
                        Column {
                            Text("Leave group", style = MaterialTheme.typography.titleSmall)
                            Text("Members are told; messages are removed from this phone.", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
                        }
                    }
                }
            }
        }
    }

    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("Leave ${group?.name ?: "group"}?") },
            confirmButton = { TextButton(onClick = { scope.launch { container.messages.leaveGroup(groupId); app.farhop.ui.onMain(onLeft) } }) { Text("Leave", color = m.danger) } },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Cancel") } },
        )
    }
    if (adding) {
        val candidates = friends.filter { f -> members.none { it.nodeId == f.nodeId } }
        val picked = remember { mutableStateOf(setOf<String>()) }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("Add friends") },
            text = {
                Column {
                    if (candidates.isEmpty()) Text("All your friends are already in this group.", color = m.textMuted)
                    for (f in candidates) {
                        val on = f.nodeId in picked.value
                        Row(Modifier.fillMaxWidth().clickable { picked.value = if (on) picked.value - f.nodeId else picked.value + f.nodeId }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(f.name, modifier = Modifier.weight(1f))
                            if (on) Icon(Icons.Rounded.Check, contentDescription = null, tint = m.signal)
                        }
                    }
                }
            },
            confirmButton = { TextButton(enabled = picked.value.isNotEmpty(), onClick = { scope.launch { container.messages.addMembers(groupId, picked.value.toList()) }; adding = false }) { Text("Add", color = m.signal) } },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("Cancel") } },
        )
    }
}

@Composable
fun GroupAvatar(hue: Float, size: androidx.compose.ui.unit.Dp) {
    val m = MaterialTheme.farhop
    Box(Modifier.size(size).clip(CircleShape).background(avatarColor(hue, m.isDark)).border(1.dp, m.line, CircleShape), contentAlignment = Alignment.Center) {
        Icon(Icons.Rounded.Groups, contentDescription = null, tint = OnAccentInk, modifier = Modifier.size(size / 2))
    }
}
