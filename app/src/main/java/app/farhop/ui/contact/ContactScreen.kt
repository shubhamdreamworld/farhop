package app.farhop.ui.contact

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.farhop.AppContainer
import app.farhop.data.MessagesRepository
import app.farhop.identity.LocalIdentity
import app.farhop.identity.NodeId
import app.farhop.protocol.ContactCard
import app.farhop.ui.MeshUiState
import app.farhop.ui.components.Avatar
import app.farhop.ui.components.GlassCard
import app.farhop.ui.components.Hairline
import app.farhop.ui.components.Pill
import app.farhop.ui.components.SectionLabel
import app.farhop.ui.components.SheetHandle
import app.farhop.ui.components.SubScreenBar
import app.farhop.ui.components.glowShadow
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.graphics.Brush
import app.farhop.ui.qr.Qr
import app.farhop.ui.theme.farhop
import app.farhop.util.groupedFingerprint
import kotlinx.coroutines.launch

@Composable
fun ContactScreen(
    container: AppContainer,
    state: MeshUiState,
    contactId: String,
    onBack: () -> Unit,
    onOpenChat: () -> Unit,
) {
    val contact by remember(contactId) { container.messages.contact(contactId) }.collectAsStateWithLifecycle(initialValue = null)
    val m = MaterialTheme.farhop
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var showMyCode by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmBlock by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    val live = state.authenticatedLinks.any { it.nodeId == contactId }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            SubScreenBar(title = "", onBack = onBack)
            val c = contact
            if (c == null) return@Column

            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Avatar(name = c.name, hue = c.hue, size = 92.dp, verified = c.verified, live = live)
                Spacer(Modifier.height(14.dp))
                Text(c.name, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.clickable { renaming = true })
                Text(NodeId.handleOfHex(c.nodeId), style = MaterialTheme.typography.titleSmall, color = m.textFaint)
                if (!c.status.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(c.status, style = MaterialTheme.typography.bodyMedium, color = m.signal)
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        c.blocked -> Pill("Blocked", m.danger)
                        c.mutual -> Pill("Friends", m.signal)
                        c.consentTheirs -> Pill("Wants to be friends", m.queued)
                        c.consentMine -> Pill("Request sent", m.textMuted)
                        else -> Pill("Not friends", m.textMuted)
                    }
                    if (c.verified) Pill("Verified in person", m.verified, icon = Icons.Rounded.Verified) else Pill("Not verified", m.queued)
                    if (live) Pill("Linked now", m.signal)
                }
                if (c.mutual) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (c.starred) "★ Starred · voice notes play out loud on arrival" else "☆ Star this friend · voice notes play out loud, first in SOS",
                        style = MaterialTheme.typography.labelLarge, color = if (c.starred) m.queued else m.textMuted,
                        modifier = Modifier.clickable { scope.launch { container.messages.setStarred(contactId, !c.starred) } }.padding(vertical = 4.dp),
                    )
                }
                if (!c.mutual && !c.blocked) {
                    Spacer(Modifier.height(14.dp))
                    app.farhop.ui.onboarding.PrimaryButton(
                        text = if (c.consentTheirs) "Accept friend request" else if (c.consentMine) "Request sent · waiting" else "Add friend",
                        enabled = !c.consentMine || c.consentTheirs,
                        onClick = { scope.launch { container.messages.befriend(contactId); snackbar.showSnackbar(if (c.consentTheirs) "You're now friends" else "Request sent") } },
                    )
                }
                Spacer(Modifier.height(22.dp))

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ActionTile(Icons.Rounded.ChatBubble, "Message", Modifier.weight(1f), onClick = onOpenChat)
                    ActionTile(Icons.Rounded.QrCodeScanner, "Scan theirs", Modifier.weight(1f)) {
                        scope.launch {
                            val raw = when (val s = Qr.scan(context)) {
                                is Qr.ScanResult.Scanned -> s.text
                                Qr.ScanResult.Cancelled -> return@launch
                                Qr.ScanResult.CameraDenied -> { snackbar.showSnackbar("Farhop needs the camera to read a code. Allow Camera for Farhop in the phone's Settings, or compare the fingerprints below in person and tap Mark as verified."); return@launch }
                                is Qr.ScanResult.Unavailable -> { snackbar.showSnackbar("Scanning isn't available on this phone. Compare the fingerprints below in person and tap Mark as verified instead."); return@launch }
                            }
                            val card = Qr.decodeCard(raw)
                            val me = state.identity ?: return@launch
                            val msg = when (val r = if (card == null) MessagesRepository.ImportResult.Invalid else container.messages.importCard(card, me.signPub)) {
                                is MessagesRepository.ImportResult.Added -> if (r.contactId == contactId) (if (r.mutual) "${c.name} verified — you're friends ✓" else "${c.name} verified · request sent") else "That code belongs to ${card?.name}; request sent to them instead"
                                is MessagesRepository.ImportResult.KeyMismatch -> "⚠ This code's key does not match the ${r.existingName} you know"
                                MessagesRepository.ImportResult.Invalid -> "That isn't a Farhop code"
                                MessagesRepository.ImportResult.Self -> "That's your own code"
                            }
                            snackbar.showSnackbar(msg)
                        }
                    }
                    ActionTile(Icons.Rounded.QrCode2, "Show mine", Modifier.weight(1f)) { showMyCode = true }
                }
                Spacer(Modifier.height(24.dp))

                SectionLabel("Their fingerprint", Modifier.align(Alignment.Start))
                Spacer(Modifier.height(8.dp))
                GlassCard(Modifier.fillMaxWidth(), accent = if (c.verified) m.verified else null) {
                    Column {
                        Text(
                            NodeId.fingerprint(c.signPub).groupedFingerprint(),
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, lineHeight = androidx.compose.ui.unit.TextUnit(22f, androidx.compose.ui.unit.TextUnitType.Sp)),
                            color = if (c.verified) m.verified else MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            if (c.verified) "You confirmed this key in person. If it ever changes, Farhop will refuse the new one until you verify again."
                            else "Compare this with the fingerprint on ${c.name}'s phone, or scan their code. Until then, someone nearby could in principle be impersonating them.",
                            style = MaterialTheme.typography.bodySmall,
                            color = m.textMuted,
                        )
                        if (!c.verified) {
                            Spacer(Modifier.height(8.dp))
                            TextButton(onClick = { scope.launch { container.messages.setVerified(contactId, true); snackbar.showSnackbar("Marked as verified") } }, contentPadding = PaddingValues(0.dp)) {
                                Text("I compared it by eye — mark verified", color = m.signal)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))

                SectionLabel("Manage", Modifier.align(Alignment.Start))
                Spacer(Modifier.height(8.dp))
                GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(0.dp)) {
                    Column {
                        ManageRow(
                            Icons.Rounded.Block,
                            if (c.blocked) "Unblock" else "Block",
                            if (c.blocked) "They can link and message you again." else "Disconnects now, hides the chat, drops anything they send. Unblock later from People → Out of range.",
                            m.danger,
                        ) { confirmBlock = true }
                        Hairline()
                        ManageRow(Icons.Rounded.DeleteOutline, "Delete conversation", "Clears the chat on this phone and hides it until a new message arrives.", m.textMuted) { confirmDelete = true }
                        Hairline()
                        ManageRow(Icons.Rounded.PersonRemove, "Remove friend", "Forgets ${c.name} completely: keys, chat, friendship. They'd have to be added again.", m.textMuted) { confirmRemove = true }
                    }
                }
                Spacer(Modifier.height(40.dp))
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp))
    }

    if (showMyCode) state.identity?.let { MyCodeSheet(it) { showMyCode = false } }

    if (renaming) {
        var name by remember { mutableStateOf(contact?.name ?: "") }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename contact") },
            text = { OutlinedTextField(value = name, onValueChange = { if (it.length <= 32) name = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { scope.launch { container.messages.rename(contactId, name) }; renaming = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete conversation?") },
            text = { Text("Messages are removed from this phone and the chat disappears from the list until something new arrives. Copies already carried by relays keep travelling until they expire.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; scope.launch { container.messages.deleteConversation(contactId); app.farhop.ui.onMain(onBack) } }) { Text("Delete", color = m.danger) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
    if (confirmBlock) {
        val blocked = contact?.blocked == true
        AlertDialog(
            onDismissRequest = { confirmBlock = false },
            title = { Text(if (blocked) "Unblock ${contact?.name}?" else "Block ${contact?.name}?") },
            text = { Text(if (blocked) "They'll be able to link with you and message you again." else "Any live link is dropped right now, the chat is hidden, and anything they send is thrown away. They are not told.") },
            confirmButton = { TextButton(onClick = { confirmBlock = false; scope.launch { container.messages.setBlocked(contactId, !blocked); if (!blocked) app.farhop.ui.onMain(onBack) } }) { Text(if (blocked) "Unblock" else "Block", color = if (blocked) m.signal else m.danger) } },
            dismissButton = { TextButton(onClick = { confirmBlock = false }) { Text("Cancel") } },
        )
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove ${contact?.name}?") },
            text = { Text("Their keys, the chat and the friendship are deleted from this phone. If they message you again it arrives as a new friend request.") },
            confirmButton = { TextButton(onClick = { confirmRemove = false; scope.launch { container.messages.removeFriend(contactId); app.farhop.ui.onMain(onBack) } }) { Text("Remove", color = m.danger) } },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ActionTile(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    val m = MaterialTheme.farhop
    Column(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(m.surface2)
            .border(1.dp, Brush.verticalGradient(0f to m.signal.copy(alpha = 0.45f), 0.3f to m.line, 1f to m.line), RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .heightIn(min = 64.dp)
            .padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = m.signal, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun ManageRow(icon: ImageVector, title: String, body: String, tint: Color, onClick: () -> Unit) {
    val m = MaterialTheme.farhop
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodySmall, color = m.textMuted)
        }
    }
}

/** Bottom sheet with our QR contact card, reused from Settings. */
@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
fun MyCodeSheet(me: LocalIdentity, onDismiss: () -> Unit) {
    val m = MaterialTheme.farhop
    val density = LocalDensity.current
    val text = remember(me) { Qr.encodeCard(ContactCard(name = me.name, signPub = me.signPub, dhPub = me.dhPub, kemHash = me.kemHash)) }
    val sizePx = with(density) { 240.dp.roundToPx() }
    val bitmap = remember(text, sizePx) { Qr.bitmap(text, sizePx, dark = 0xFF05080F.toInt(), light = 0xFFFFFFFF.toInt()) }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = m.surface2, dragHandle = { SheetHandle() }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Your Farhop code", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(4.dp))
            Text("Let the other person scan this to verify you and add your keys.", style = MaterialTheme.typography.bodyMedium, color = m.textMuted, textAlign = TextAlign.Center)
            Spacer(Modifier.height(20.dp))
            Box(Modifier.glowShadow(m.signal, RoundedCornerShape(20.dp), 18.dp).clip(RoundedCornerShape(20.dp)).background(Color.White).padding(14.dp)) {
                Image(bitmap.asImageBitmap(), contentDescription = "QR code with your public keys", modifier = Modifier.size(240.dp))
            }
            Spacer(Modifier.height(16.dp))
            Text("${me.name}  ${NodeId.handle(me.nodeId)}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(
                me.fingerprint.groupedFingerprint(),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = m.textMuted,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(32.dp))
        }
    }
}
