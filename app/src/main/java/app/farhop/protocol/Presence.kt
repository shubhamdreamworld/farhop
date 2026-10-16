package app.farhop.protocol

import app.farhop.security.Crypto
import app.farhop.util.toBytesBE

/**
 * Private presence: how two contacts recognise each other on a fresh link while
 * everyone else sees only random-looking tags (the Exposure-Notification /
 * Find-My pattern, applied pairwise).
 *
 *   K_pair      = HKDF(X25519(myDh, theirDh), "", "farhop/pair/v1")           — same on both sides
 *   tag(e,r,n)  = HMAC-SHA256(K_pair, "farhop/presence/v2" || e || r || n)[0..8]
 *                 e = 15-minute epoch, r = sender's role (1 = lower signing key, 2 = other),
 *                 n = the sender's probe nonce
 *
 * The role makes A's and B's tags for the same pair different, so a third
 * phone that hears both probes cannot intersect them and learn that A and B
 * are contacts. The nonce makes every probe's tags unique, so the same phone
 * cannot be followed from link to link within an epoch. The receiver recomputes
 * the expected tags for each of its contacts for e−1, e, e+1 against the nonce
 * in the probe it just received. Tags are shuffled and padded with random ones
 * to a multiple of [TAG_BUCKET] so the number of contacts is not visible.
 */
object Presence {
    const val EPOCH_MS = 15L * 60 * 1000
    const val TAG_BYTES = 8
    const val TAG_BUCKET = 8
    const val MAX_TAGS = 512
    const val MAX_ANNOUNCED_CONTACTS = 200
    private val TAG_CTX = "farhop/presence/v2".toByteArray()

    fun epoch(nowMillis: Long = System.currentTimeMillis()): Long = nowMillis / EPOCH_MS

    /** Null when the peer's DH key is unusable (small-order point); such contacts are ignored. */
    fun pairKey(myDhPriv: ByteArray, theirDhPub: ByteArray): ByteArray? =
        Crypto.dh(myDhPriv, theirDhPub)?.let { Crypto.hkdf(it, ByteArray(0), "farhop/pair/v1") }

    /** 1 for the side with the lexicographically lower signing key, 2 for the other. */
    fun role(mySignPub: ByteArray, theirSignPub: ByteArray): Int = if (Crypto.lexLess(mySignPub, theirSignPub)) 1 else 2

    fun tag(pairKey: ByteArray, epoch: Long, role: Int, nonce: ByteArray): ByteArray =
        Crypto.hmac(pairKey, TAG_CTX + epoch.toBytesBE() + byteArrayOf(role.toByte()) + nonce).copyOf(TAG_BYTES)

    /** Tags to announce for one contact in a probe carrying [myNonce]: current and previous epoch. */
    fun announceTags(pairKey: ByteArray, epoch: Long, myRole: Int, myNonce: ByteArray): List<ByteArray> =
        listOf(tag(pairKey, epoch, myRole, myNonce), tag(pairKey, epoch - 1, myRole, myNonce))

    /** Tags we would accept from one contact whose probe carried [theirNonce]: previous, current and next epoch. */
    fun acceptTags(pairKey: ByteArray, epoch: Long, theirRole: Int, theirNonce: ByteArray): List<ByteArray> =
        listOf(tag(pairKey, epoch - 1, theirRole, theirNonce), tag(pairKey, epoch, theirRole, theirNonce), tag(pairKey, epoch + 1, theirRole, theirNonce))

    /** Shuffles and pads to a multiple of [TAG_BUCKET] with random filler. */
    fun pad(tags: List<ByteArray>): List<ByteArray> {
        val target = maxOf(TAG_BUCKET, ((tags.size + TAG_BUCKET - 1) / TAG_BUCKET) * TAG_BUCKET)
        val out = ArrayList<ByteArray>(target)
        out.addAll(tags)
        while (out.size < target) out.add(Crypto.randomBytes(TAG_BYTES))
        out.shuffle(java.security.SecureRandom())
        return out
    }

    // ---- introductions: "I am looking for the person whose card I scanned" ----
    //
    // When A scanned B's code, A has B's keys but B has nothing of A's, so no
    // pair tag can match. A therefore also announces an *intro tag* derived
    // from B's public key alone. Anyone holding B's card could compute it, so
    // it reveals nothing B did not already hand out; B answers with a clear
    // Hello to that one link, and the normal authenticated handshake follows.

    private val INTRO_CTX = "farhop/intro/v1".toByteArray()

    fun introKey(theirDhPub: ByteArray): ByteArray = Crypto.hkdf(theirDhPub, ByteArray(0), "farhop/intro/v1")

    fun introTag(introKey: ByteArray, epoch: Long, nonce: ByteArray): ByteArray =
        Crypto.hmac(introKey, INTRO_CTX + epoch.toBytesBE() + nonce).copyOf(TAG_BYTES)

    fun announceIntroTags(introKey: ByteArray, epoch: Long, myNonce: ByteArray): List<ByteArray> =
        listOf(introTag(introKey, epoch, myNonce), introTag(introKey, epoch - 1, myNonce))

    fun acceptIntroTags(introKey: ByteArray, epoch: Long, theirNonce: ByteArray): List<ByteArray> =
        listOf(introTag(introKey, epoch - 1, theirNonce), introTag(introKey, epoch, theirNonce), introTag(introKey, epoch + 1, theirNonce))

    /** Key for the encrypted identity Hello between two matched contacts. */
    fun helloKey(pairKey: ByteArray, nonceA: ByteArray, nonceB: ByteArray): ByteArray {
        val salt = if (Crypto.lexLess(nonceA, nonceB)) nonceA + nonceB else nonceB + nonceA
        return Crypto.hkdf(pairKey, salt, "farhop/hello/v1")
    }

    /** Compact key for a tag so lists can be intersected via a HashSet. */
    fun key(tag: ByteArray): Long {
        var v = 0L
        for (i in 0 until TAG_BYTES) v = (v shl 8) or (tag[i].toLong() and 0xFF)
        return v
    }
}
