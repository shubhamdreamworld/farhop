package app.farhop.ui.chat

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material.icons.rounded.AddCircle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.farhop.AppContainer
import app.farhop.data.MediaUi
import app.farhop.data.Message
import app.farhop.data.MessagesRepository
import app.farhop.media.MediaPrep
import app.farhop.media.PrepResult
import app.farhop.protocol.BundleKind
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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

@Composable
fun ChatScreen(
    container: AppContainer,
    state: MeshUiState,
    contactId: String,
    onBack: () -> Unit,
    onOpenContact: () -> Unit,
) {
    val contact by remember(contactId) { container.messages.contact(contactId) }.collectAsStateWithLifecycle(initialValue = null)
    val messages by remember(contactId) { container.messages.conversation(contactId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val media by remember(contactId) { container.messages.media(contactId) }.collectAsStateWithLifecycle(initialValue = emptyMap())
    val m = MaterialTheme.farhop
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val context = LocalContext.current
    var draft by rememberSaveable { mutableStateOf("") }
    var showAttach by remember { mutableStateOf(false) }
    var preparing by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var viewing by remember { mutableStateOf<MediaUi?>(null) }
    // On-device AI answers under messages (translations), by message id, kept for this run of the app.
    val aiNotes by container.aiRequester.notes.collectAsStateWithLifecycle()
    var captureUri by rememberSaveable { mutableStateOf<Uri?>(null) }

    val link = state.authenticatedLinks.firstOrNull { it.nodeId == contactId }
    val relaysAvailable = state.authenticatedLinks.any { it.peerRelays && it.nodeId != contactId }

    fun attach(uri: Uri?, video: Boolean, fromCapture: Boolean) {
        if (uri == null) return
        preparing = true
        scope.launch {
            when (val r = if (video) MediaPrep.video(context, uri) else MediaPrep.image(context, uri)) {
                is PrepResult.Ready -> if (container.messages.sendMedia(contactId, r.media) == null) notice = "Could not send that."
                is PrepResult.Refused -> notice = r.reason
            }
            if (fromCapture) Capture.discard(context, uri)
            preparing = false
        }
    }
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { attach(it, video = false, fromCapture = false) }
    val pickClip = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { attach(it, video = true, fromCapture = false) }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) attach(captureUri, video = false, fromCapture = true) else captureUri?.let { Capture.discard(context, it) } }
    val recordClip = rememberLauncherForActivityResult(Capture.RecordClip()) { ok -> if (ok) attach(captureUri, video = true, fromCapture = true) else captureUri?.let { Capture.discard(context, it) } }

    if (showAttach) {
        AttachSheet(
            directLink = link != null,
            onDismiss = { showAttach = false },
            onPick = { choice ->
                showAttach = false
                runCatching {
                    when (choice) {
                        AttachChoice.PHOTO_GALLERY -> pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        AttachChoice.CLIP_GALLERY -> pickClip.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                        AttachChoice.PHOTO_CAMERA -> { captureUri = Capture.newTarget(context, "jpg"); takePhoto.launch(captureUri!!) }
                        AttachChoice.CLIP_CAMERA -> { captureUri = Capture.newTarget(context, "mp4"); recordClip.launch(captureUri!!) }
                    }
                }.onFailure { notice = "No camera or gallery app was found on this phone." }
            },
        )
    }
    viewing?.let { v -> MediaViewer(container.messages, v.id, v.mime, onClose = { viewing = null }) }

    var protection by remember { mutableStateOf(0) }
    LaunchedEffect(contactId, link, contact?.kemPub) { protection = container.messages.protectionFor(contactId) }
    LaunchedEffect(contactId) { container.messages.markRead(contactId) }
    DisposableEffect(contactId) {
        container.currentChatId.value = contactId
        androidx.core.app.NotificationManagerCompat.from(context).cancel(contactId.hashCode())
        onDispose { if (container.currentChatId.value == contactId) container.currentChatId.value = null }
    }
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
                Bubble(
                    msg = msg,
                    grouped = grouped,
                    protection = protection,
                    media = msg.mediaId?.let { media[it] },
                    linked = link != null,
                    onOpenMedia = { mu ->
                        if (!mu.complete) return@Bubble
                        if (app.farhop.protocol.Media.isAudio(mu.mime)) scope.launch { container.messages.loadMedia(mu.id)?.let { container.ptt.playNote(it) } }
                        else viewing = mu
                    },
                    onDelete = { everyone -> scope.launch { container.messages.deleteMessage(msg.id, everyone) } },
                    aiNote = aiNotes[msg.id],
                    // Who would translate: this phone, a linked friend's phone with AI, or nobody (no menu items).
                    aiWhere = when (val r = container.aiRequester.route(state.authenticatedLinks)) {
                        app.farhop.ai.AiRoute.Here -> "on this phone"
                        is app.farhop.ai.AiRoute.Friend -> "on ${r.name}'s phone"
                        app.farhop.ai.AiRoute.Nobody -> null
                    },
                    onTranslate = { target -> scope.launch { container.aiRequester.translate(msg.id, VoiceText.strip(msg.body), target) } },
                )
            }
        }

        // Composer
        Column(Modifier.fillMaxWidth().background(m.surface2).windowInsetsPadding(WindowInsets.navigationBars).imePadding()) {
            Hairline()
            val line = notice ?: if (preparing) "Preparing…" else null
            if (line != null) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(line, style = MaterialTheme.typography.bodySmall, color = if (notice != null) m.danger else m.textMuted, modifier = Modifier.weight(1f))
                    if (notice != null) Text("OK", style = MaterialTheme.typography.labelLarge, color = m.signal, modifier = Modifier.clickable { notice = null }.padding(4.dp))
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                val canAttach = contact?.blocked != true && contact?.mutual == true && !preparing
                val pttState by container.ptt.state.collectAsStateWithLifecycle()
                val recording = pttState.mode == app.farhop.audio.PttEngine.Mode.RECORDING
                // Voice note: tap to record (up to 15 s), tap again to send through the mesh.
                IconButton(
                    onClick = {
                        if (recording) { container.ptt.stopTalking(); return@IconButton }
                        if (!app.farhop.ui.Permissions.micGranted(context)) { notice = "Allow the microphone to record a voice note."; return@IconButton }
                        if (container.ptt.state.value.mode != app.farhop.audio.PttEngine.Mode.IDLE) return@IconButton
                        container.ptt.startNote(contactId)
                    },
                    enabled = canAttach, modifier = Modifier.size(46.dp),
                ) {
                    Icon(Icons.Rounded.Mic, contentDescription = if (recording) "Stop and send" else "Record a voice note", tint = if (recording) m.danger else if (canAttach) m.signal else m.textFaint, modifier = Modifier.size(26.dp))
                }
                LaunchedEffect(recording) {
                    if (recording) {
                        kotlinx.coroutines.delay(app.farhop.protocol.Media.MAX_NOTE_MS.toLong())
                        if (container.ptt.state.value.mode == app.farhop.audio.PttEngine.Mode.RECORDING) container.ptt.stopTalking()
                    }
                }
                val burst by container.ptt.lastBurst.collectAsStateWithLifecycle()
                LaunchedEffect(burst) {
                    val b = burst ?: return@LaunchedEffect
                    if (b.contactId != contactId || b.groupId != null || b.durationMs < 300) return@LaunchedEffect
                    preparing = true
                    val bytes = withContext(Dispatchers.Default) { app.farhop.audio.VoiceNote.encode(b.pcm) }
                    if (bytes == null) notice = "This phone cannot encode voice notes."
                    else if (bytes.size > app.farhop.protocol.Media.MAX_NOTE_BYTES) notice = "That note is too long."
                    else if (container.messages.sendMedia(contactId, app.farhop.media.PreparedMedia(bytes, app.farhop.protocol.Media.MIME_NOTE, 1, 1, b.durationMs, ByteArray(0), direct = false)) == null) notice = "Could not send the note."
                    container.ptt.clearLastBurst()
                    preparing = false
                }
                IconButton(onClick = { showAttach = true }, enabled = canAttach, modifier = Modifier.size(46.dp)) {
                    Icon(Icons.Rounded.AddCircle, contentDescription = "Send a photo or clip", tint = if (canAttach) m.signal else m.textFaint, modifier = Modifier.size(28.dp))
                }
                Spacer(Modifier.width(4.dp))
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

/**
 * One message. Long-press for "Delete for me" / "Delete for everyone"; the
 * second one asks the other phone to drop its copy too, and either side of
 * the chat may do it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Bubble(
    msg: Message,
    grouped: Boolean,
    protection: Int,
    media: MediaUi?,
    linked: Boolean,
    onOpenMedia: (MediaUi) -> Unit,
    onDelete: (everyone: Boolean) -> Unit,
    aiNote: app.farhop.ai.AiNote? = null,
    /** Where a translation would run ("on Alpha's phone"); null hides the Translate items. */
    aiWhere: String? = null,
    /** Translate with on-device AI (this phone or a friend's); target language in English. */
    onTranslate: ((String) -> Unit)? = null,
) {
    val m = MaterialTheme.farhop
    var menu by remember { mutableStateOf(false) }
    val shape = if (msg.outgoing) {
        RoundedCornerShape(topStart = 20.dp, topEnd = if (grouped) 20.dp else 6.dp, bottomStart = 20.dp, bottomEnd = 6.dp)
    } else {
        RoundedCornerShape(topStart = if (grouped) 20.dp else 6.dp, topEnd = 20.dp, bottomStart = 6.dp, bottomEnd = 20.dp)
    }
    val isMedia = msg.kind == BundleKind.MEDIA_META
    Row(
        Modifier.fillMaxWidth().padding(top = if (grouped) 0.dp else 8.dp),
        horizontalArrangement = if (msg.outgoing) Arrangement.End else Arrangement.Start,
    ) {
        Box {
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Delete for me") }, onClick = { menu = false; onDelete(false) })
                DropdownMenuItem(text = { Text("Delete for everyone", color = m.danger) }, onClick = { menu = false; onDelete(true) })
                if (onTranslate != null && aiWhere != null && !isMedia) {
                    for (lang in listOf("Hindi", "English")) DropdownMenuItem(
                        text = {
                            Column {
                                Text("Translate to $lang")
                                // A friend's phone sees the text it translates: say whose before it goes.
                                Text(aiWhere, style = MaterialTheme.typography.labelSmall, color = m.textFaint)
                            }
                        },
                        onClick = { menu = false; onTranslate(lang) },
                    )
                }
            }
        Column(
            Modifier
                .widthIn(max = 300.dp)
                .clip(shape)
                .background(if (msg.outgoing) Brush.linearGradient(listOf(m.bubbleOut, m.bubbleOutDeep)) else SolidColor(m.bubbleIn))
                .border(1.dp, if (msg.outgoing) m.signal.copy(alpha = 0.22f) else m.line, shape)
                .combinedClickable(
                    onClick = { if (isMedia && media != null) onOpenMedia(media) },
                    onLongClick = { menu = true },
                )
                .padding(horizontal = if (isMedia) 6.dp else 14.dp, vertical = if (isMedia) 6.dp else 10.dp),
        ) {
            if (isMedia) {
                if (media != null) MediaBubble(media, linked, width = 240.dp)
                else Text(msg.body, style = MaterialTheme.typography.bodyLarge, color = m.textMuted)
            } else if (VoiceText.isVoice(msg.body)) {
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
            if (aiNote != null) {
                // On-device AI answer (a translation), set apart from the message itself.
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.Top) {
                    Text("✦", style = MaterialTheme.typography.bodyMedium, color = m.signal)
                    Spacer(Modifier.width(6.dp))
                    Text(aiNoteText(aiNote), style = MaterialTheme.typography.bodyMedium, color = if (aiNote is app.farhop.ai.AiNote.Failed) m.danger else m.textMuted)
                }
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
}

/** The line under a message the AI worked on: pending, the answer and who gave it, or what went wrong. */
internal fun aiNoteText(n: app.farhop.ai.AiNote): String = when (n) {
    is app.farhop.ai.AiNote.Working ->
        if (n.helperName == null) "Translating on this phone…"
        else "Asked ${n.helperName}'s phone… It answers when Farhop is open there."
    is app.farhop.ai.AiNote.Done -> {
        val where = n.byName?.let { "$it's phone" } ?: "this phone"
        val model = n.model?.let { " · $it" } ?: ""
        "${n.text}\n— translated on $where$model · ${n.ms / 100 / 10.0} s"
    }
    is app.farhop.ai.AiNote.Failed -> "Couldn't translate: ${n.reason}"
}
