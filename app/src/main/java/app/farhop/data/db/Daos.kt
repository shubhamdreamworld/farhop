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

    @Query("SELECT * FROM contacts WHERE consentMine = 1 AND consentTheirs = 1 AND blocked = 0 ORDER BY name COLLATE NOCASE ASC")
    fun observeFriends(): Flow<List<ContactEntity>>

    @Query("SELECT * FROM contacts WHERE consentMine = 1 AND consentTheirs = 1 AND blocked = 0")
    suspend fun friends(): List<ContactEntity>

    @Query("SELECT * FROM contacts")
    suspend fun all(): List<ContactEntity>

    @Query("SELECT * FROM contacts WHERE blocked = 0")
    suspend fun allUnblocked(): List<ContactEntity>

    @Query("SELECT nodeId FROM contacts WHERE verified = 1 OR (consentMine = 1 AND consentTheirs = 1)")
    suspend fun trustedIds(): List<String>

    @Upsert
    suspend fun upsert(contact: ContactEntity)

    @Query("UPDATE contacts SET verified = :verified WHERE nodeId = :id")
    suspend fun setVerified(id: String, verified: Boolean)

    @Query("UPDATE contacts SET blocked = :blocked WHERE nodeId = :id")
    suspend fun setBlocked(id: String, blocked: Boolean)

    @Query("UPDATE contacts SET consentMine = 1 WHERE nodeId = :id")
    suspend fun setConsentMine(id: String)

    @Query("UPDATE contacts SET consentTheirs = 1 WHERE nodeId = :id")
    suspend fun setConsentTheirs(id: String)

    @Query("UPDATE contacts SET status = :status, statusAt = :at WHERE nodeId = :id AND statusAt < :at")
    suspend fun setStatus(id: String, status: String?, at: Long)

    @Query("UPDATE contacts SET name = :name WHERE nodeId = :id")
    suspend fun rename(id: String, name: String)

    @Query("UPDATE contacts SET lastSeenAt = :at WHERE nodeId = :id")
    suspend fun touch(id: String, at: Long)

    @Query("UPDATE contacts SET archivedAt = :at WHERE nodeId = :id")
    suspend fun setArchived(id: String, at: Long?)

    @Query("UPDATE contacts SET starred = :v WHERE nodeId = :id")
    suspend fun setStarred(id: String, v: Boolean)

    @Query("DELETE FROM contacts WHERE nodeId = :id")
    suspend fun delete(id: String)
}

/** Last message per conversation, joined for the chat list. */
data class ConversationRow(
    val nodeId: String,
    val name: String,
    val verified: Boolean,
    val blocked: Boolean,
    val consentMine: Boolean,
    val consentTheirs: Boolean,
    val status: String?,
    val hue: Float,
    val lastSeenAt: Long,
    val lastMessageId: String?,
    val lastBodyEnc: ByteArray?,
    val lastOutgoing: Boolean?,
    val lastState: Int?,
    val lastAt: Long?,
    val unread: Int,
)

