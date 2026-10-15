package app.farhop.protocol

import app.farhop.identity.LocalIdentity
import app.farhop.security.Crypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BundleCodecTest {

    private fun identity(name: String): LocalIdentity {
        val s = Crypto.generateSign()
        val d = Crypto.generateDh()
        val k = Crypto.Kem.generate()
        return LocalIdentity(name, s.priv, s.pub, d.priv, d.pub, k.priv, k.pub, 0L)
    }

    private val alice = identity("Alice")
    private val bob = identity("Bob")
    private val mallory = identity("Mallory")

    private fun seal(from: LocalIdentity = alice, to: LocalIdentity = bob, text: String = "hello over the mesh", extras: BundleCodec.Extras = BundleCodec.Extras()) =
        BundleCodec.seal(
            sender = from,
            dstSignPub = to.signPub,
            dstDhPub = to.dhPub,
            kind = BundleKind.TEXT,
            payload = Payload(senderSignPub = from.signPub, senderName = from.name, text = text),
            ttlMillis = 60_000,
            maxHops = 4,
            copies = 4,
            extras = extras,
        )

    @Test
    fun recipientOpensAndAttributes() {
        val b = seal()
        val p = BundleCodec.open(bob, b)
        assertNotNull(p)
        assertEquals("hello over the mesh", p!!.text)
        assertArrayEquals(alice.signPub, p.senderSignPub)
        assertTrue(BundleCodec.isWellFormed(b))
        assertEquals(BundleMode.STATIC, b.h.mode)
    }

    @Test
    fun relayCannotOpen() {
        val b = seal()
        assertNull(BundleCodec.open(mallory, b))
        assertNull(BundleCodec.open(alice, b)) // not even the sender
    }

    @Test
    fun tamperedCiphertextIsRejected() {
        val b = seal()
        val ct = b.ct.copyOf().also { it[5] = (it[5].toInt() xor 0x01).toByte() }
        assertNull(BundleCodec.open(bob, Bundle(b.h, b.hops, b.copies, b.eph, ct, b.sig)))
    }

    @Test
    fun tamperedHeaderIsRejected() {
        val b = seal()
        val h = BundleHeader(b.h.id, b.h.src, b.h.srcDh, b.h.dst, b.h.created, b.h.expires + 1, b.h.kind, b.h.maxHops, b.h.mode)
        assertNull(BundleCodec.open(bob, Bundle(h, b.hops, b.copies, b.eph, b.ct, b.sig)))
    }

    @Test
    fun hopsAndCopiesMayChangeWithoutBreakingSignature() {
        val b = seal()
        val carried = Bundle(b.h, b.hops + 2, 1, b.eph, b.ct, b.sig)
        assertNotNull(BundleCodec.open(bob, carried))
    }

    @Test
    fun forgedSenderIsRejected() {
        val b = seal()
        val headerBytes = Wire.encodeHeader(b.h)
        val forgedSig = Crypto.sign(mallory.signPriv, headerBytes + b.eph + b.ct)
        assertNull(BundleCodec.open(bob, Bundle(b.h, b.hops, b.copies, b.eph, b.ct, forgedSig)))
    }

    @Test
    fun malformedBundlesFailStructuralChecks() {
        val b = seal()
        assertFalse(BundleCodec.isWellFormed(Bundle(b.h, b.h.maxHops + 1, b.copies, b.eph, b.ct, b.sig)))
        assertFalse(BundleCodec.isWellFormed(Bundle(b.h, 0, 0, b.eph, b.ct, b.sig)))
        assertFalse(BundleCodec.isWellFormed(Bundle(b.h, 0, b.copies, ByteArray(31), b.ct, b.sig)))
        val expired = BundleHeader(b.h.id, b.h.src, b.h.srcDh, b.h.dst, b.h.created, 1L, b.h.kind, b.h.maxHops, b.h.mode)
        assertFalse(BundleCodec.isWellFormed(Bundle(expired, 0, b.copies, b.eph, b.ct, b.sig)))
        // PQ flag without a ciphertext, or a ciphertext without the flag, is malformed.
        val pqNoCt = BundleHeader(b.h.id, b.h.src, b.h.srcDh, b.h.dst, b.h.created, b.h.expires, b.h.kind, b.h.maxHops, BundleMode.STATIC or BundleMode.PQ)
        assertFalse(BundleCodec.isWellFormed(Bundle(pqNoCt, 0, b.copies, b.eph, b.ct, b.sig)))
    }

    @Test
    fun everyBundleGetsFreshKeyMaterialAndBucketedSize() {
        val a = seal(text = "same")
        val b = seal(text = "same")
        assertFalse(a.h.id.contentEquals(b.h.id))
        assertFalse(a.eph.contentEquals(b.eph))
        assertFalse(a.ct.contentEquals(b.ct))
        // "same" and a much longer text land in the same 256-byte bucket.
        val c = seal(text = "x".repeat(120))
        assertEquals(a.ct.size, c.ct.size)
    }

    @Test
    fun hybridPostQuantumRoundTrip() {
        val b = seal(extras = BundleCodec.Extras(kemPub = bob.kemPub))
        assertEquals(BundleMode.STATIC or BundleMode.PQ, b.h.mode)
        assertEquals(Crypto.Kem.CT_BYTES, b.h.kem!!.size)
        assertEquals("hello over the mesh", BundleCodec.open(bob, b)!!.text)
        // Stripping the PQ layer (relay downgrade) breaks the AAD-bound header.
        val stripped = BundleHeader(b.h.id, b.h.src, b.h.srcDh, b.h.dst, b.h.created, b.h.expires, b.h.kind, b.h.maxHops, BundleMode.STATIC)
        assertNull(BundleCodec.open(bob, Bundle(stripped, 0, b.copies, b.eph, b.ct, b.sig)))
        // A different recipient's KEM key cannot decapsulate.
        assertNull(BundleCodec.open(mallory, b))
    }

    @Test
    fun ratchetLayerGivesForwardSecrecy() {
        val chainId = Crypto.randomBytes(BundleCodec.CHAIN_ID_BYTES)
        val chainKey = Crypto.randomBytes(32)
        val b = seal(extras = BundleCodec.Extras(chainId = chainId, chainKey = chainKey, period = 42, kemPub = bob.kemPub))
        assertEquals(BundleMode.STATIC or BundleMode.RATCHET or BundleMode.PQ, b.h.mode)
        assertEquals(42L, b.h.period)
        // With the period key present it opens…
        val lookup = BundleCodec.ChainLookup { id, p -> if (id.contentEquals(chainId) && p == 42L) chainKey else null }
        assertEquals("hello over the mesh", BundleCodec.open(bob, b, lookup)!!.text)
        // …and once that key is erased, Bob's long-term keys alone are not enough.
        assertNull(BundleCodec.open(bob, b))
        assertNull(BundleCodec.open(bob, b) { _, _ -> Crypto.randomBytes(32) })
    }

    @Test
    fun wireRoundTrip() {
        val b = seal(extras = BundleCodec.Extras(kemPub = bob.kemPub))
        val bytes = Wire.encode(Frame(t = FrameType.BUNDLE, bundle = b))
        assertTrue(bytes.size < Wire.MAX_BUNDLE_BYTES)
        val decoded = Wire.decode(bytes)
        assertNotNull(decoded)
        assertEquals(FrameType.BUNDLE, decoded!!.t)
        assertNotNull(BundleCodec.open(bob, decoded.bundle!!))
    }
}
