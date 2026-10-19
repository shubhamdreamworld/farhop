package app.farhop.mesh

import app.farhop.data.db.ChainDao
import app.farhop.data.db.SessionChainEntity
import app.farhop.protocol.BundleCodec
import app.farhop.security.Crypto
import app.farhop.security.SecretBox
import app.farhop.util.hexToBytes
import app.farhop.util.toHex

/**
 * Forward secrecy for store-and-forward mail, in the style of Briar's
 * transport-key rotation: every authenticated direct link seeds a fresh
 * one-way key chain shared with that contact.
 *
 *   chainId = HKDF(root, "farhop/chain-id/v1")[0..4]
 *   K_0     = HKDF(root, "farhop/chain/v1"),  period_0 = day of the handshake
 *   K_{p+1} = HKDF(K_p, "farhop/chain-next/v1")
 *
 * A bundle sealed in period p mixes K_p into its key. We store only the key of
 * the oldest period still worth keeping (today − TTL − 1) and derive forward;
 * [advance] moves that floor and the old keys are gone for good. Stealing the
 * phone later therefore reveals nothing that was sealed before the floor,
 * even with the long-term X25519 key in hand.
 */
class SessionChains(private val dao: ChainDao, private val storage: SecretBox) {

    class Sealing(val chainId: ByteArray, val key: ByteArray, val period: Long)

    suspend fun establish(contactId: String, root: ByteArray, now: Long = System.currentTimeMillis()): String {
        val id = chainId(root)
        val k0 = Crypto.hkdf(root, ByteArray(0), "farhop/chain/v1")
        val p0 = period(now)
        dao.upsert(SessionChainEntity(id.toHex(), contactId, storage.wrap(k0), p0, now, now))
        return id.toHex()
    }

    /** Newest chain with [contactId] that the other side has proven to hold, advanced to the current period. Null = seal without a chain. */
    suspend fun sealing(contactId: String, now: Long = System.currentTimeMillis()): Sealing? {
        val c = dao.latestConfirmedFor(contactId) ?: return null
        val base = storage.unwrap(c.keyEnc) ?: return null
        val p = period(now)
        if (p < c.period) return null
        val key = deriveForward(base, c.period, p) ?: return null
        return Sealing(c.chainId.hexToBytes(), key, p)
    }

    /** Key for an incoming bundle, or null when the chain is unknown or that period is already erased. */
    suspend fun opening(chainId: ByteArray, period: Long, now: Long = System.currentTimeMillis()): ByteArray? {
        val c = dao.get(chainId.toHex()) ?: return null
        if (period < c.period) return null
        if (period > period(now) + MAX_FUTURE_PERIODS) return null
        val base = storage.unwrap(c.keyEnc) ?: return null
        dao.upsert(c.copy(lastUsedAt = now))
        return deriveForward(base, c.period, period)
    }

    /** The other side used this chain (or acknowledged a bundle sealed with it): it is safe to seal with. */
    suspend fun confirm(chainId: ByteArray, now: Long = System.currentTimeMillis()) = dao.confirm(chainId.toHex(), now)

    /** The newest chain for a contact that is not yet confirmed, for the post-handshake ping. */
    suspend fun unconfirmedLatest(contactId: String): Sealing? {
        val c = dao.latestFor(contactId) ?: return null
        if (c.confirmedAt != null) return null
        val base = storage.unwrap(c.keyEnc) ?: return null
        val p = period(System.currentTimeMillis())
        if (p < c.period) return null
        val key = deriveForward(base, c.period, p) ?: return null
        return Sealing(c.chainId.hexToBytes(), key, p)
    }

    /** Erases keys older than TTL + 1 period, and chains superseded for longer than that. */
    suspend fun advance(now: Long, ttlMillis: Long) {
        val retain = period(now) - (ttlMillis + PERIOD_MS - 1) / PERIOD_MS - 1
        val all = dao.all()
        val latestByContact = all.groupBy { it.contactId }.mapValues { (_, l) -> l.maxByOrNull { it.createdAt }!!.chainId }
        for (c in all) {
            val isLatest = latestByContact[c.contactId] == c.chainId
            if (!isLatest && c.createdAt < now - ttlMillis - 2 * PERIOD_MS) {
                dao.delete(c.chainId); continue
            }
            if (c.period < retain) {
                val base = storage.unwrap(c.keyEnc) ?: continue
                val advanced = deriveForward(base, c.period, retain) ?: continue
                dao.upsert(c.copy(keyEnc = storage.wrap(advanced), period = retain))
            }
        }
    }

    suspend fun forget(contactId: String) = dao.deleteFor(contactId)

    private fun chainId(root: ByteArray): ByteArray = Crypto.hkdf(root, ByteArray(0), "farhop/chain-id/v1", BundleCodec.CHAIN_ID_BYTES)

    companion object {
        const val PERIOD_MS = 24L * 60 * 60 * 1000
        const val MAX_FUTURE_PERIODS = 2
        private const val MAX_DERIVE_STEPS = 400

        fun period(now: Long): Long = now / PERIOD_MS

        fun next(key: ByteArray): ByteArray = Crypto.hkdf(key, ByteArray(0), "farhop/chain-next/v1")

        /** K_to from K_from by hashing forward; null if the gap is absurd. */
        fun deriveForward(key: ByteArray, from: Long, to: Long): ByteArray? {
            if (to < from || to - from > MAX_DERIVE_STEPS) return null
            var k = key
            var p = from
            while (p < to) { k = next(k); p++ }
            return k
        }
    }
}
