package app.farhop.ui.nearby

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AltRoute
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.farhop.AppContainer
import app.farhop.data.MessagesRepository
import app.farhop.data.db.ContactEntity
import app.farhop.transport.LinkState
import app.farhop.ui.MeshUiState
import app.farhop.ui.MeshViewModel
import app.farhop.ui.components.Avatar
import app.farhop.ui.components.EmptyState
import app.farhop.ui.components.GlassCard
import app.farhop.ui.components.MeshHeader
import app.farhop.ui.components.Pill
import app.farhop.ui.components.SectionLabel
import app.farhop.ui.components.avatarColor
import app.farhop.ui.components.formatRelative
import app.farhop.ui.components.initials
import app.farhop.ui.qr.Qr
import app.farhop.ui.theme.farhop
import app.farhop.ui.theme.LocalReducedMotion
import app.farhop.ui.components.OnAccentInk
import app.farhop.ui.components.glow
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun NearbyScreen(
    container: AppContainer,
    state: MeshUiState,
    vm: MeshViewModel,
    onOpenChat: (String) -> Unit,
    onOpenContact: (String) -> Unit,
) {
    val contacts by container.messages.contacts().collectAsStateWithLifecycle(initialValue = emptyList())
    val m = MaterialTheme.farhop
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val byNode = contacts.associateBy { it.nodeId }
    var showAddFriend by remember { androidx.compose.runtime.mutableStateOf(false) }
    if (showAddFriend) app.farhop.ui.components.AddFriendSheet(container, state.identity) { showAddFriend = false }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            MeshHeader(
                title = "Nearby",
                state = state,
                subtitle = when {
                    !state.running -> "Turn the mesh on to find phones around you"
                    state.authenticatedLinks.isEmpty() && state.discovering == 0 -> "Listening on Bluetooth and Wi-Fi"
                    else -> "${state.authenticatedLinks.size} linked · ${state.discovering} connecting"
                },
                trailing = {
                    Box(
                        Modifier
                            .size(44.dp)
                            .glow(m.signal, radius = 6.dp, alpha = 0.45f)
                            .clip(CircleShape)
                            .background(m.signal)
                            .clickable { showAddFriend = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.PersonAdd, contentDescription = "Add a friend", tint = m.onSignal, modifier = Modifier.size(20.dp))
                    }
                },
            )

            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Only visible while something is wrong: Bluetooth off, permission missing, radio restarting...
                item(key = "doctor") {
                    app.farhop.ui.components.DoctorCard(container.doctor, meshRunning = state.running, Modifier.fillMaxWidth().padding(bottom = 6.dp))
                }

                item(key = "radar") {
                    Radar(state, byNode, Modifier.fillMaxWidth().height(300.dp).padding(bottom = 8.dp), onOpenChat = onOpenChat, onOpenContact = onOpenContact)
                }

                // Privacy posture: by default strangers see only random presence tags.
                item(key = "posture") {
                    GlassCard(Modifier.fillMaxWidth().padding(bottom = 6.dp), padding = PaddingValues(14.dp)) {
                        Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    if (state.settings.discoverable) "Discoverable to new people" else "Invisible to strangers",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    if (state.settings.discoverable) "Nearby phones can introduce themselves; you'll get a message request."
                                    else "Only people whose code you've scanned (or who scanned yours) can recognise you. Others just see random tags — and can still carry your sealed messages.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = m.textMuted,
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    when {
                                        !state.running -> "Mesh off"
                                        state.schedule.advertiseOnly -> "Battery ${state.powerTier.name.lowercase()}: advertising only, not scanning"
                                        state.schedule.continuous -> "Scanning continuously (${state.powerTier.name.lowercase()})"
                                        state.scanning -> "Scanning · ${state.powerTier.name.lowercase()} cycle ${state.schedule.onMs / 1000}s on / ${state.schedule.offMs / 1000}s off"
                                        else -> "Resting between scans · ${state.powerTier.name.lowercase()} cycle ${state.schedule.onMs / 1000}s on / ${state.schedule.offMs / 1000}s off"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (state.scanning) m.signal else m.textFaint,
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            androidx.compose.material3.TextButton(onClick = { vm.setDiscoverable(!state.settings.discoverable) }) {
                                Text(if (state.settings.discoverable) "Go invisible" else "Be discoverable", color = m.signal)
                            }
                        }
                        if (state.running && !state.schedule.continuous) {
                            androidx.compose.material3.TextButton(onClick = { vm.boost() }, contentPadding = PaddingValues(0.dp)) {
                                Text("Scan continuously for 10 min", color = m.signal)
                            }
                        }
                        }
                    }
                }

                // The trap a first-time user falls into: phones linked, nobody visible.
                val hidden = state.anonymousLinks.size
                if (hidden > 0) {
                    item(key = "hidden") {
                        GlassCard(Modifier.fillMaxWidth().padding(bottom = 6.dp), padding = PaddingValues(14.dp), tone = m.queued.copy(alpha = if (m.isDark) 0.12f else 0.18f), accent = m.queued) {
                            Column {
                                Text(
                                    if (hidden == 1) "1 Farhop phone is nearby but hidden" else "$hidden Farhop phones are nearby but hidden",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    if (state.settings.discoverable) "You're discoverable; they aren't. Ask them to tap Be discoverable on their Nearby screen, or scan each other's codes."
                                    else "You're carrying each other's sealed messages, but neither phone shows a name. Turn on Be discoverable on both phones to see each other and send a friend request — or scan each other's codes.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = m.textMuted,
                                )
                                if (!state.settings.discoverable) {
                                    androidx.compose.material3.TextButton(onClick = { vm.setDiscoverable(true) }, contentPadding = PaddingValues(0.dp)) {
                                        Text("Be discoverable now", color = m.signal, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }
                }

                val linked = state.authenticatedLinks
                if (linked.isNotEmpty()) {
                    item(key = "linked-label") { SectionLabel("Linked") }
                    items(linked, key = { it.endpointId }) { link ->
                        val c = link.nodeId?.let { byNode[it] }
                        PeerRow(
                            name = (c?.name ?: link.peerName ?: "Unknown") + "  " + (link.nodeId?.let { app.farhop.identity.NodeId.handleOfHex(it) } ?: ""),
                            hue = c?.hue ?: 180f,
                            verified = c?.verified == true,
                            live = true,
                            detail = buildString {
                                when {
                                    c?.mutual == true -> append("Friend · linked")
                                    c?.consentTheirs == true -> append("Wants to be friends")
                                    c?.consentMine == true -> append("Request sent · linked")
                                    else -> append("Linked · not friends yet")
                                }
                                if (!c?.status.isNullOrBlank()) append(" · ${c?.status}")
                                if (link.bundlesSent + link.bundlesReceived > 0) append(" · ↑${link.bundlesSent} ↓${link.bundlesReceived}")
                            },
                            onClick = { link.nodeId?.let { if (c?.mutual == true) onOpenChat(it) else onOpenContact(it) } },
                            onLong = { link.nodeId?.let(onOpenContact) },
                            action = when {
                                c == null || c.mutual || c.blocked -> null
                                c.consentTheirs -> "Accept" to { scope.launch { container.messages.befriend(c.nodeId) } }
                                c.consentMine -> null
                                else -> "Add friend" to { scope.launch { container.messages.befriend(c.nodeId) } }
                            },
                        )
                    }
                }

                val anon = state.anonymousLinks
                if (anon.isNotEmpty()) {
                    item(key = "anon-label") { SectionLabel("Relay-only links") }
                    items(anon, key = { "anon-" + it.endpointId }) { link ->
                        PeerRow(
                            name = "Anonymous Farhop phone",
                            hue = 40f,
                            verified = false,
                            live = true,
                            detail = "Neither side revealed identity · carrying sealed bundles · ↑${link.bundlesSent} ↓${link.bundlesReceived}",
                            onClick = {},
                            onLong = {},
                        )
                    }
                }

                val connecting = state.endpoints.values.filter { it.id !in state.links || state.links[it.id]?.let { l -> !l.authenticated && !l.anonymous } == true }
                if (connecting.isNotEmpty()) {
                    item(key = "connecting-label") { SectionLabel("Connecting") }
                    items(connecting, key = { "ep-" + it.id }) { ep ->
                        PeerRow(
                            name = "Farhop phone",
                            hue = 200f,
                            verified = false,
                            live = false,
                            detail = when (ep.state) {
                                LinkState.FOUND -> "Found · requesting link"
                                LinkState.CONNECTING -> "Linking…"
                                LinkState.CONNECTED -> "Authenticating…"
                            },
                            onClick = {},
                            onLong = {},
                        )
                    }
                }

                val known = contacts.filter { c -> linked.none { it.nodeId == c.nodeId } }
                if (known.isNotEmpty()) {
                    item(key = "known-label") { SectionLabel("Known · out of range") }
                    items(known, key = { "c-" + it.nodeId }) { c ->
                        PeerRow(
                            name = c.name + "  " + app.farhop.identity.NodeId.handleOfHex(c.nodeId),
                            hue = c.hue,
                            verified = c.verified,
                            live = false,
                            detail = buildString {
                                when {
                                    c.blocked -> append("Blocked")
                                    c.mutual -> append("Friend")
                                    c.consentTheirs -> append("Wants to be friends")
                                    c.consentMine -> append("Request sent")
                                    else -> append("Not friends")
                                }
                                append(" · last seen ${formatRelative(c.lastSeenAt)}")
                            },
                            onClick = { if (c.mutual && !c.blocked) onOpenChat(c.nodeId) else onOpenContact(c.nodeId) },
                            onLong = { onOpenContact(c.nodeId) },
                        )
                    }
                }

                if (linked.isEmpty() && connecting.isEmpty() && known.isEmpty()) {
                    item(key = "empty") {
                        EmptyState(
                            icon = Icons.Rounded.Radar,
                            title = if (state.running) "Nobody here yet" else "Mesh is off",
                            body = if (state.running) "Open Farhop on another phone within Bluetooth or Wi-Fi range. Phones link and authenticate automatically; verify in person with the QR code when you can."
                            else "Tap the status capsule above to start listening.",
                        )
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp))
    }
}

/**
 * The radar: you in the centre. Friends orbit bright on the inner ring,
 * recognised-but-not-yet-friends medium, relay-only links dim amber further
 * out, phones still connecting on the rim. Dots drift one orbit per minute so
 * the picture reads as live; positions are stable per endpoint so nothing
 * jumps when the list changes. Tapping a dot opens that person.
 */
@Composable
private fun Radar(
    state: MeshUiState,
    byNode: Map<String, ContactEntity>,
    modifier: Modifier,
    onOpenChat: (String) -> Unit,
    onOpenContact: (String) -> Unit,
) {
    val m = MaterialTheme.farhop
    val reduced = LocalReducedMotion.current
    val transition = rememberInfiniteTransition(label = "radar")
    val sweepAnim by transition.animateFloat(0f, 360f, infiniteRepeatable(tween(3600, easing = LinearEasing), RepeatMode.Restart), label = "sweep")
    val orbitAnim by transition.animateFloat(0f, 360f, infiniteRepeatable(tween(60_000, easing = LinearEasing), RepeatMode.Restart), label = "orbit")
    val active = state.running
    val sweep = if (reduced || !active) 0f else sweepAnim
    val orbit = if (reduced) 0f else orbitAnim
    val ringColor = m.line
    val signal = m.signal
    val queued = m.queued
    val bg = MaterialTheme.colorScheme.background

    GlassCard(modifier, padding = PaddingValues(0.dp), accent = if (active) signal else null) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val w = maxWidth
            val h = maxHeight
            val cx = w / 2
            val cy = h / 2
            val minDim = minOf(w, h)
            val rInner = minDim * 0.24f
            val rMid = minDim * 0.34f
            val rOuter = minDim * 0.44f

            Canvas(Modifier.fillMaxSize()) {
                val c = Offset(size.width / 2, size.height / 2)
                val md = size.minDimension
                // Faint grid: rings + cross-hairs.
                for (f in listOf(0.12f, 0.24f, 0.34f, 0.44f)) {
                    drawCircle(ringColor, radius = md * f, center = c, style = Stroke(1.dp.toPx()))
                }
                drawLine(ringColor, Offset(c.x, c.y - md * 0.44f), Offset(c.x, c.y + md * 0.44f), strokeWidth = 1.dp.toPx())
                drawLine(ringColor, Offset(c.x - md * 0.44f, c.y), Offset(c.x + md * 0.44f, c.y), strokeWidth = 1.dp.toPx())
                // Tick marks on the rim, every 30 degrees.
                for (i in 0 until 12) {
                    val a = Math.toRadians(i * 30.0)
                    val r1 = md * 0.44f
                    val r2 = md * 0.46f
                    drawLine(ringColor, Offset(c.x + r1 * cos(a).toFloat(), c.y + r1 * sin(a).toFloat()), Offset(c.x + r2 * cos(a).toFloat(), c.y + r2 * sin(a).toFloat()), strokeWidth = 1.dp.toPx())
                }
                if (active) {
                    rotate(sweep, pivot = c) {
                        drawArc(
                            brush = Brush.sweepGradient(0f to Color.Transparent, 0.80f to Color.Transparent, 1f to signal.copy(alpha = 0.40f), center = c),
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = true,
                            topLeft = Offset(c.x - md * 0.44f, c.y - md * 0.44f),
                            size = androidx.compose.ui.geometry.Size(md * 0.88f, md * 0.88f),
                        )
                    }
                }
                // You: a glowing core.
                drawCircle(Brush.radialGradient(0f to signal.copy(alpha = if (active) 0.45f else 0.15f), 1f to Color.Transparent, center = c, radius = 26.dp.toPx()), radius = 26.dp.toPx(), center = c)
                drawCircle(if (active) signal else ringColor, radius = 7.dp.toPx(), center = c)
                drawCircle(bg, radius = 2.5.dp.toPx(), center = c)
            }

            // Linked peers: friends bright on the inner ring, recognised contacts medium on the middle ring.
            val linked = state.authenticatedLinks
            linked.forEachIndexed { i, link ->
                val c = link.nodeId?.let { byNode[it] }
                val friend = link.friend || c?.mutual == true
                val angle = angleFor(link.endpointId, i, linked.size) + Math.toRadians(orbit.toDouble()).toFloat()
                val r = if (friend) rInner else rMid
                val sz = if (friend) 44.dp else 32.dp
                Node(
                    label = c?.name ?: link.peerName ?: "?",
                    color = avatarColor(c?.hue ?: 180f, m.isDark),
                    ring = if (friend) signal else m.lineBright,
                    bright = friend,
                    size = sz,
                    modifier = Modifier.offset(x = cx + r * cos(angle) - sz / 2, y = cy + r * sin(angle) - sz / 2),
                    onClick = { link.nodeId?.let { if (friend && c?.blocked != true) onOpenChat(it) else onOpenContact(it) } },
                )
            }
            // Relay-only links: dim amber dots on the middle ring, offset so they never sit on a friend.
            val anon = state.anonymousLinks
            anon.forEachIndexed { i, link ->
                val angle = angleFor(link.endpointId, i, anon.size) + Math.toRadians(orbit.toDouble() + 17.0).toFloat()
                Box(
                    Modifier
                        .offset(x = cx + rMid * cos(angle) - 6.dp, y = cy + rMid * sin(angle) - 6.dp)
                        .size(12.dp)
                        .background(queued.copy(alpha = 0.45f), CircleShape)
                        .border(1.dp, queued.copy(alpha = 0.6f), CircleShape),
                )
            }
            // Connecting endpoints on the rim.
            val pending = state.endpoints.values.filter { it.id !in state.links || state.links[it.id]?.let { l -> !l.authenticated && !l.anonymous } == true }
            pending.forEachIndexed { i, ep ->
                val angle = angleFor(ep.id, i, pending.size) + Math.toRadians(orbit.toDouble()).toFloat()
                Box(
                    Modifier
                        .offset(x = cx + rOuter * cos(angle) - 6.dp, y = cy + rOuter * sin(angle) - 6.dp)
                        .size(12.dp)
                        .glow(queued, radius = 3.dp, alpha = 0.5f)
                        .background(queued.copy(alpha = 0.9f), CircleShape)
                        .border(2.dp, bg, CircleShape),
                )
            }

            Row(Modifier.align(Alignment.BottomStart).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Pill(text = "You", color = signal, filled = true, onColor = m.onSignal)
                if (state.settings.relayEnabled) Pill(text = "Relaying", color = queued, icon = Icons.Rounded.AltRoute)
            }
            // Legend, so the dots never need explaining.
            Column(Modifier.align(Alignment.TopEnd).padding(12.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                LegendRow("Friends", signal, 1f)
                LegendRow("Known", m.lineBright, 1f)
                LegendRow("Relay only", queued, 0.6f)
            }
        }
    }
}

@Composable
private fun LegendRow(text: String, color: Color, alpha: Float) {
    val m = MaterialTheme.farhop
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = m.textFaint)
        Box(Modifier.size(7.dp).background(color.copy(alpha = alpha), CircleShape))
    }
}

