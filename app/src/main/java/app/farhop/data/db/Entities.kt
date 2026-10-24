package app.farhop.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

object MetVia {
    /** Met on a direct link (contact-matched or open introduction). */
    const val LINK = 0
    /** Scanned their QR card in person. */
    const val QR = 1
    /** First heard from them through a relayed message. */
    const val RELAY = 2
}

/**
 * A peer we know of. Nobody can message anyone until consent is *mutual*:
 * [consentMine] (I added / accepted them) and [consentTheirs] (they added /
 * accepted me). Scanning a code sets mine and sends them a request; accepting
 * a request sets mine and tells them; both scanning each other is instant.
 */
@Entity(tableName = "contacts")
data class ContactEntity(
    @PrimaryKey val nodeId: String,
    val name: String,
    val signPub: ByteArray,
    val dhPub: ByteArray,
    /** True once the user compared fingerprints / scanned the QR in person. */
    val verified: Boolean = false,
    val blocked: Boolean = false,
    val firstSeenAt: Long,
    val lastSeenAt: Long,
    /** Stable avatar hue derived from the node id (0..360). */
    val hue: Float,
    /** Set when a Hello/QR arrives with a different key for the same name. */
    val keyChangedAt: Long? = null,
    /** ML-KEM-768 public key once a Hello delivered it; enables hybrid PQ sealing. */
    val kemPub: ByteArray? = null,
    /** SHA-256 of the KEM key from a QR card, to check the Hello against. */
    val kemHash: ByteArray? = null,
    val consentMine: Boolean = false,
    val consentTheirs: Boolean = false,
    val metVia: Int = MetVia.LINK,
    /** Their last status line, if they shared one. */
    val status: String? = null,
    val statusAt: Long = 0,
    /** "Delete conversation": the chat stays hidden until a message newer than this arrives. */
    @androidx.room.ColumnInfo(defaultValue = "NULL") val archivedAt: Long? = null,
    /** Starred: voice notes from them auto-play (radio mode) and they are first in the SOS list. */
    @androidx.room.ColumnInfo(defaultValue = "0") val starred: Boolean = false,
) {
    val mutual: Boolean get() = consentMine && consentTheirs
}

object MessageState {
    const val QUEUED = 0
    const val SENT_TO_PEER = 1
    const val RELAYED = 2
    const val DELIVERED = 3
    const val EXPIRED = 4
    const val FAILED = 5
    const val RECEIVED = 6
}

@Entity(
    tableName = "messages",
    indices = [Index("contactId", "createdAt"), Index("groupId", "createdAt")],
)
data class MessageEntity(
    /** Equals the bundle id (hex) for 1:1 messages; a random id for group messages (see [GroupDeliveryEntity]). */
    @PrimaryKey val id: String,
    /** The other party for 1:1 messages; the *sender* for group messages. */
    val contactId: String,
    val outgoing: Boolean,
    /** Body encrypted at rest with the storage Keystore key. */
    val bodyEnc: ByteArray,
    val createdAt: Long,
    val state: Int,
    val kind: Int,
    val expiresAt: Long,
    val deliveredAt: Long? = null,
    /** Set for group messages. */
    val groupId: String? = null,
    /** Group messages: how many members have acknowledged. */
    val deliveredCount: Int = 0,
    /** Set for photo / video messages; the body is then a short label. */
    @androidx.room.ColumnInfo(defaultValue = "NULL") val mediaId: String? = null,
    /** Outgoing: hops the bundle had travelled when the recipient acknowledged it (three-state receipts). */
    @androidx.room.ColumnInfo(defaultValue = "NULL") val deliveredHops: Int? = null,
    /** Set for channel broadcasts (ephemeral channels); contactId is then the sender. */
    @androidx.room.ColumnInfo(defaultValue = "NULL") val channelId: String? = null,
)

