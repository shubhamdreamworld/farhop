package app.farhop.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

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
    /** Opened by us (we were the destination). Kept briefly for dedup. */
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
    indices = [Index("state"), Index("dstId"), Index("expiresAt")],
)
data class BundleEntity(
    @PrimaryKey val id: String,
    val srcId: String,
    val dstId: String,
    val createdAt: Long,
    val expiresAt: Long,
    val hops: Int,
    val maxHops: Int,
    val kind: Int,
    /** Serialized [app.farhop.protocol.Bundle] as a CBOR Frame payload. */
    val bytes: ByteArray,
    val sizeBytes: Int,
    val state: Int,
    val origin: Int,
    val receivedFrom: String?,
    val receivedAt: Long,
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