private fun angleFor(id: String, index: Int, count: Int): Float {
    val base = -Math.PI.toFloat() / 2
    val spread = (2 * Math.PI / maxOf(count, 1)).toFloat()
    val jitter = ((id.hashCode() and 0xFF) / 255f - 0.5f) * spread * 0.35f
    return base + index * spread + jitter
}

@Composable
private fun Node(label: String, color: Color, ring: Color, bright: Boolean, size: androidx.compose.ui.unit.Dp, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .then(if (bright) Modifier.glow(ring, radius = 8.dp, alpha = 0.55f) else Modifier)
            .size(size)
            .clip(CircleShape)
            .background(if (bright) color else color.copy(alpha = 0.7f))
            .border(if (bright) 2.dp else 1.dp, ring, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(initials(label), style = if (bright) MaterialTheme.typography.labelLarge else MaterialTheme.typography.labelSmall, color = OnAccentInk, fontWeight = FontWeight.Bold)
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun PeerRow(
    name: String,
    hue: Float,
    verified: Boolean,
    live: Boolean,
    detail: String,
    onClick: () -> Unit,
    onLong: () -> Unit,
    /** An inline one-tap action, e.g. "Add friend" / "Accept". */
    action: Pair<String, () -> Unit>? = null,
) {
    val m = MaterialTheme.farhop
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(m.surface2)
            .border(1.dp, if (live) m.signal.copy(alpha = 0.35f) else m.line, RoundedCornerShape(18.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLong)
            .heightIn(min = 64.dp)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(name = name, hue = hue, size = 44.dp, verified = verified, live = live)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = if (live) m.signal else m.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (action != null) {
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(m.signal)
                    .clickable(onClick = action.second)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(action.first, style = MaterialTheme.typography.labelLarge, color = m.onSignal, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
