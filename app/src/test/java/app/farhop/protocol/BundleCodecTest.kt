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
        return LocalIdentity(name, s.priv, s.pub, d.priv, d.pub, 0L)
    }

    private val alice = identity("Alice")
    private val bob = identity("Bob")
    private val mallory = identity("Mallory")

    private fun seal(from: LocalIdentity = alice, to: LocalIdentity = bob, text: String = "hello over the mesh") =
        BundleCodec.seal(
            sender = from,
            dstSignPub = to.signPub,
            dstDhPub = to.dhPub,
            kind = BundleKind.TEXT,
            payload = Payload(senderSignPub = from.signPub, senderName = from.name, text = text),
            ttlMillis = 60_000,
            maxHops = 4,
        )

    @Test
    fun recipientOpensAndAttributes() {
        val b = seal()
        val p = BundleCodec.open(bob, b)
        assertNotNull(p)
        assertEquals("hello over the mesh", p!!.text)
        assertArrayEquals(alice.signPub, p.senderSignPub)
        assertTrue(BundleCodec.isWellFormed(b))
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
        assertNull(BundleCodec.open(bob, Bundle(b.h, b.hops, b.eph, ct, b.sig)))
    }

    @Test
    fun tamperedHeaderIsRejected() {
        val b = seal()
        val h = BundleHeader(b.h.id, b.h.src, b.h.srcDh, b.h.dst, b.h.created, b.h.expires + 1, b.h.kind, b.h.maxHops)
        assertNull(BundleCodec.open(bob, Bundle(h, b.hops, b.eph, b.ct, b.sig)))
    }

    @Test
    fun hopCountMayChangeWithoutBreakingSignature() {
        val b = seal()
        val carried = Bundle(b.h, b.hops + 2, b.eph, b.ct, b.sig)
        assertNotNull(BundleCodec.open(bob, carried))
    }

    @Test
    fun forgedSenderIsRejected() {
        // Mallory re-signs Alice's bundle: signature verifies against Mallory's key,
        // but the header src still names Alice, so attribution fails.
        val b = seal()
        val headerBytes = Wire.encodeHeader(b.h)
        val forgedSig = Crypto.sign(mallory.signPriv, headerBytes + b.eph + b.ct)
        assertNull(BundleCodec.open(bob, Bundle(b.h, b.hops, b.eph, b.ct, forgedSig)))
    }

    @Test
    fun malformedBundlesFailStructuralChecks() {
        val b = seal()
        assertFalse(BundleCodec.isWellFormed(Bundle(b.h, b.h.maxHops + 1, b.eph, b.ct, b.sig)))
        assertFalse(BundleCodec.isWellFormed(Bundle(b.h, 0, ByteArray(31), b.ct, b.sig)))
        val expired = BundleHeader(b.h.id, b.h.src, b.h.srcDh, b.h.dst, b.h.created, 1L, b.h.kind, b.h.maxHops)
        assertFalse(BundleCodec.isWellFormed(Bundle(expired, 0, b.eph, b.ct, b.sig)))
    }

    @Test
    fun everyBundleGetsFreshKeyMaterial() {
        val a = seal(text = "same")
        val b = seal(text = "same")
        assertFalse(a.h.id.contentEquals(b.h.id))
        assertFalse(a.eph.contentEquals(b.eph))
        assertFalse(a.ct.contentEquals(b.ct))
    }

    @Test
    fun wireRoundTrip() {
        val b = seal()
        val bytes = Wire.encode(Frame(t = FrameType.BUNDLE, bundle = b))
        val decoded = Wire.decode(bytes)
        assertNotNull(decoded)
        assertEquals(FrameType.BUNDLE, decoded!!.t)
        assertNotNull(BundleCodec.open(bob, decoded.bundle!!))
    }
}
