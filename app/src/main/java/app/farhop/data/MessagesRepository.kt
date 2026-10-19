package app.farhop.data

import app.farhop.data.db.ContactEntity
import app.farhop.data.db.ConversationRow
import app.farhop.data.db.GroupEntity
import app.farhop.data.db.GroupMemberEntity
import app.farhop.data.db.GroupRow
import app.farhop.data.db.MediaEntity
import app.farhop.data.db.MeshDatabase
import app.farhop.data.db.MessageEntity
import app.farhop.data.db.MetVia
import app.farhop.identity.NodeId
import app.farhop.media.PreparedMedia
import app.farhop.mesh.MeshEngine
import app.farhop.protocol.ContactCard
import app.farhop.security.Crypto
import app.farhop.security.SecretBox
import app.farhop.util.toHex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File

/** A message with its body decrypted for display. */
data class Message(
    val id: String,
    /** The other party (1:1) or the sender (group). */
    val contactId: String,
    val outgoing: Boolean,
    val body: String,
    val createdAt: Long,
    val state: Int,
    val deliveredAt: Long?,
    val groupId: String? = null,
    val deliveredCount: Int = 0,
    val kind: Int = 1,
    /** Set for photo / clip messages; look it up in [MessagesRepository.media]. */
    val mediaId: String? = null,
)

/** What the chat needs to draw a photo or clip bubble. */
data class MediaUi(
    val id: String,
    val mime: String,
    val width: Int,
    val height: Int,
    val durationMs: Int,
    val complete: Boolean,
    val received: Int,
    val chunks: Int,
    val direct: Boolean,
    val outgoing: Boolean,
    val thumb: ByteArray?,
)

/** One row in the Chats list: a person or a group. */
data class Conversation(
    val id: String,
    val isGroup: Boolean,
    val name: String,
    /** `#7K3P` for people; member count text for groups. */
    val handle: String,
    val verified: Boolean,
    val blocked: Boolean,
    /** People: consent is mutual. Groups: invite accepted. */
    val active: Boolean,
    /** People: they asked, I have not answered. Groups: invite waiting. */
    val pendingMine: Boolean,
    /** People: I asked, waiting for them. */
    val pendingTheirs: Boolean,
    val status: String?,
    val hue: Float,
    val lastSeenAt: Long,
    val preview: String?,
    val lastOutgoing: Boolean,
    val lastState: Int?,
    val lastAt: Long?,
    val unread: Int,
)