object MediaState {
    /** Slices still arriving (or, for outgoing, not applicable). */
    const val PENDING = 0
    /** Reassembled, hash checked, stored encrypted. */
    const val COMPLETE = 1
}

/**
 * One photo or short video, sent or received. The bytes live encrypted in
 * the media directory under [id]; the row holds what the chat needs to draw
 * the bubble and track arrival.
 */
@Entity(tableName = "media", indices = [Index("messageId"), Index("contactId")])
data class MediaEntity(
    @PrimaryKey val id: String,
    val messageId: String,
    val contactId: String,
    val outgoing: Boolean,
    val mime: String,
    val width: Int,
    val height: Int,
    val durationMs: Int,
    val totalBytes: Int,
    val chunkBytes: Int,
    val chunks: Int,
    val sha256: ByteArray,
    /** Thumbnail, encrypted at rest with the vault field key. */
    val thumbEnc: ByteArray?,
    /** Videos: slices only cross a direct link to the recipient. */
    val direct: Boolean,
    val state: Int,
    val received: Int = 0,
    val createdAt: Long,
    /** Outgoing: the bundle ids of the META and every slice, so "delete for everyone" can stop them travelling. */
    val bundleIds: String = "",
)

/** A slice waiting for the rest of its file. Removed once the file is assembled. */
@Entity(tableName = "media_chunks", primaryKeys = ["mediaId", "idx"], indices = [Index("contactId")])
data class MediaChunkEntity(
    val mediaId: String,
    val idx: Int,
    val contactId: String,
    val data: ByteArray,
    val receivedAt: Long,
    /** Rateless repair symbol: the seed its coefficients come from. Null for a plain slice. */
    @androidx.room.ColumnInfo(defaultValue = "NULL") val seed: Int? = null,
)

/** One row of [BundleDao.reconcileRows]. */
data class ReconcileRow(val id: String, val state: Int, val expiresAt: Long)

object BundleState {
    /** Stored and eligible for forwarding. */
    const val HELD = 0
    /** Opened by us (we were the destination) or known delivered. Kept briefly for dedup / gossip. */
    const val DELIVERED = 1
    const val EXPIRED = 2
}

object BundleOrigin {
    const val LOCAL = 0
    const val RELAY = 1
}

/** The DTN store: every bundle we hold, ours or carried for others. */
@Entity(
    tableName = "bundles",
    indices = [Index("state"), Index("dstId"), Index("srcId"), Index("expiresAt")],
)
data class BundleEntity(
    @PrimaryKey val id: String,
    val srcId: String,
    val dstId: String,
    val createdAt: Long,
    val expiresAt: Long,
    val hops: Int,
    val maxHops: Int,
    /** Remaining spray copies we may hand to relays (binary Spray-and-Wait). */
    val copies: Int,
    val kind: Int,
    val mode: Int,
    /** Serialized [app.farhop.protocol.Bundle] as a CBOR Frame payload. */
    val bytes: ByteArray,
    val sizeBytes: Int,
    val state: Int,
    val origin: Int,
    val receivedFrom: String?,
    val receivedAt: Long,
    /** How many peers we handed this to; most-forwarded bundles are evicted first. */
    val forwardCount: Int = 0,
    /** Relay/delivery order: 0 SOS, 1 control, 2 text, 3 media (see [app.farhop.protocol.BundleKind.priority]). */
    @androidx.room.ColumnInfo(defaultValue = "2") val priority: Int = 2,
)

/** Which peers already hold which bundle, so we never offer one twice. */
@Entity(tableName = "handoffs", primaryKeys = ["bundleId", "peerId"])
data class HandoffEntity(
    val bundleId: String,
    val peerId: String,
    val at: Long,
    /** True when peerId is the bundle's destination. */
    val toDestination: Boolean,
)

@Entity(tableName = "encounters", indices = [Index("at")])
data class EncounterEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val peerId: String,
    val peerName: String,
    val at: Long,
    val bundlesSent: Int,
    val bundlesReceived: Int,
)

