package app.farhop.protocol

import app.farhop.identity.LocalIdentity
import app.farhop.identity.NodeId
import app.farhop.security.Crypto
import app.farhop.util.constantTimeEquals

/**
 * Seals and opens end-to-end encrypted bundles (wire v2).
 *
 *   eph     = fresh X25519 key pair per bundle
 *   ss1     = X25519(eph.priv, dst.dhPub)             fresh per message
 *   ss2     = X25519(sender.dhPriv, dst.dhPub)        binds the sender's static key
 *   K_p     = per-contact chain key for period p       [RATCHET] forward secrecy
 *   ss_pq   = ML-KEM-768 decaps(dst.kemPriv, h.kem)    [PQ] post-quantum
 *   key     = HKDF-SHA256(ss1 ‖ ss2 ‖ [K_p] ‖ [ss_pq], salt = id, info = "farhop/bundle/v2" ‖ mode)
 *   ct      = ChaCha20-Poly1305(key, nonce = 0^12, aad = CBOR(header), CBOR(payload + pad))
 *   sig     = Ed25519(sender.signPriv, CBOR(header) ‖ eph.pub ‖ ct)
 *
 * The nonce is constant because the key is unique per bundle (fresh ephemeral
 * key and a random 128-bit id in the salt). `hops` and `copies` are the only
 * mutable fields and sit outside the signature. The header carries the sender's
 * signing key so every relay verifies the signature and `src` *before* storing
 * anything: a forged source cannot claim a trusted budget, and a garbage
 * bundle cannot squat a real bundle's id.
 */
object BundleCodec {
    private const val INFO = "farhop/bundle/v2"
    private val ZERO_NONCE = ByteArray(Crypto.NONCE_BYTES)

    /** Extra secrets the caller resolved for the recipient. */
    class Extras(
        val chainId: ByteArray? = null,
        val chainKey: ByteArray? = null,
        val period: Long = 0,
        val kemPub: ByteArray? = null,
    )

    /** Null when the recipient's X25519 key is unusable (small-order point). */
    fun seal(
        sender: LocalIdentity,
        dstSignPub: ByteArray,
        dstDhPub: ByteArray,
        kind: Int,
        payload: Payload,
        ttlMillis: Long,
        maxHops: Int,
        copies: Int,
        extras: Extras = Extras(),
        now: Long = System.currentTimeMillis(),
    ): Bundle? {
        var mode = BundleMode.STATIC
        var kemCt: ByteArray? = null
        var ssPq: ByteArray? = null
        if (extras.kemPub != null) {
            Crypto.Kem.encapsulate(extras.kemPub)?.let { mode = mode or BundleMode.PQ; kemCt = it.ciphertext; ssPq = it.secret }
        }
        val useChain = extras.chainId != null && extras.chainKey != null
        if (useChain) mode = mode or BundleMode.RATCHET

        val header = BundleHeader(
            id = Crypto.randomBytes(16),
            src = sender.nodeId,
            srcSign = sender.signPub,
            srcDh = sender.dhPub,
            dst = NodeId.of(dstSignPub),
            created = now,
            expires = now + ttlMillis,
            kind = kind,
            maxHops = maxHops,
            mode = mode,
            chain = if (useChain) extras.chainId else null,
            period = if (useChain) extras.period else 0,
            kem = kemCt,
        )
        val eph = Crypto.generateDh()
        val ss1 = Crypto.dh(eph.priv, dstDhPub) ?: return null
        val ss2 = Crypto.dh(sender.dhPriv, dstDhPub) ?: return null
        val key = deriveKey(ss1, ss2, if (useChain) extras.chainKey else null, ssPq, header.id, mode)
        val headerBytes = Wire.encodeHeader(header)
        val ct = Crypto.seal(key, ZERO_NONCE, headerBytes, Wire.encodePayload(padded(payload)))
        val sig = Crypto.sign(sender.signPriv, headerBytes + eph.pub + ct)
        return Bundle(h = header, hops = 0, copies = copies.coerceIn(1, MAX_COPIES), eph = eph.pub, ct = ct, sig = sig)
    }

    fun interface ChainLookup {
        fun key(chainId: ByteArray, period: Long): ByteArray?
    }

    /**
     * What a relay checks before touching storage: well-formed, `src` is the
     * hash of the signing key in the header, and that key signed this bundle.
     */
    fun verifyForRelay(b: Bundle, now: Long = System.currentTimeMillis()): Boolean {
        if (!isWellFormed(b, now)) return false
        if (!NodeId.of(b.h.srcSign).constantTimeEquals(b.h.src)) return false
        return Crypto.verify(b.h.srcSign, Wire.encodeHeader(b.h) + b.eph + b.ct, b.sig)
    }

