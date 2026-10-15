package app.farhop.protocol

import app.farhop.identity.LocalIdentity
import app.farhop.identity.NodeId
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

    private fun seal(
        from: LocalIdentity = alice,
        to: LocalIdentity = bob,
        text: String = "hello over the mesh",
        extras: BundleCodec.Extras = BundleCodec.Extras(),
        payload: Payload = Payload(senderSignPub = from.signPub, senderName = from.name, text = text),
        dstDhPub: ByteArray = to.dhPub,
    ): Bundle? =
        BundleCodec.seal(
            sender = from,
            dstSignPub = to.signPub,
            dstDhPub = dstDhPub,
            kind = BundleKind.TEXT,
            payload = payload,
            ttlMillis = 60_000,
            maxHops = 4,
            copies = 4,
            extras = extras,
        )

    /** A copy of a header with some fields changed, as a tampering relay would produce. */
    private fun header(
        h: BundleHeader,
        src: ByteArray = h.src,
        srcSign: ByteArray = h.srcSign,
        expires: Long = h.expires,
        mode: Int = h.mode,
    ) = BundleHeader(h.id, src, srcSign, h.srcDh, h.dst, h.created, expires, h.kind, h.maxHops, mode, h.chain, h.period, h.kem)

    @Test
    fun recipientOpensAndAttributes() {
        val b = seal()!!
        val p = BundleCodec.open(bob, b)
        assertNotNull(p)
        assertEquals("hello over the mesh", p!!.text)
        assertArrayEquals(alice.signPub, p.senderSignPub)
        assertArrayEquals(alice.signPub, b.h.srcSign)
        assertTrue(BundleCodec.isWellFormed(b))
        assertTrue(BundleCodec.verifyForRelay(b))
        assertEquals(BundleMode.STATIC, b.h.mode)
    }

    @Test
    fun relayCannotOpen() {
        val b = seal()!!
        assertNull(BundleCodec.open(mallory, b))
        assertNull(BundleCodec.open(alice, b)) // not even the sender
    }

    @Test
    fun tamperedCiphertextIsRejected() {
        val b = seal()!!
        val ct = b.ct.copyOf().also { it[5] = (it[5].toInt() xor 0x01).toByte() }
        val tampered = Bundle(b.h, b.hops, b.copies, b.eph, ct, b.sig)
        assertFalse(BundleCodec.verifyForRelay(tampered))
        assertNull(BundleCodec.open(bob, tampered))
    }

    @Test
    fun tamperedHeaderIsRejected() {
        val b = seal()!!
        val tampered = Bundle(header(b.h, expires = b.h.expires + 1), b.hops, b.copies, b.eph, b.ct, b.sig)
        assertFalse(BundleCodec.verifyForRelay(tampered))
        assertNull(BundleCodec.open(bob, tampered))
    }

    @Test
    fun hopsAndCopiesMayChangeWithoutBreakingSignature() {
        val b = seal()!!
        val carried = Bundle(b.h, b.hops + 2, 1, b.eph, b.ct, b.sig)
        assertTrue(BundleCodec.verifyForRelay(carried))
        assertNotNull(BundleCodec.open(bob, carried))
    }

    @Test
    fun forgedSenderIsRejected() {
        val b = seal()!!
        val headerBytes = Wire.encodeHeader(b.h)
        val forgedSig = Crypto.sign(mallory.signPriv, headerBytes + b.eph + b.ct)
        val forged = Bundle(b.h, b.hops, b.copies, b.eph, b.ct, forgedSig)
        assertFalse(BundleCodec.verifyForRelay(forged))
        assertNull(BundleCodec.open(bob, forged))
    }

    @Test
    fun relayRejectsSourceThatDoesNotMatchSigningKey() {
        // Mallory signs a bundle but claims Alice's node id as the source (to spend Alice's relay budget).
        val b = seal(from = mallory)!!
        val h = header(b.h, src = alice.nodeId)
        val sig = Crypto.sign(mallory.signPriv, Wire.encodeHeader(h) + b.eph + b.ct)
        val squatting = Bundle(h, b.hops, b.copies, b.eph, b.ct, sig)
        assertTrue(BundleCodec.isWellFormed(squatting))
        assertFalse(BundleCodec.verifyForRelay(squatting))
        assertNull(BundleCodec.open(bob, squatting))
        // And a header that names Alice's key but is signed by Mallory.
        val h2 = header(b.h, src = alice.nodeId, srcSign = alice.signPub)
        val sig2 = Crypto.sign(mallory.signPriv, Wire.encodeHeader(h2) + b.eph + b.ct)
        assertFalse(BundleCodec.verifyForRelay(Bundle(h2, b.hops, b.copies, b.eph, b.ct, sig2)))
    }

    @Test
    fun malformedBundlesFailStructuralChecks() {
        val b = seal()!!
        assertFalse(BundleCodec.isWellFormed(Bundle(b.h, b.h.maxHops + 1, b.copies, b.eph, b.ct, b.sig)))
        assertFalse(BundleCodec.isWellFormed(Bundle(b.h, 0, 0, b.eph, b.ct, b.sig)))
        assertFalse(BundleCodec.isWellFormed(Bundle(b.h, 0, b.copies, ByteArray(31), b.ct, b.sig)))
        assertFalse(BundleCodec.isWellFormed(Bundle(header(b.h, expires = 1L), 0, b.copies, b.eph, b.ct, b.sig)))
        assertFalse(BundleCodec.isWellFormed(Bundle(header(b.h, srcSign = ByteArray(5)), 0, b.copies, b.eph, b.ct, b.sig)))
        // PQ flag without a ciphertext is malformed.
        val pqNoCt = header(b.h, mode = BundleMode.STATIC or BundleMode.PQ)
        assertFalse(BundleCodec.isWellFormed(Bundle(pqNoCt, 0, b.copies, b.eph, b.ct, b.sig)))
        // created in the far past with expires before created
        val backwards = BundleHeader(b.h.id, b.h.src, b.h.srcSign, b.h.srcDh, b.h.dst, Long.MIN_VALUE, b.h.expires, b.h.kind, b.h.maxHops, b.h.mode)
        assertFalse(BundleCodec.isWellFormed(Bundle(backwards, 0, b.copies, b.eph, b.ct, b.sig)))
    }

    @Test
    fun smallOrderKeysNeverThrow() {
        assertNull(Crypto.dh(alice.dhPriv, ByteArray(32)))
        assertNull(Crypto.dh(alice.dhPriv, ByteArray(7)))
        assertNull(seal(dstDhPub = ByteArray(32)))
        val b = seal()!!
        // A relay-signed bundle whose ephemeral key is the zero point: must be refused, not crash the engine.
        val h = b.h
        val zeroEph = ByteArray(32)
        val sig = Crypto.sign(alice.signPriv, Wire.encodeHeader(h) + zeroEph + b.ct)
        val poisoned = Bundle(h, b.hops, b.copies, zeroEph, b.ct, sig)
        assertTrue(BundleCodec.verifyForRelay(poisoned))
        assertNull(BundleCodec.open(bob, poisoned))
        // Same for a zero static key in the header.
        val h2 = BundleHeader(h.id, h.src, h.srcSign, ByteArray(32), h.dst, h.created, h.expires, h.kind, h.maxHops, h.mode)
        val sig2 = Crypto.sign(alice.signPriv, Wire.encodeHeader(h2) + b.eph + b.ct)
        assertNull(BundleCodec.open(bob, Bundle(h2, b.hops, b.copies, b.eph, b.ct, sig2)))
    }

    @Test
    fun paddingKeepsEveryPayloadField() {
        val card = GroupCard(
            id = Crypto.randomBytes(16), name = "Hikers", creator = alice.nodeId,
            members = listOf(MemberCard("Alice", alice.signPub, alice.dhPub, alice.kemHash), MemberCard("Bob", bob.signPub, bob.dhPub, null)),
        )
        val gid = Crypto.randomBytes(16)
        val p = Payload(senderSignPub = alice.signPub, senderName = "Alice", text = "hi", status = "On the trail", groupId = gid, group = card)
        val b = seal(payload = p)!!
        val got = BundleCodec.open(bob, b)!!
        assertEquals("hi", got.text)
        assertEquals("On the trail", got.status)
        assertArrayEquals(gid, got.groupId)
        assertEquals("Hikers", got.group!!.name)
        assertEquals(2, got.group!!.members.size)
        assertArrayEquals(bob.signPub, got.group!!.members[1].signPub)
        assertNotNull(got.pad)
    }

    @Test
    fun everyBundleGetsFreshKeyMaterialAndBucketedSize() {
        val a = seal(text = "same")!!
        val b = seal(text = "same")!!
        assertFalse(a.h.id.contentEquals(b.h.id))
        assertFalse(a.eph.contentEquals(b.eph))
        assertFalse(a.ct.contentEquals(b.ct))
        // "same" and a much longer text land in the same 256-byte bucket.
        val c = seal(text = "x".repeat(100))!!
        assertEquals(a.ct.size, c.ct.size)
    }

    @Test
    fun hybridPostQuantumRoundTrip() {
        val b = seal(extras = BundleCodec.Extras(kemPub = bob.kemPub))!!
        assertEquals(BundleMode.STATIC or BundleMode.PQ, b.h.mode)
        assertEquals(Crypto.Kem.CT_BYTES, b.h.kem!!.size)
        assertEquals("hello over the mesh", BundleCodec.open(bob, b)!!.text)
        // Stripping the PQ layer (relay downgrade) breaks the AAD-bound header.
        val stripped = BundleHeader(b.h.id, b.h.src, b.h.srcSign, b.h.srcDh, b.h.dst, b.h.created, b.h.expires, b.h.kind, b.h.maxHops, BundleMode.STATIC)
        assertNull(BundleCodec.open(bob, Bundle(stripped, 0, b.copies, b.eph, b.ct, b.sig)))
        // A different recipient's KEM key cannot decapsulate.
        assertNull(BundleCodec.open(mallory, b))
    }

    @Test
    fun ratchetLayerGivesForwardSecrecy() {
        val chainId = Crypto.randomBytes(BundleCodec.CHAIN_ID_BYTES)
        val chainKey = Crypto.randomBytes(32)
        val b = seal(extras = BundleCodec.Extras(chainId = chainId, chainKey = chainKey, period = 42, kemPub = bob.kemPub))!!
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
        val b = seal(extras = BundleCodec.Extras(kemPub = bob.kemPub))!!
        val bytes = Wire.encode(Frame(t = FrameType.BUNDLE, bundle = b))
        assertTrue(bytes.size < Wire.MAX_BUNDLE_BYTES)
        val decoded = Wire.decode(bytes)
        assertNotNull(decoded)
        assertEquals(FrameType.BUNDLE, decoded!!.t)
        assertTrue(BundleCodec.verifyForRelay(decoded.bundle!!))
        assertNotNull(BundleCodec.open(bob, decoded.bundle!!))
        assertArrayEquals(NodeId.of(alice.signPub), decoded.bundle!!.h.src)
    }
}
