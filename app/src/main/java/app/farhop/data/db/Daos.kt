package app.farhop.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface ContactDao {
    @Query("SELECT * FROM contacts WHERE nodeId = :id")
    suspend fun get(id: String): ContactEntity?

    @Query("SELECT * FROM contacts WHERE nodeId = :id")
    fun observe(id: String): Flow<ContactEntity?>

    @Query("SELECT * FROM contacts ORDER BY lastSeenAt DESC")
    fun observeAll(): Flow<List<ContactEntity>>

    @Query("SELECT * FROM contacts")
    suspend fun all(): List<ContactEntity>

    @Upsert
    suspend fun upsert(contact: ContactEntity)

    @Query("UPDATE contacts SET verified = :verified WHERE nodeId = :id")
    suspend fun setVerified(id: String, verified: Boolean)

    @Query("UPDATE contacts SET blocked = :blocked WHERE nodeId = :id")
    suspend fun setBlocked(id: String, blocked: Boolean)

    @Query("UPDATE contacts SET name = :name WHERE nodeId = :id")
    suspend fun rename(id: String, name: String)

    @Query("UPDATE contacts SET lastSeenAt = :at WHERE nodeId = :id")
    suspend fun touch(id: String, at: Long)

    @Query("DELETE FROM contacts WHERE nodeId = :id")
    suspend fun delete(id: String)
}

/** Last message per conversation, joined for the chat list. */
data class ConversationRow(
    val nodeId: String,
    val name: String,
    val verified: Boolean,
    val blocked: Boolean,
    val hue: Float,
    val lastSeenAt: Long,
    val lastMessageId: String?,
    val lastBodyEnc: ByteArray?,
    val lastOutgoing: Boolean?,
    val lastState: Int?,
    val lastAt: Long?,
    val unread: Int,
)

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE contactId = :contactId ORDER BY createdAt ASC")
    fun observeConversation(contactId: String): Flow<List<MessageEntity>>

    @Query(
        """
        SELECT c.nodeId, c.name, c.verified, c.blocked, c.hue, c.lastSeenAt,
               m.id AS lastMessageId, m.bodyEnc AS lastBodyEnc, m.outgoing AS lastOutgoing,
               m.state AS lastState, m.createdAt AS lastAt,
               (SELECT COUNT(*) FROM messages u WHERE u.contactId = c.nodeId AND u.outgoing = 0 AND u.state = 6) AS unread
        FROM contacts c
        LEFT JOIN messages m ON m.id = (
            SELECT id FROM messages WHERE contactId = c.nodeId ORDER BY createdAt DESC LIMIT 1
        )
        ORDER BY COALESCE(m.createdAt, c.lastSeenAt) DESC
        """
    )
    fun observeConversations(): Flow<List<ConversationRow>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(message: MessageEntity): Long

    @Query("SELECT * FROM messages WHERE id = :id")
    suspend fun get(id: String): MessageEntity?

    @Query("UPDATE messages SET state = :state WHERE id = :id AND state < :state")
    suspend fun advanceState(id: String, state: Int)

    @Query("UPDATE messages SET state = :state, deliveredAt = :at WHERE id = :id")
    suspend fun setDelivered(id: String, state: Int, at: Long)

    @Query("UPDATE messages SET state = 4 WHERE outgoing = 1 AND state IN (0,1,2) AND expiresAt < :now")
    suspend fun expireOutgoing(now: Long): Int

    @Query("UPDATE messages SET state = 3 WHERE contactId = :contactId AND outgoing = 0 AND state = 6")
    suspend fun markRead(contactId: String)

    @Query("SELECT COUNT(*) FROM messages WHERE outgoing = 0 AND state = 6")
    fun observeUnreadCount(): Flow<Int>

    @Query("DELETE FROM messages WHERE contactId = :contactId")
    suspend fun deleteConversation(contactId: String)
}

@Dao
interface BundleDao {
    @Query("SELECT EXISTS(SELECT 1 FROM bundles WHERE id = :id)")
    suspend fun exists(id: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(bundle: BundleEntity): Long

    @Query("SELECT * FROM bundles WHERE id = :id")
    suspend fun get(id: String): BundleEntity?

    /** Bundles addressed to [peerId] that this peer has not yet received. */
    @Query(
        """
        SELECT * FROM bundles b WHERE b.state = 0 AND b.dstId = :peerId AND b.expiresAt > :now
          AND NOT EXISTS (SELECT 1 FROM handoffs h WHERE h.bundleId = b.id AND h.peerId = :peerId)
        ORDER BY b.createdAt ASC LIMIT :limit
        """
    )
    suspend fun forDestination(peerId: String, now: Long, limit: Int): List<BundleEntity>

    /** Bundles we could hand to a relay: not theirs, not from them, hops remaining, not already given. */
    @Query(
        """
        SELECT * FROM bundles b WHERE b.state = 0 AND b.dstId != :peerId AND b.srcId != :peerId
          AND b.expiresAt > :now AND b.hops < b.maxHops
          AND (b.receivedFrom IS NULL OR b.receivedFrom != :peerId)
          AND NOT EXISTS (SELECT 1 FROM handoffs h WHERE h.bundleId = b.id AND h.peerId = :peerId)
        ORDER BY b.kind ASC, b.createdAt ASC LIMIT :limit
        """
    )
    suspend fun forRelay(peerId: String, now: Long, limit: Int): List<BundleEntity>

    @Query("UPDATE bundles SET state = :state WHERE id = :id")
    suspend fun setState(id: String, state: Int)

    @Query("UPDATE bundles SET state = 2 WHERE state = 0 AND expiresAt < :now")
    suspend fun expire(now: Long): Int

    @Query("DELETE FROM bundles WHERE state != 0 AND receivedAt < :olderThan")
    suspend fun purgeSettled(olderThan: Long): Int

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM bundles WHERE state = 0")
    suspend fun heldBytes(): Long

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM bundles WHERE state = 0 AND receivedFrom = :peerId")
    suspend fun heldBytesFrom(peerId: String): Long

    @Query("SELECT COUNT(*) FROM bundles WHERE state = 0 AND origin = 1")
    fun observeCarriedCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM bundles WHERE state = 0 AND origin = 0")
    fun observeOwnQueuedCount(): Flow<Int>

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM bundles WHERE state = 0")
    fun observeHeldBytes(): Flow<Long>

    /** Oldest relayed bundles first: eviction order when over quota. */
    @Query("SELECT * FROM bundles WHERE state = 0 AND origin = 1 ORDER BY receivedAt ASC LIMIT :limit")
    suspend fun oldestCarried(limit: Int): List<BundleEntity>

    @Query("DELETE FROM bundles WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface HandoffDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(handoff: HandoffEntity)

    @Query("SELECT COUNT(*) FROM handoffs WHERE bundleId = :bundleId")
    suspend fun countFor(bundleId: String): Int
}

@Dao
interface EncounterDao {
    @Insert
    suspend fun insert(encounter: EncounterEntity)

    @Query("SELECT * FROM encounters ORDER BY at DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<EncounterEntity>>

    @Query("DELETE FROM encounters WHERE at < :olderThan")
    suspend fun purge(olderThan: Long): Int
}
