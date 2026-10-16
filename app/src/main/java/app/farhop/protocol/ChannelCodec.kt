package app.farhop.protocol

import app.farhop.identity.LocalIdentity
import app.farhop.identity.NodeId
import app.farhop.security.Crypto
import app.farhop.util.constantTimeEquals

/**
 * Ephemeral channels: a shared symmetric key derived from a name and a
 * passphrase, so a team can agree on "#basecamp / sunrise" at the trailhead
 * and every member can read what is said there.
 *
 *   key = HKDF(passphrase, salt = "farhop/channel/v1" ‖ lower(name), "farhop/channel/key")
 *   id  = SHA-256("farhop/channel/id" ‖ key)[0..16]        — what relays see as `dst`
 *   ct  = ChaCha20-Poly1305(key, nonce = eph[0..12], aad = CBOR(header), CBOR(payload))
 *   sig = Ed25519(sender, CBOR(header) ‖ eph ‖ ct)         — relays still verify the sender
 *
 * The universal distress channel uses a fixed, public passphrase so that any
 * Farhop phone, paired or not, can hear and relay an SOS.
 */
object ChannelCodec {
    private const val SALT = "farhop/channel/v1"
    const val ID_BYTES = NodeId.BYTES
    const val UNIVERSAL_SOS_NAME = "farhop-sos"
    const val UNIVERSAL_SOS_PASS = "universal-distress-v1"

    fun key(name: String, passphrase: String): ByteArray =
        Crypto.hkdf(passphrase.trim().toByteArray(), (SALT + name.trim().lowercase()).toByteArray(), "farhop/channel/key")

    fun id(key: ByteArray): ByteArray = Crypto.sha256("farhop/channel/id".toByteArray(), key).copyOf(ID_BYTES)

    val universalKey: ByteArray by lazy { key(UNIVERSAL_SOS_NAME, UNIVERSAL_SOS_PASS) }
    val universalId: ByteArray by lazy { id(universalKey) }

    fun seal(
        sender: LocalIdentity,
        channelKey: ByteArray,
        kind: Int,
        payload: Payload,
        ttlMillis: Long,
        maxHops: Int,
        copies: Int,
        now: Long = System.currentTimeMillis(),
    ): Bundle {
        val header = BundleHeader(
            id = Crypto.randomBytes(16), src = sender.nodeId, srcSign = sender.signPub, srcDh = sender.dhPub,
            dst = id(channelKey), created = now, expires = now + ttlMillis, kind = kind, maxHops = maxHops,
            mode = BundleMode.STATIC or BundleMode.CHANNEL,
        )
        val eph = Crypto.randomBytes(Crypto.KEY_BYTES) // first 12 bytes are the AEAD nonce; the rest is random filler
        val headerBytes = Wire.encodeHeader(header)
        val ct = Crypto.seal(channelKey, eph.copyOf(Crypto.NONCE_BYTES), headerBytes, Wire.encodePayload(payload))
        val sig = Crypto.sign(sender.signPriv, headerBytes + eph + ct)
        return Bundle(h = header, hops = 0, copies = copies.coerceIn(1, BundleCodec.MAX_COPIES), eph = eph, ct = ct, sig = sig)
    }

    fun isChannel(b: Bundle): Boolean = b.h.mode and BundleMode.CHANNEL != 0

    /** Null unless this bundle is on the channel with [channelKey] and opens cleanly; never throws. */
    fun open(b: Bundle, channelKey: ByteArray): Payload? {
        if (!isChannel(b)) return null
        if (!b.h.dst.constantTimeEquals(id(channelKey))) return null
        if (!BundleCodec.verifyForRelay(b, now = b.h.created.coerceAtLeast(0))) return null
        val plain = Crypto.open(channelKey, b.eph.copyOf(Crypto.NONCE_BYTES), Wire.encodeHeader(b.h), b.ct) ?: return null
        val payload = Wire.decodePayload(plain) ?: return null
        if (!payload.senderSignPub.constantTimeEquals(b.h.srcSign)) return null
        return payload
    }
}
