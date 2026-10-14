package app.farhop.protocol

import app.farhop.identity.LocalIdentity
import app.farhop.identity.NodeId
import app.farhop.security.Crypto
import app.farhop.util.constantTimeEquals

/**
 * Seals and opens end-to-end encrypted bundles.
 *
 * Construction (documented in docs/protocol.md, section "Bundle sealing"):
 *   eph        = fresh X25519 key pair per bundle
 *   ss1        = X25519(eph.priv, dst.dhPub)          — fresh per message
 *   ss2        = X25519(sender.dhPriv, dst.dhPub)     — binds the sender's static key
 *   key        = HKDF-SHA256(ss1 || ss2, salt = bundle id, info = "farhop/bundle/v1")
 *   ct         = ChaCha20-Poly1305(key, nonce = 0^12, aad = CBOR(header), payload)
 *   sig        = Ed25519(sender.signPriv, CBOR(header) || eph.pub || ct)
 *
 * The nonce is constant because the key is unique per bundle (fresh ephemeral
 * key and a random 128-bit id in the salt). The signature lets the recipient
 * attribute the message; relays do not need to verify it.
 *
 * Limitation: this gives sender authentication and per-message keys but not
 * forward secrecy against loss of the recipient's long-term DH key. A Double
 * Ratchet session layer is the planned upgrade once offline ordering is solved.
 */
object BundleCodec {
    private const val INFO = "farhop/bundle/v1"
    private val ZERO_NONCE = ByteArray(Crypto.NONCE_BYTES)

    class Sealed(val bundle: Bundle, val bytes: ByteArray)

    fun seal(
        sender: LocalIdentity,
        dstSignPub: ByteArray,
        dstDhPub: ByteArray,
        kind: Int,
        payload: Payload,
        ttlMillis: Long,
        maxHops: Int,
        now: Long = System.currentTimeMillis(),
    ): Bundle {
        val header = BundleHeader(
            id = Crypto.randomBytes(16),
            src = sender.nodeId,
            srcDh = sender.dhPub,
            dst = NodeId.of(dstSignPub),
            created = now,
            expires = now + ttlMillis,
            kind = kind,
            maxHops = maxHops,
        )
        val eph = Crypto.generateDh()
        val key = deriveKey(
            ss1 = Crypto.dh(eph.priv, dstDhPub),
            ss2 = Crypto.dh(sender.dhPriv, dstDhPub),
            salt = header.id,
        )
        val headerBytes = Wire.encodeHeader(header)
        val ct = Crypto.seal(key, ZERO_NONCE, headerBytes, Wire.encodePayload(payload))
        val sig = Crypto.sign(sender.signPriv, headerBytes + eph.pub + ct)
        return Bundle(h = header, hops = 0, eph = eph.pub, ct = ct, sig = sig)
    }

    /**
     * Returns the payload if the bundle is addressed to [me], decrypts, and
     * carries a valid signature from the key named inside it. Null otherwise.
     */
    fun open(me: LocalIdentity, bundle: Bundle): Payload? {
        val h = bundle.h
        if (!h.dst.constantTimeEquals(me.nodeId)) return null
        if (bundle.eph.size != Crypto.KEY_BYTES || h.srcDh.size != Crypto.KEY_BYTES) return null
        val key = deriveKey(
            ss1 = Crypto.dh(me.dhPriv, bundle.eph),
            ss2 = Crypto.dh(me.dhPriv, h.srcDh),
            salt = h.id,
        )
        val headerBytes = Wire.encodeHeader(h)
        val plain = Crypto.open(key, ZERO_NONCE, headerBytes, bundle.ct) ?: return null
        val payload = Wire.decodePayload(plain) ?: return null
        // The sender's claimed signing key must hash to the header's src id…
        if (!NodeId.of(payload.senderSignPub).constantTimeEquals(h.src)) return null
        // …and must have signed this exact bundle.
        if (!Crypto.verify(payload.senderSignPub, headerBytes + bundle.eph + bundle.ct, bundle.sig)) return null
        return payload
    }

    /** Structural checks a relay can do without any keys. */
    fun isWellFormed(b: Bundle, now: Long = System.currentTimeMillis()): Boolean {
        val h = b.h
        return h.id.size == 16 &&
            h.src.size == NodeId.BYTES &&
            h.dst.size == NodeId.BYTES &&
            h.srcDh.size == Crypto.KEY_BYTES &&
            b.eph.size == Crypto.KEY_BYTES &&
            b.sig.size == Crypto.SIG_BYTES &&
            b.ct.size in Crypto.TAG_BYTES..Wire.MAX_BUNDLE_BYTES &&
            h.maxHops in 0..MAX_HOPS_CAP &&
            b.hops in 0..h.maxHops &&
            h.expires > now &&
            h.expires - h.created <= MAX_TTL_MILLIS &&
            h.created <= now + CLOCK_SKEW_MILLIS
    }

    private fun deriveKey(ss1: ByteArray, ss2: ByteArray, salt: ByteArray): ByteArray =
        Crypto.hkdf(ss1 + ss2, salt, INFO)

    const val MAX_HOPS_CAP = 16
    const val MAX_TTL_MILLIS = 14L * 24 * 60 * 60 * 1000
    const val CLOCK_SKEW_MILLIS = 6L * 60 * 60 * 1000
}