    /**
     * Returns the payload if the bundle is addressed to [me], every layer the
     * header names can be reconstructed, the AEAD opens and the signature from
     * the key named in the header verifies. Null otherwise — including when a
     * RATCHET bundle names a period whose key has already been deleted (that is
     * the forward-secrecy guarantee working as intended). Never throws.
     */
    fun open(me: LocalIdentity, bundle: Bundle, chains: ChainLookup = ChainLookup { _, _ -> null }): Payload? {
        val h = bundle.h
        if (!h.dst.constantTimeEquals(me.nodeId)) return null
        if (!verifyForRelay(bundle, now = h.created.coerceAtLeast(0))) return null // sizes, src ↔ srcSign, signature
        if (h.mode and BundleMode.STATIC == 0) return null

        val chainKey = if (h.mode and BundleMode.RATCHET != 0) {
            val id = h.chain ?: return null
            chains.key(id, h.period) ?: return null
        } else null

        val ssPq = if (h.mode and BundleMode.PQ != 0) {
            val ct = h.kem ?: return null
            Crypto.Kem.decapsulate(me.kemPriv, ct) ?: return null
        } else null

        val ss1 = Crypto.dh(me.dhPriv, bundle.eph) ?: return null
        val ss2 = Crypto.dh(me.dhPriv, h.srcDh) ?: return null
        val key = deriveKey(ss1, ss2, chainKey, ssPq, h.id, h.mode)
        val headerBytes = Wire.encodeHeader(h)
        val plain = Crypto.open(key, ZERO_NONCE, headerBytes, bundle.ct) ?: return null
        val payload = Wire.decodePayload(plain) ?: return null
        // The key inside must be the key that signed (and that the header named).
        if (!payload.senderSignPub.constantTimeEquals(h.srcSign)) return null
        return payload
    }

    /** Structural checks a relay can do without any keys. */
    fun isWellFormed(b: Bundle, now: Long = System.currentTimeMillis()): Boolean {
        val h = b.h
        val modeOk = h.mode and BundleMode.STATIC != 0 &&
            (h.mode and BundleMode.RATCHET == 0 || (h.chain?.size == CHAIN_ID_BYTES)) &&
            (h.mode and BundleMode.PQ == 0 || (h.kem?.size == Crypto.Kem.CT_BYTES)) &&
            (h.mode and BundleMode.PQ != 0 || h.kem == null)
        return modeOk &&
            h.id.size == 16 &&
            h.src.size == NodeId.BYTES &&
            h.dst.size == NodeId.BYTES &&
            h.srcSign.size == Crypto.KEY_BYTES &&
            h.srcDh.size == Crypto.KEY_BYTES &&
            b.eph.size == Crypto.KEY_BYTES &&
            b.sig.size == Crypto.SIG_BYTES &&
            b.ct.size in Crypto.TAG_BYTES..Wire.MAX_BUNDLE_BYTES &&
            h.maxHops in 0..MAX_HOPS_CAP &&
            b.hops in 0..h.maxHops &&
            b.copies in 1..MAX_COPIES &&
            h.created >= 0 &&
            h.expires > h.created &&
            h.expires > now &&
            h.expires - h.created <= MAX_TTL_MILLIS &&
            h.created <= now + CLOCK_SKEW_MILLIS
    }

    /** Pads the serialized payload up to the next size bucket so lengths leak little. Keeps every field. */
    private fun padded(p: Payload): Payload {
        if (p.pad != null) return p
        val raw = Wire.encodePayload(p).size
        val bucket = BUCKETS.firstOrNull { it >= raw + 8 } ?: return p
        val fill = (bucket - raw - 8).coerceAtLeast(0)
        return p.copy(pad = Crypto.randomBytes(fill))
    }

    private fun deriveKey(ss1: ByteArray, ss2: ByteArray, chainKey: ByteArray?, ssPq: ByteArray?, salt: ByteArray, mode: Int): ByteArray {
        var ikm = ss1 + ss2
        if (chainKey != null) ikm += chainKey
        if (ssPq != null) ikm += ssPq
        return Crypto.hkdf(ikm, salt, "$INFO/$mode")
    }

    const val CHAIN_ID_BYTES = 4
    const val MAX_COPIES = 8
    const val MAX_HOPS_CAP = 16
    const val MAX_TTL_MILLIS = 14L * 24 * 60 * 60 * 1000
    const val CLOCK_SKEW_MILLIS = 6L * 60 * 60 * 1000
    private val BUCKETS = intArrayOf(256, 512, 1024, 2048, 4096, 8192, 16384)
}