/**
 * A forward-secret key chain shared with one contact, rooted in an ephemeral
 * handshake on a direct link. [keyEnc] holds the chain key for [period]
 * (Keystore-wrapped); older periods are unrecoverable once advanced.
 */
@Entity(tableName = "chains", indices = [Index("contactId")])
data class SessionChainEntity(
    @PrimaryKey val chainId: String,
    val contactId: String,
    val keyEnc: ByteArray,
    val period: Long,
    val createdAt: Long,
    val lastUsedAt: Long,
    /**
     * When we learned the other phone really holds this chain (it sealed
     * something with it, or acknowledged something we sealed with it). Until
     * then we never seal with it: a handshake that completed on one side only
     * would otherwise make every message unopenable.
     */
    @androidx.room.ColumnInfo(defaultValue = "NULL") val confirmedAt: Long? = null,
)

/**
 * A small private group. Messages fan out as one sealed bundle per member, so
 * relays see N bundles and never a group key. [joined] is false while an
 * invite is waiting for this user's consent.
 */
@Entity(tableName = "groups")
data class GroupEntity(
    @PrimaryKey val id: String,
    val name: String,
    val creatorId: String,
    val createdAt: Long,
    val joined: Boolean,
    val hue: Float,
    val lastActivityAt: Long,
    /** Who invited us (node id), for the invite card. */
    val invitedBy: String? = null,
)

@Entity(tableName = "group_members", primaryKeys = ["groupId", "nodeId"], indices = [Index("groupId")])
data class GroupMemberEntity(
    val groupId: String,
    val nodeId: String,
    val name: String,
    val signPub: ByteArray,
    val dhPub: ByteArray,
    val kemHash: ByteArray? = null,
)

/** Maps each per-member bundle of a group message back to the message, for delivery counts. */
@Entity(tableName = "group_delivery", indices = [Index("messageId")])
data class GroupDeliveryEntity(
    @PrimaryKey val bundleId: String,
    val messageId: String,
    val memberId: String,
    val delivered: Boolean = false,
)

/**
 * An ephemeral channel: everyone who knows the name and passphrase can read
 * it. The key is derived on both sides (see ChannelCodec); it is stored
 * sealed at rest. [expiresAt] is the auto-destruction timer the creator chose.
 */
@Entity(tableName = "channels")
data class ChannelEntity(
    @PrimaryKey val id: String,
    val name: String,
    val keyEnc: ByteArray,
    val createdAt: Long,
    val expiresAt: Long,
    val hue: Float,
    /** Last message time, for ordering. */
    val lastActivityAt: Long,
)

/** The latest known position of a friend (or a pin they dropped), for the radar. */
@Entity(tableName = "waypoints", primaryKeys = ["contactId", "slot"], indices = [Index("at")])
data class WaypointEntity(
    val contactId: String,
    /** "live" for the rolling position, otherwise the pin's own id. */
    val slot: String,
    val lat: Double,
    val lon: Double,
    val accuracyM: Int?,
    val label: String?,
    val kind: Int,
    val at: Long,
    val groupId: String? = null,
)

/** A distress event we received (ours are in messages). Kept for the SOS screen's list. */
@Entity(tableName = "sos_events", indices = [Index("at")])
data class SosEventEntity(
    @PrimaryKey val id: String,
    /** Sender node id (hex); unknown strangers on the universal channel still have one. */
    val senderId: String,
    val senderName: String,
    val lat: Double?,
    val lon: Double?,
    val accuracyM: Int?,
    val battery: Int?,
    val note: String?,
    val at: Long,
    /** 0 = private (from a friend), 1 = universal flood. */
    val tier: Int,
    val cancelled: Boolean = false,
    val hops: Int = 0,
    /** When the sender's phone took the position fix (older than [at] when it had only a cached one). */
    @androidx.room.ColumnInfo(defaultValue = "NULL") val fixAt: Long? = null,
)
