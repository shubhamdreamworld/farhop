package app.farhop.data

import app.farhop.data.db.ContactEntity
import app.farhop.data.db.ConversationRow
import app.farhop.data.db.MeshDatabase
import app.farhop.data.db.MessageEntity
import app.farhop.data.db.MetVia
import app.farhop.identity.NodeId
import app.farhop.mesh.MeshEngine
import app.farhop.protocol.ContactCard
import app.farhop.security.KeystoreWrap
import app.farhop.util.toHex
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** A message with its body decrypted for display. */
data class Message(
    val id: String,
    val contactId: String,
    val outgoing: Boolean,
    val body: String,
    val createdAt: Long,
    val state: Int,
    val deliveredAt: Long?,
)

data class Conversation(
    val contactId: String,
    val name: String,
    val verified: Boolean,
    val blocked: Boolean,
    /** False = a message request from someone who introduced themselves. */
    val accepted: Boolean,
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
    private val storage: KeystoreWrap,
    private val engine: MeshEngine,
) {
    fun conversations(): Flow<List<Conversation>> =
        db.messages().observeConversations().map { rows -> rows.map { it.toConversation() } }

    fun conversation(contactId: String): Flow<List<Message>> =
        db.messages().observeConversation(contactId).map { list -> list.map { it.toMessage() } }

    fun contact(contactId: String): Flow<ContactEntity?> = db.contacts().observe(contactId)
    fun contacts(): Flow<List<ContactEntity>> = db.contacts().observeAll()
    fun unreadCount(): Flow<Int> = db.messages().observeUnreadCount()
    fun chainCount(contactId: String): Flow<Int> = db.chains().observeCountFor(contactId)

    suspend fun send(contactId: String, text: String): String? = engine.sendText(contactId, text)
    suspend fun protectionFor(contactId: String): Int = engine.protectionFor(contactId)
    suspend fun markRead(contactId: String) = db.messages().markRead(contactId)
    suspend fun setVerified(contactId: String, verified: Boolean) = db.contacts().setVerified(contactId, verified)
    suspend fun setBlocked(contactId: String, blocked: Boolean) = db.contacts().setBlocked(contactId, blocked)
    suspend fun accept(contactId: String) = db.contacts().setAccepted(contactId, true)
    suspend fun rename(contactId: String, name: String) = db.contacts().rename(contactId, name.trim().take(32))
    suspend fun deleteConversation(contactId: String) = db.messages().deleteConversation(contactId)

    /**
     * Adds or verifies a contact from a scanned QR card. A card for an existing
     * contact with a different signing key is *not* silently accepted: the
     * caller gets [ImportResult.KeyMismatch].
     */
    sealed interface ImportResult {
        data class Added(val contactId: String, val verified: Boolean) : ImportResult
        data class KeyMismatch(val contactId: String, val existingName: String) : ImportResult
        data object Invalid : ImportResult
        data object Self : ImportResult
    }

    suspend fun importCard(card: ContactCard, mySignPub: ByteArray): ImportResult {
        if (card.signPub.size != 32 || card.dhPub.size != 32) return ImportResult.Invalid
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
                    hue = MeshEngine.hueOf(id), kemHash = card.kemHash, accepted = true, metVia = MetVia.QR,
                ),
            )
            return ImportResult.Added(id, true)
        }
        if (!existing.signPub.contentEquals(card.signPub)) return ImportResult.KeyMismatch(id, existing.name)
        // The scanned hash is authoritative: drop a KEM key that does not match it.
        val kemPub = if (card.kemHash == null || (existing.kemPub != null && app.farhop.security.Crypto.sha256(existing.kemPub).contentEquals(card.kemHash))) existing.kemPub else null
        db.contacts().upsert(existing.copy(dhPub = card.dhPub, verified = true, accepted = true, lastSeenAt = now, kemHash = card.kemHash ?: existing.kemHash, kemPub = kemPub))
        return ImportResult.Added(id, true)
    }

    private fun MessageEntity.toMessage() = Message(
        id = id,
        contactId = contactId,
        outgoing = outgoing,
        body = storage.unwrap(bodyEnc)?.toString(Charsets.UTF_8) ?: "⚠ unreadable",
        createdAt = createdAt,
        state = state,
        deliveredAt = deliveredAt,
    )

    private fun ConversationRow.toConversation() = Conversation(
        contactId = nodeId,
        name = name,
        verified = verified,
        blocked = blocked,
        accepted = accepted,
        hue = hue,
        lastSeenAt = lastSeenAt,
        preview = lastBodyEnc?.let { storage.unwrap(it)?.toString(Charsets.UTF_8) },
        lastOutgoing = lastOutgoing ?: false,
        lastState = lastState,
        lastAt = lastAt,
        unread = unread,
    )
}