/** Last message per group, for the chat list. */
data class GroupRow(
    val id: String,
    val name: String,
    val hue: Float,
    val joined: Boolean,
    val invitedBy: String?,
    val lastActivityAt: Long,
    val memberCount: Int,
    val lastBodyEnc: ByteArray?,
    val lastSenderId: String?,
    val lastOutgoing: Boolean?,
    val lastState: Int?,
    val lastAt: Long?,
    val unread: Int,
)

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE contactId = :contactId AND groupId IS NULL ORDER BY createdAt ASC")
    fun observeConversation(contactId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE groupId = :groupId ORDER BY createdAt ASC")
    fun observeGroup(groupId: String): Flow<List<MessageEntity>>

    @Query(
        """
        SELECT c.nodeId, c.name, c.verified, c.blocked, c.consentMine, c.consentTheirs, c.status, c.hue, c.lastSeenAt,
               m.id AS lastMessageId, m.bodyEnc AS lastBodyEnc, m.outgoing AS lastOutgoing,
               m.state AS lastState, m.createdAt AS lastAt,
               (SELECT COUNT(*) FROM messages u WHERE u.contactId = c.nodeId AND u.groupId IS NULL AND u.outgoing = 0 AND u.state = 6) AS unread
        FROM contacts c
        LEFT JOIN messages m ON m.id = (
            SELECT id FROM messages WHERE contactId = c.nodeId AND groupId IS NULL ORDER BY createdAt DESC LIMIT 1
        )
        WHERE (c.consentMine = 1 OR c.consentTheirs = 1) AND c.blocked = 0
          AND (c.archivedAt IS NULL OR (m.createdAt IS NOT NULL AND m.createdAt > c.archivedAt))
        ORDER BY COALESCE(m.createdAt, c.lastSeenAt) DESC
        """
    )
    fun observeConversations(): Flow<List<ConversationRow>>

    @Query(
        """
        SELECT g.id, g.name, g.hue, g.joined, g.invitedBy, g.lastActivityAt,
               (SELECT COUNT(*) FROM group_members gm WHERE gm.groupId = g.id) AS memberCount,
               m.bodyEnc AS lastBodyEnc, m.contactId AS lastSenderId, m.outgoing AS lastOutgoing,
               m.state AS lastState, m.createdAt AS lastAt,
               (SELECT COUNT(*) FROM messages u WHERE u.groupId = g.id AND u.outgoing = 0 AND u.state = 6) AS unread
        FROM groups g
        LEFT JOIN messages m ON m.id = (
            SELECT id FROM messages WHERE groupId = g.id ORDER BY createdAt DESC LIMIT 1
        )
        ORDER BY COALESCE(m.createdAt, g.lastActivityAt) DESC
        """
    )
    fun observeGroupRows(): Flow<List<GroupRow>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(message: MessageEntity): Long

    @Query("SELECT * FROM messages WHERE id = :id")
    suspend fun get(id: String): MessageEntity?

    @Query("UPDATE messages SET state = :state WHERE id = :id AND state < :state")
    suspend fun advanceState(id: String, state: Int)

    @Query("UPDATE messages SET state = :state, deliveredAt = :at WHERE id = :id")
    suspend fun setDelivered(id: String, state: Int, at: Long)

    @Query("UPDATE messages SET deliveredHops = :hops WHERE id = :id")
    suspend fun setDeliveredHops(id: String, hops: Int)

    @Query("SELECT * FROM messages WHERE channelId = :channelId ORDER BY createdAt ASC")
    fun observeChannel(channelId: String): Flow<List<MessageEntity>>

    @Query("DELETE FROM messages WHERE channelId = :channelId")
    suspend fun deleteChannelMessages(channelId: String)

    @Query("DELETE FROM messages WHERE channelId IS NOT NULL AND expiresAt < :now")
    suspend fun expireChannelMessages(now: Long): Int

    @Query("UPDATE messages SET deliveredCount = deliveredCount + 1 WHERE id = :id")
    suspend fun bumpDelivered(id: String)

    @Query("UPDATE messages SET state = 4 WHERE outgoing = 1 AND state IN (0,1,2) AND expiresAt < :now")
    suspend fun expireOutgoing(now: Long): Int

    @Query("UPDATE messages SET state = 3 WHERE contactId = :contactId AND groupId IS NULL AND outgoing = 0 AND state = 6")
    suspend fun markRead(contactId: String)

    @Query("UPDATE messages SET state = 3 WHERE groupId = :groupId AND outgoing = 0 AND state = 6")
    suspend fun markGroupRead(groupId: String)

    @Query(
        """
        SELECT (SELECT COUNT(*) FROM messages m JOIN contacts c ON c.nodeId = m.contactId
                WHERE m.groupId IS NULL AND m.outgoing = 0 AND m.state = 6 AND c.consentMine = 1 AND c.consentTheirs = 1)
             + (SELECT COUNT(*) FROM messages m JOIN groups g ON g.id = m.groupId WHERE m.outgoing = 0 AND m.state = 6 AND g.joined = 1)
        """
    )
    fun observeUnreadCount(): Flow<Int>

    @Query("DELETE FROM messages WHERE contactId = :contactId AND groupId IS NULL")
    suspend fun deleteConversation(contactId: String)

    @Query("DELETE FROM messages WHERE groupId = :groupId")
    suspend fun deleteGroupMessages(groupId: String)

    @Query("DELETE FROM messages WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface MediaDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(m: MediaEntity)

    @Query("SELECT * FROM media WHERE id = :id")
    suspend fun get(id: String): MediaEntity?

    @Query("SELECT * FROM media WHERE messageId = :messageId")
    suspend fun forMessage(messageId: String): MediaEntity?

    @Query("SELECT * FROM media WHERE contactId = :contactId")
    fun observeForContact(contactId: String): Flow<List<MediaEntity>>

    @Query("SELECT id FROM media WHERE contactId = :contactId")
    suspend fun idsForContact(contactId: String): List<String>

    @Query("UPDATE media SET state = :state WHERE id = :id")
    suspend fun setState(id: String, state: Int)

    @Query("UPDATE media SET received = (SELECT COUNT(*) FROM media_chunks c WHERE c.mediaId = :id) WHERE id = :id")
    suspend fun refreshReceived(id: String)

    @Query("DELETE FROM media WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT id FROM media WHERE state = 0 AND outgoing = 0 AND createdAt < :olderThan")
    suspend fun stalePending(olderThan: Long): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertChunk(c: MediaChunkEntity): Long

    @Query("SELECT COUNT(*) FROM media_chunks WHERE mediaId = :mediaId")
    suspend fun chunkCount(mediaId: String): Int

    @Query("SELECT * FROM media_chunks WHERE mediaId = :mediaId ORDER BY idx ASC")
    suspend fun chunks(mediaId: String): List<MediaChunkEntity>

    @Query("DELETE FROM media_chunks WHERE mediaId = :mediaId")
    suspend fun deleteChunks(mediaId: String)

    /** Slices from [contactId] whose META has not arrived yet; capped so a friend's phone cannot fill ours by accident. */
    @Query("SELECT COUNT(*) FROM media_chunks c WHERE c.contactId = :contactId AND NOT EXISTS (SELECT 1 FROM media m WHERE m.id = c.mediaId)")
    suspend fun orphanCountFrom(contactId: String): Int

    @Query("DELETE FROM media_chunks WHERE receivedAt < :olderThan AND NOT EXISTS (SELECT 1 FROM media m WHERE m.id = media_chunks.mediaId)")
    suspend fun purgeOrphans(olderThan: Long): Int
}

@Dao
interface BundleDao {
    @Query("SELECT EXISTS(SELECT 1 FROM bundles WHERE id = :id)")
    suspend fun exists(id: String): Boolean

    @Query("DELETE FROM bundles WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(bundle: BundleEntity): Long

    @Query("SELECT * FROM bundles WHERE id = :id")
    suspend fun get(id: String): BundleEntity?

    /** Bundles addressed to [peerId] that this peer has not yet received. */
    @Query(
        """
        SELECT * FROM bundles b WHERE b.state = 0 AND b.dstId = :peerId AND b.expiresAt > :now
          AND NOT EXISTS (SELECT 1 FROM handoffs h WHERE h.bundleId = b.id AND h.peerId = :peerId)
        ORDER BY b.priority ASC, b.createdAt ASC LIMIT :limit
        """
    )
    suspend fun forDestination(peerId: String, now: Long, limit: Int): List<BundleEntity>

    /** Same, skipping bundles already handed to the radio on the current link (not yet confirmed). */
    @Query(
        """
        SELECT * FROM bundles b WHERE b.state = 0 AND b.dstId = :peerId AND b.expiresAt > :now
          AND b.id NOT IN (:excluded)
          AND NOT EXISTS (SELECT 1 FROM handoffs h WHERE h.bundleId = b.id AND h.peerId = :peerId)
        ORDER BY b.priority ASC, b.createdAt ASC LIMIT :limit
        """
    )
    suspend fun forDestinationExcluding(peerId: String, now: Long, excluded: List<String>, limit: Int): List<BundleEntity>

    /**
     * Bundles we could hand to a relay: not theirs, not from them, spray copies
     * left, hops remaining, not already given. Smallest and soonest-to-expire first.
     */
    @Query(
        """
        SELECT * FROM bundles b WHERE b.state = 0 AND b.dstId != :peerId AND b.srcId != :peerId
          AND b.expiresAt > :now AND b.hops < b.maxHops AND b.copies > 1
          AND (b.receivedFrom IS NULL OR b.receivedFrom != :peerId)
          AND NOT EXISTS (SELECT 1 FROM handoffs h WHERE h.bundleId = b.id AND h.peerId = :peerId)
        ORDER BY b.priority ASC, b.sizeBytes ASC, b.expiresAt ASC LIMIT :limit
        """
    )
    suspend fun forRelay(peerId: String, now: Long, limit: Int): List<BundleEntity>

    /** The same eligibility, restricted to ids the peer's sketch says it lacks. */
    @Query(
        """
        SELECT * FROM bundles b WHERE b.state = 0 AND b.id IN (:ids) AND b.dstId != :peerId AND b.srcId != :peerId
          AND b.expiresAt > :now AND b.hops < b.maxHops AND b.copies > 1
          AND (b.receivedFrom IS NULL OR b.receivedFrom != :peerId)
          AND NOT EXISTS (SELECT 1 FROM handoffs h WHERE h.bundleId = b.id AND h.peerId = :peerId)
        ORDER BY b.priority ASC, b.sizeBytes ASC, b.expiresAt ASC LIMIT :limit
        """
    )
    suspend fun forRelayIn(peerId: String, now: Long, ids: List<String>, limit: Int): List<BundleEntity>

    @Query("SELECT id FROM bundles WHERE state = 0")
    suspend fun heldIds(): List<String>

    @Query("SELECT id FROM bundles WHERE state = 0 AND receivedAt >= :since")
    suspend fun heldIdsSince(since: Long): List<String>

    @Query("SELECT id FROM bundles WHERE state = 1")
    suspend fun deliveredIds(): List<String>

    /** What a SUMMARY describes: held and delivered bundles with their expiry (see [app.farhop.protocol.Reconcile]). */
    @Query("SELECT id, state, expiresAt FROM bundles WHERE state IN (0, 1)")
    suspend fun reconcileRows(): List<ReconcileRow>

    @Query("SELECT * FROM bundles WHERE state = 0 AND origin = 1")
    suspend fun carried(): List<BundleEntity>

    @Query("UPDATE bundles SET copies = :copies, bytes = :bytes, forwardCount = forwardCount + 1 WHERE id = :id")
    suspend fun afterHandoff(id: String, copies: Int, bytes: ByteArray)

    @Query("UPDATE bundles SET forwardCount = forwardCount + 1 WHERE id = :id")
    suspend fun bumpForward(id: String)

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

    @Query("SELECT COUNT(*) FROM bundles WHERE state = 0 AND origin = 1 AND srcId = :srcId")
    suspend fun carriedCountFromSource(srcId: String): Int

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM bundles WHERE state = 0 AND origin = 1 AND srcId NOT IN (:trusted)")
    suspend fun carriedBytesFromUntrusted(trusted: List<String>): Long

    @Query("SELECT COUNT(*) FROM bundles WHERE state = 0 AND origin = 1")
    fun observeCarriedCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM bundles WHERE state = 0 AND origin = 0")
    fun observeOwnQueuedCount(): Flow<Int>

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM bundles WHERE state = 0")
    fun observeHeldBytes(): Flow<Long>

    /**
     * Eviction order for carried bundles when over quota: untrusted sources
     * first, then most-forwarded (others already have copies), then shortest
     * remaining lifetime, then oldest.
     */
    @Query(
        """
        SELECT * FROM bundles WHERE state = 0 AND origin = 1
        ORDER BY (CASE WHEN srcId IN (:trusted) THEN 1 ELSE 0 END) ASC, priority DESC, forwardCount DESC, expiresAt ASC, receivedAt ASC LIMIT :limit
        """
    )
    suspend fun evictionCandidates(trusted: List<String>, limit: Int): List<BundleEntity>

    @Query("DELETE FROM bundles WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface HandoffDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(handoff: HandoffEntity)

    @Query("SELECT COUNT(*) FROM handoffs WHERE bundleId = :bundleId")
    suspend fun countFor(bundleId: String): Int

    /** How many anonymous (relay-only) peers already took a copy; capped so reconnecting strangers cannot drain the spray budget. */
    @Query("SELECT COUNT(*) FROM handoffs WHERE bundleId = :bundleId AND peerId LIKE 'anon:%'")
    suspend fun anonymousCountFor(bundleId: String): Int

    @Query("DELETE FROM handoffs WHERE at < :olderThan")
    suspend fun purge(olderThan: Long): Int

    /**
     * Hand-offs to [peerId] itself, made on a link that has since dropped, for bundles still
     * waiting for its receipt. The radio said "sent", but nothing proves the peer took them (a
     * half-finished handshake on its side discards them), so they must be offered again.
     */
    @Query("DELETE FROM handoffs WHERE peerId = :peerId AND toDestination = 1 AND at >= :since AND bundleId IN (SELECT id FROM bundles WHERE state = 0)")
    suspend fun forgetUnconfirmed(peerId: String, since: Long): Int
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

@Dao
interface ChainDao {
    @Query("SELECT * FROM chains WHERE chainId = :chainId")
    suspend fun get(chainId: String): SessionChainEntity?

    /** Newest chain for a contact. */
    @Query("SELECT * FROM chains WHERE contactId = :contactId ORDER BY createdAt DESC LIMIT 1")
    suspend fun latestFor(contactId: String): SessionChainEntity?

    /** Newest chain the other side has proven to hold: the one we seal with. */
    @Query("SELECT * FROM chains WHERE contactId = :contactId AND confirmedAt IS NOT NULL ORDER BY createdAt DESC LIMIT 1")
    suspend fun latestConfirmedFor(contactId: String): SessionChainEntity?

    @Query("UPDATE chains SET confirmedAt = :at WHERE chainId = :chainId AND confirmedAt IS NULL")
    suspend fun confirm(chainId: String, at: Long)

    @Query("SELECT * FROM chains")
    suspend fun all(): List<SessionChainEntity>

    @Upsert
    suspend fun upsert(chain: SessionChainEntity)

    @Query("DELETE FROM chains WHERE chainId = :chainId")
    suspend fun delete(chainId: String)

    @Query("DELETE FROM chains WHERE contactId = :contactId")
    suspend fun deleteFor(contactId: String)

    @Query("SELECT COUNT(*) FROM chains WHERE contactId = :contactId")
    fun observeCountFor(contactId: String): Flow<Int>
}

@Dao
interface GroupDao {
    @Query("SELECT * FROM groups WHERE id = :id")
    suspend fun get(id: String): GroupEntity?

    @Query("SELECT * FROM groups ORDER BY lastActivityAt DESC")
    suspend fun all(): List<GroupEntity>

    @Query("SELECT * FROM groups WHERE id = :id")
    fun observe(id: String): Flow<GroupEntity?>

    @Query("SELECT * FROM groups ORDER BY lastActivityAt DESC")
    fun observeAll(): Flow<List<GroupEntity>>

    @Upsert
    suspend fun upsert(group: GroupEntity)

    @Query("UPDATE groups SET joined = :joined WHERE id = :id")
    suspend fun setJoined(id: String, joined: Boolean)

    @Query("UPDATE groups SET lastActivityAt = :at WHERE id = :id AND lastActivityAt < :at")
    suspend fun touch(id: String, at: Long)

    @Query("DELETE FROM groups WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM group_members WHERE groupId = :groupId ORDER BY name COLLATE NOCASE ASC")
    suspend fun members(groupId: String): List<GroupMemberEntity>

    @Query("SELECT * FROM group_members WHERE groupId = :groupId ORDER BY name COLLATE NOCASE ASC")
    fun observeMembers(groupId: String): Flow<List<GroupMemberEntity>>

    @Query("SELECT EXISTS(SELECT 1 FROM group_members WHERE groupId = :groupId AND nodeId = :nodeId)")
    suspend fun isMember(groupId: String, nodeId: String): Boolean

    @Upsert
    suspend fun upsertMember(member: GroupMemberEntity)

    @Query("DELETE FROM group_members WHERE groupId = :groupId AND nodeId = :nodeId")
    suspend fun removeMember(groupId: String, nodeId: String)

    @Query("DELETE FROM group_members WHERE groupId = :groupId")
    suspend fun clearMembers(groupId: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDelivery(d: GroupDeliveryEntity)

    @Query("SELECT * FROM group_delivery WHERE bundleId = :bundleId")
    suspend fun delivery(bundleId: String): GroupDeliveryEntity?

    @Query("UPDATE group_delivery SET delivered = 1 WHERE bundleId = :bundleId AND delivered = 0")
    suspend fun markDelivered(bundleId: String): Int

    @Query("SELECT COUNT(*) FROM group_delivery WHERE messageId = :messageId")
    suspend fun deliveryTargets(messageId: String): Int

    @Query("SELECT COUNT(*) FROM group_delivery WHERE messageId = :messageId AND delivered = 1")
    suspend fun deliveredCount(messageId: String): Int
}

@Dao
interface ChannelDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(c: ChannelEntity)

    @Query("SELECT * FROM channels WHERE id = :id")
    suspend fun get(id: String): ChannelEntity?

    @Query("SELECT * FROM channels WHERE expiresAt > :now ORDER BY lastActivityAt DESC")
    suspend fun live(now: Long): List<ChannelEntity>

    @Query("SELECT * FROM channels WHERE expiresAt > :now ORDER BY lastActivityAt DESC")
    fun observeLive(now: Long): Flow<List<ChannelEntity>>

    @Query("SELECT * FROM channels WHERE id = :id")
    fun observe(id: String): Flow<ChannelEntity?>

    @Query("UPDATE channels SET lastActivityAt = :at WHERE id = :id")
    suspend fun touch(id: String, at: Long)

    @Query("DELETE FROM channels WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT id FROM channels WHERE expiresAt <= :now")
    suspend fun expiredIds(now: Long): List<String>
}

@Dao
interface WaypointDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(w: WaypointEntity)

    @Query("SELECT * FROM waypoints WHERE at > :since ORDER BY at DESC")
    fun observeRecent(since: Long): Flow<List<WaypointEntity>>

    @Query("DELETE FROM waypoints WHERE at < :olderThan")
    suspend fun purge(olderThan: Long): Int

    @Query("DELETE FROM waypoints WHERE contactId = :contactId")
    suspend fun deleteFor(contactId: String)
}

@Dao
interface SosDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(e: SosEventEntity)

    @Query("SELECT * FROM sos_events WHERE at > :since ORDER BY at DESC")
    fun observeRecent(since: Long): Flow<List<SosEventEntity>>

    @Query("UPDATE sos_events SET cancelled = 1 WHERE senderId = :senderId")
    suspend fun cancelFrom(senderId: String)

    @Query("DELETE FROM sos_events WHERE at < :olderThan")
    suspend fun purge(olderThan: Long): Int
}
