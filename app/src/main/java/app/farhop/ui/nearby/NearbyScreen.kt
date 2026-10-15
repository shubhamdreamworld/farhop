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
                            .size(40.dp)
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
                    Radar(state, byNode, Modifier.fillMaxWidth().height(290.dp).padding(bottom = 8.dp))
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
                        GlassCard(Modifier.fillMaxWidth().padding(bottom = 6.dp), padding = PaddingValues(14.dp), tone = m.queued.copy(alpha = if (m.isDark) 0.12f else 0.18f)) {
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
                                    c?.consentTheirs == true -> append("Wants to be friends · tap to accept")
                                    c?.consentMine == true -> append("Request sent · linked")
                                    else -> append("Linked · not friends yet · tap to add")
                                }
                                if (!c?.status.isNullOrBlank()) append(" · ${c?.status}")
                                if (link.bundlesSent + link.bundlesReceived > 0) append(" · ↑${link.bundlesSent} ↓${link.bundlesReceived}")
                            },
                            onClick = { link.nodeId?.let { if (c?.mutual == true) onOpenChat(it) else onOpenContact(it) } },
                            onLong = { link.nodeId?.let(onOpenContact) },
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
 * The radar: you in the centre, linked phones on the inner ring, phones still
 * connecting on the outer ring. Positions are stable per endpoint so nodes do
 * not jump around as the list changes.
 */
@Composable
private fun Radar(state: MeshUiState, byNode: Map<String, ContactEntity>, modifier: Modifier) {
    val m = MaterialTheme.farhop
    val transition = rememberInfiniteTransition(label = "radar")
    val sweep by transition.animateFloat(0f, 360f, infiniteRepeatable(tween(3600, easing = LinearEasing), RepeatMode.Restart), label = "sweep")
    val ringColor = m.line
    val signal = m.signal
    val queued = m.queued
    val active = state.running

    GlassCard(modifier, padding = PaddingValues(0.dp)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val w = maxWidth
            val h = maxHeight
            val cx = w / 2
            val cy = h / 2
            val rInner = minOf(w, h) * 0.26f
            val rOuter = minOf(w, h) * 0.42f

            Canvas(Modifier.fillMaxSize()) {
                val c = Offset(size.width / 2, size.height / 2)
                val minDim = size.minDimension
                for (f in listOf(0.14f, 0.26f, 0.42f)) {
                    drawCircle(ringColor, radius = minDim * f, center = c, style = Stroke(1.dp.toPx()))
                }
                drawLine(ringColor, Offset(c.x, c.y - minDim * 0.42f), Offset(c.x, c.y + minDim * 0.42f), strokeWidth = 1.dp.toPx())
                drawLine(ringColor, Offset(c.x - minDim * 0.42f, c.y), Offset(c.x + minDim * 0.42f, c.y), strokeWidth = 1.dp.toPx())
                if (active) {
                    rotate(sweep, pivot = c) {
                        drawArc(
                            brush = Brush.sweepGradient(0f to Color.Transparent, 0.82f to Color.Transparent, 1f to signal.copy(alpha = 0.35f), center = c),
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = true,
                            topLeft = Offset(c.x - minDim * 0.42f, c.y - minDim * 0.42f),
                            size = androidx.compose.ui.geometry.Size(minDim * 0.84f, minDim * 0.84f),
                        )
                    }
                }
                drawCircle(signal.copy(alpha = 0.18f), radius = 18.dp.toPx(), center = c)
                drawCircle(if (active) signal else ringColor, radius = 7.dp.toPx(), center = c)
            }

            // Linked peers on the inner ring.
            state.authenticatedLinks.forEachIndexed { i, link ->
                val angle = angleFor(link.endpointId, i, state.authenticatedLinks.size)
                val c = link.nodeId?.let { byNode[it] }
                Node(
                    label = c?.name ?: link.peerName ?: "?",
                    color = avatarColor(c?.hue ?: 180f, m.isDark),
                    ring = signal,
                    modifier = Modifier.offset(x = cx + rInner * cos(angle) - 22.dp, y = cy + rInner * sin(angle) - 22.dp),
                )
            }
            // Connecting endpoints on the outer ring.
            val pending = state.endpoints.values.filter { it.id !in state.links || state.links[it.id]?.let { l -> !l.authenticated && !l.anonymous } == true }
            pending.forEachIndexed { i, ep ->
                val angle = angleFor(ep.id, i, pending.size)
                Box(
                    Modifier
                        .offset(x = cx + rOuter * cos(angle) - 7.dp, y = cy + rOuter * sin(angle) - 7.dp)
                        .size(14.dp)
                        .background(queued.copy(alpha = 0.9f), CircleShape)
                        .border(2.dp, MaterialTheme.colorScheme.background, CircleShape),
                )
            }

            Row(Modifier.align(Alignment.BottomStart).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Pill(text = "You", color = signal, filled = true, onColor = m.onSignal)
                if (state.settings.relayEnabled) Pill(text = "Relaying", color = queued, icon = Icons.Rounded.AltRoute)
            }
        }
    }
}

private fun angleFor(id: String, index: Int, count: Int): Float {
    val base = -Math.PI.toFloat() / 2
    val spread = (2 * Math.PI / maxOf(count, 1)).toFloat()
    val jitter = ((id.hashCode() and 0xFF) / 255f - 0.5f) * spread * 0.35f
    return base + index * spread + jitter
}

@Composable
private fun Node(label: String, color: Color, ring: Color, modifier: Modifier) {
    Box(
        modifier
            .size(44.dp)
            .background(color, CircleShape)
            .border(2.dp, ring, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(initials(label), style = MaterialTheme.typography.labelLarge, color = Color(0xFF0B1220), fontWeight = FontWeight.Bold)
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
) {
    val m = MaterialTheme.farhop
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(m.surface2)
            .border(1.dp, m.line, RoundedCornerShape(18.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLong)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(name = name, hue = hue, size = 44.dp, verified = verified, live = live)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = if (live) m.signal else m.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