/** Read side for the UI; decrypts bodies with the storage key on the way out. */
class MessagesRepository(
    private val db: MeshDatabase,
    private val storage: SecretBox,
    private val engine: MeshEngine,
) {
    fun conversations(): Flow<List<Conversation>> =
        combine(db.messages().observeConversations(), db.messages().observeGroupRows()) { people, groups ->
            (people.map { it.toConversation() } + groups.map { it.toConversation() })
                .sortedByDescending { it.lastAt ?: it.lastSeenAt }
        }

    fun conversation(contactId: String): Flow<List<Message>> =
        db.messages().observeConversation(contactId).map { list -> list.map { it.toMessage() } }

    fun groupConversation(groupId: String): Flow<List<Message>> =
        db.messages().observeGroup(groupId).map { list -> list.map { it.toMessage() } }

    /** Photos and clips in one chat, keyed by media id. */
    fun media(contactId: String): Flow<Map<String, MediaUi>> =
        db.media().observeForContact(contactId).map { list -> list.associate { it.id to it.toUi() } }

    fun contact(contactId: String): Flow<ContactEntity?> = db.contacts().observe(contactId)
    fun contacts(): Flow<List<ContactEntity>> = db.contacts().observeAll()
    fun friends(): Flow<List<ContactEntity>> = db.contacts().observeFriends()
    fun group(groupId: String): Flow<GroupEntity?> = db.groups().observe(groupId)
    fun members(groupId: String): Flow<List<GroupMemberEntity>> = db.groups().observeMembers(groupId)
    fun unreadCount(): Flow<Int> = db.messages().observeUnreadCount()
    fun chainCount(contactId: String): Flow<Int> = db.chains().observeCountFor(contactId)

    suspend fun send(contactId: String, text: String): String? = engine.sendText(contactId, text)
    suspend fun sendMedia(contactId: String, media: PreparedMedia): String? = engine.sendMedia(contactId, media)
    suspend fun sendToGroup(groupId: String, text: String): String? = engine.sendGroupText(groupId, text)
    suspend fun protectionFor(contactId: String): Int = engine.protectionFor(contactId)
    suspend fun markRead(contactId: String) = db.messages().markRead(contactId)
    suspend fun markGroupRead(groupId: String) = db.messages().markGroupRead(groupId)
    suspend fun setVerified(contactId: String, verified: Boolean) = db.contacts().setVerified(contactId, verified)
    suspend fun setBlocked(contactId: String, blocked: Boolean) = engine.setBlocked(contactId, blocked)
    suspend fun rename(contactId: String, name: String) = db.contacts().rename(contactId, name.trim().take(32))

    /** The full decrypted photo / clip bytes, for the viewer. */
    suspend fun loadMedia(mediaId: String): ByteArray? = withContext(Dispatchers.IO) { engine.files.read(mediaId) }

    /** A short-lived plain file for the video player; call [discardPlayable] when the viewer closes. */
    suspend fun playable(mediaId: String): File? = withContext(Dispatchers.IO) { engine.files.playable(mediaId) }
    fun discardPlayable(mediaId: String) = engine.files.discardPlayable(mediaId)

    /** Removes one message here; with [everyone], on the other person's phone too. */
    suspend fun deleteMessage(messageId: String, everyone: Boolean): Boolean = engine.deleteMessage(messageId, everyone)

    // ---- field: SOS, radar, channels ----------------------------------------

    fun sosEvents(): Flow<List<app.farhop.data.db.SosEventEntity>> = db.sos().observeRecent(System.currentTimeMillis() - 24L * 60 * 60 * 1000)
    fun waypoints(): Flow<List<app.farhop.data.db.WaypointEntity>> = db.waypoints().observeRecent(System.currentTimeMillis() - 3L * 24 * 60 * 60 * 1000)
    suspend fun dropPin(w: app.farhop.protocol.Waypoint, toContactId: String?): Boolean = engine.sendWaypoint(w, toContactId = toContactId)
    /** One live-position ping to every friend now (the service repeats it while sharing is on). */
    /** One live-position ping now; [fixProvider] is the SOS controller's locator. */
    suspend fun shareLocationNow(fixProvider: suspend () -> app.farhop.sos.Locator.Fix? = { null }): Boolean {
        val fix = fixProvider() ?: return false
        return engine.sendWaypoint(app.farhop.protocol.Waypoint(fix.lat, fix.lon, fix.accuracyM, null, 0, System.currentTimeMillis()))
    }
    suspend fun setStarred(contactId: String, v: Boolean) = db.contacts().setStarred(contactId, v)

    fun channels(): Flow<List<app.farhop.data.db.ChannelEntity>> = db.channels().observeLive(System.currentTimeMillis())
    fun channel(id: String): Flow<app.farhop.data.db.ChannelEntity?> = db.channels().observe(id)
    fun channelMessages(id: String): Flow<List<Message>> = db.messages().observeChannel(id).map { list -> list.map { it.toMessage() } }
    suspend fun joinChannel(name: String, passphrase: String, lifetimeMs: Long): String? = engine.joinChannel(name, passphrase, lifetimeMs)
    suspend fun leaveChannel(id: String) = engine.leaveChannel(id)
    suspend fun sendToChannel(id: String, text: String): String? = engine.sendChannelText(id, text)

    /** Applies a scanned trip pack and returns a plain-English summary of what was configured. */
    suspend fun applyTripPack(p: app.farhop.protocol.TripPack): String = engine.applyTripPack(p)

    /** My groups with their members, for building a trip pack. */
    suspend fun groupsForPack(): List<app.farhop.protocol.TripPack.Group> = engine.groupsForPack()

    /** Clears the chat on this phone and hides it until something new arrives. */
    suspend fun deleteConversation(contactId: String) {
        engine.deleteConversationMedia(contactId)
        db.messages().deleteConversation(contactId)
        db.contacts().setArchived(contactId, System.currentTimeMillis())
    }

    /** Forgets the person entirely: keys, consent, chat, forward-secret chains. They can request again later. */
    suspend fun removeFriend(contactId: String) = engine.removeContact(contactId)

    /** Consent: send a friend request, or accept one. */
    suspend fun befriend(contactId: String): Boolean = engine.consent(contactId)
    suspend fun setStatus(text: String) = engine.setStatus(text)

    suspend fun createGroup(name: String, memberIds: List<String>): String? = engine.createGroup(name, memberIds)
    suspend fun addMembers(groupId: String, memberIds: List<String>): Boolean = engine.addMembers(groupId, memberIds)
    suspend fun joinGroup(groupId: String) = engine.joinGroup(groupId)
    suspend fun leaveGroup(groupId: String) = engine.leaveGroup(groupId)

    /**
     * Adds a contact from a scanned QR card and records *my* consent (scanning
     * someone's code is asking to be friends); a request goes out to them.
     * A card for an existing contact with a different signing key is refused.
     */
    sealed interface ImportResult {
        data class Added(val contactId: String, val mutual: Boolean) : ImportResult
        data class KeyMismatch(val contactId: String, val existingName: String) : ImportResult
        data object Invalid : ImportResult
        data object Self : ImportResult
    }

    suspend fun importCard(card: ContactCard, mySignPub: ByteArray): ImportResult {
        if (card.signPub.size != 32 || !Crypto.isUsableX25519(card.dhPub)) return ImportResult.Invalid
        if (card.kemHash != null && card.kemHash.size != 32) return ImportResult.Invalid
        if (card.signPub.contentEquals(mySignPub)) return ImportResult.Self
        val id = NodeId.of(card.signPub).toHex()
        val now = System.currentTimeMillis()
        val existing = db.contacts().get(id)
        val name = card.name.trim().take(32).ifEmpty { "Unnamed" }
        if (existing == null) {
            db.contacts().upsert(
                ContactEntity(
                    id, name, card.signPub, card.dhPub, verified = true, blocked = false, firstSeenAt = now, lastSeenAt = now,
                    hue = MeshEngine.hueOf(id), kemHash = card.kemHash, metVia = MetVia.QR,
                ),
            )
        } else {
            if (!existing.signPub.contentEquals(card.signPub)) return ImportResult.KeyMismatch(id, existing.name)
            val kemPub = if (card.kemHash == null || (existing.kemPub != null && Crypto.sha256(existing.kemPub).contentEquals(card.kemHash))) existing.kemPub else null
            db.contacts().upsert(existing.copy(dhPub = card.dhPub, verified = true, lastSeenAt = now, kemHash = card.kemHash ?: existing.kemHash, kemPub = kemPub))
        }
        engine.consent(id)
        val mutual = db.contacts().get(id)?.mutual == true
        return ImportResult.Added(id, mutual)
    }

    private fun MessageEntity.toMessage() = Message(
        id = id,
        contactId = contactId,
        outgoing = outgoing,
        body = storage.unwrap(bodyEnc)?.toString(Charsets.UTF_8) ?: "⚠ unreadable",
        createdAt = createdAt,
        state = state,
        deliveredAt = deliveredAt,
        groupId = groupId,
        deliveredCount = deliveredCount,
        kind = kind,
        mediaId = mediaId,
    )

    private fun MediaEntity.toUi() = MediaUi(
        id = id, mime = mime, width = width, height = height, durationMs = durationMs,
        complete = state == app.farhop.data.db.MediaState.COMPLETE, received = received, chunks = chunks,
        direct = direct, outgoing = outgoing, thumb = thumbEnc?.let { storage.unwrap(it) },
    )

    private fun ConversationRow.toConversation() = Conversation(
        id = nodeId,
        isGroup = false,
        name = name,
        handle = NodeId.handleOfHex(nodeId),
        verified = verified,
        blocked = blocked,
        active = consentMine && consentTheirs,
        pendingMine = consentTheirs && !consentMine,
        pendingTheirs = consentMine && !consentTheirs,
        status = status,
        hue = hue,
        lastSeenAt = lastSeenAt,
        preview = lastBodyEnc?.let { storage.unwrap(it)?.toString(Charsets.UTF_8) },
        lastOutgoing = lastOutgoing ?: false,
        lastState = lastState,
        lastAt = lastAt,
        unread = unread,
    )

    private fun GroupRow.toConversation() = Conversation(
        id = id,
        isGroup = true,
        name = name,
        handle = "$memberCount members",
        verified = false,
        blocked = false,
        active = joined,
        pendingMine = !joined,
        pendingTheirs = false,
        status = null,
        hue = hue,
        lastSeenAt = lastActivityAt,
        preview = lastBodyEnc?.let { storage.unwrap(it)?.toString(Charsets.UTF_8) },
        lastOutgoing = lastOutgoing ?: false,
        lastState = lastState,
        lastAt = lastAt,
        unread = unread,
    )
}
