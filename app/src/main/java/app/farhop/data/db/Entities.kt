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

/** A peer we have met (over a link, through a relay, or by scanning a QR). */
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
    /** False for people who introduced themselves and have not been accepted yet. */
    val accepted: Boolean = true,
    val metVia: Int = MetVia.LINK,
)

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
    indices = [Index("contactId", "createdAt")],
)
data class MessageEntity(
    /** Equals the bundle id (hex) so acks can be matched. */
    @PrimaryKey val id: String,
    val contactId: String,
    val outgoing: Boolean,
    /** Body encrypted at rest with the storage Keystore key. */
    val bodyEnc: ByteArray,
    val createdAt: Long,
    val state: Int,
    val kind: Int,
    val expiresAt: Long,
    val deliveredAt: Long? = null,
)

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
)
