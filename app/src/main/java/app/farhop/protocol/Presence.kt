package app.farhop.protocol

import app.farhop.security.Crypto
import app.farhop.util.toBytesBE

/**
 * Private presence: how two contacts recognise each other on a fresh link while
 * everyone else sees only random-looking tags (the Exposure-Notification /
 * Find-My pattern, applied pairwise).
 *
 *   K_pair     = HKDF(X25519(myDh, theirDh), "", "farhop/pair/v1")      — same on both sides
 *   tag(e)     = HMAC-SHA256(K_pair, "farhop/presence/v1" || e)[0..8]  — e = 15-minute epoch
 *
 * On connect each side sends the tags for every contact at epochs e and e−1,
 * padded with random tags to a multiple of [TAG_BUCKET] so the count of
 * contacts is not visible. The receiver checks the list against its own
 * contacts' expected tags for e−1, e, e+1. A match names the peer *without
 * revealing anything to a non-contact*; the identity handshake that follows is
 * then encrypted under a key only that contact can derive.
 */
object Presence {
    const val EPOCH_MS = 15L * 60 * 1000
    const val TAG_BYTES = 8
    const val TAG_BUCKET = 8
    const val MAX_TAGS = 512
    private val TAG_CTX = "farhop/presence/v1".toByteArray()

    fun epoch(nowMillis: Long = System.currentTimeMillis()): Long = nowMillis / EPOCH_MS

    fun pairKey(myDhPriv: ByteArray, theirDhPub: ByteArray): ByteArray =
        Crypto.hkdf(Crypto.dh(myDhPriv, theirDhPub), ByteArray(0), "farhop/pair/v1")

    fun tag(pairKey: ByteArray, epoch: Long): ByteArray =
        Crypto.hmac(pairKey, TAG_CTX + epoch.toBytesBE()).copyOf(TAG_BYTES)

    /** Tags to announce for one contact: current and previous epoch (clock skew). */
    fun announceTags(pairKey: ByteArray, epoch: Long): List<ByteArray> =
        listOf(tag(pairKey, epoch), tag(pairKey, epoch - 1))

    /** Tags we would accept from one contact: previous, current and next epoch. */
    fun acceptTags(pairKey: ByteArray, epoch: Long): List<ByteArray> =
        listOf(tag(pairKey, epoch - 1), tag(pairKey, epoch), tag(pairKey, epoch + 1))

    /** Shuffles and pads to a multiple of [TAG_BUCKET] with random filler. */
    fun pad(tags: List<ByteArray>): List<ByteArray> {
        val target = maxOf(TAG_BUCKET, ((tags.size + TAG_BUCKET - 1) / TAG_BUCKET) * TAG_BUCKET)
        val out = ArrayList<ByteArray>(target)
        out.addAll(tags)
        while (out.size < target) out.add(Crypto.randomBytes(TAG_BYTES))
        out.shuffle(java.security.SecureRandom())
        return out
    }

    /** Key for the encrypted identity Hello between two matched contacts. */
    fun helloKey(pairKey: ByteArray, nonceA: ByteArray, nonceB: ByteArray): ByteArray {
        val salt = if (Crypto.lexLess(nonceA, nonceB)) nonceA + nonceB else nonceB + nonceA
        return Crypto.hkdf(pairKey, salt, "farhop/hello/v1")
    }

    /** Compact string key for a tag so lists can be intersected via a HashSet. */
    fun key(tag: ByteArray): Long {
        var v = 0L
        for (i in 0 until TAG_BYTES) v = (v shl 8) or (tag[i].toLong() and 0xFF)
        return v
    }
}
