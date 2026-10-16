package app.farhop.protocol

import app.farhop.security.Crypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PresenceAndBloomTest {

    private val a = Crypto.generateDh()
    private val b = Crypto.generateDh()
    private val c = Crypto.generateDh()
    private val signA = Crypto.generateSign().pub
    private val signB = Crypto.generateSign().pub
    private val nonceA = Crypto.randomBytes(32)


    @Test
    fun pairKeyIsSymmetricAndPrivate() {
        assertArrayEquals(Presence.pairKey(a.priv, b.pub), Presence.pairKey(b.priv, a.pub))
        assertFalse(Presence.pairKey(a.priv, b.pub)!!.contentEquals(Presence.pairKey(a.priv, c.pub)!!))
        assertNull(Presence.pairKey(a.priv, ByteArray(32)))
        assertNull(Presence.pairKey(a.priv, ByteArray(3)))
    }

    @Test
    fun contactsRecogniseEachOtherAcrossAdjacentEpochs() {
        val kab = Presence.pairKey(a.priv, b.pub)!!
        val epoch = 1_234_567L
        val roleA = Presence.role(signA, signB)
        val announced = Presence.announceTags(kab, epoch, roleA, nonceA).map { Presence.key(it) }.toSet()
        // The receiver may be one epoch ahead or behind; it recomputes A's role and uses A's nonce.
        for (e in listOf(epoch - 1, epoch, epoch + 1)) {
            val accepted = Presence.acceptTags(Presence.pairKey(b.priv, a.pub)!!, e, Presence.role(signA, signB), nonceA).map { Presence.key(it) }
            assertTrue("epoch $e", accepted.any { it in announced })
        }
        // A stranger's expected tags never match.
        val strangerAccepts = Presence.acceptTags(Presence.pairKey(c.priv, a.pub)!!, epoch, roleA, nonceA).map { Presence.key(it) }
        assertFalse(strangerAccepts.any { it in announced })
    }

    @Test
    fun tagsDifferByEpochRoleAndNonce() {
        val k = Presence.pairKey(a.priv, b.pub)!!
        assertEquals(Presence.TAG_BYTES, Presence.tag(k, 10, 1, nonceA).size)
        assertFalse(Presence.tag(k, 10, 1, nonceA).contentEquals(Presence.tag(k, 11, 1, nonceA)))
        // Both sides of one pair announce different tags, so an eavesdropper cannot intersect them.
        assertFalse(Presence.tag(k, 10, 1, nonceA).contentEquals(Presence.tag(k, 10, 2, nonceA)))
        // Every probe carries a fresh nonce, so one phone cannot be followed link to link.
        assertFalse(Presence.tag(k, 10, 1, nonceA).contentEquals(Presence.tag(k, 10, 1, Crypto.randomBytes(32))))
        assertTrue(Presence.role(signA, signB) != Presence.role(signB, signA))
    }

    @Test
    fun introTagsLetACardHolderCallSomeoneWhoDoesNotKnowThemYet() {
        // A scanned B's card: A knows b.pub, B knows nothing of A. A announces by B's key; B recognises its own key.
        val epoch = 777L
        val announced = Presence.announceIntroTags(Presence.introKey(b.pub), epoch, nonceA).map { Presence.key(it) }.toSet()
        for (e in listOf(epoch - 1, epoch, epoch + 1)) {
            val accepted = Presence.acceptIntroTags(Presence.introKey(b.pub), e, nonceA).map { Presence.key(it) }
            assertTrue("epoch $e", accepted.any { it in announced })
        }
        // C, who was not called, sees nothing for itself; and the tag changes with the nonce.
        assertFalse(Presence.acceptIntroTags(Presence.introKey(c.pub), epoch, nonceA).map { Presence.key(it) }.any { it in announced })
        assertFalse(Presence.acceptIntroTags(Presence.introKey(b.pub), epoch, Crypto.randomBytes(32)).map { Presence.key(it) }.any { it in announced })
        // Intro and pair tags never collide for the same pair.
        val pair = Presence.announceTags(Presence.pairKey(a.priv, b.pub)!!, epoch, 1, nonceA).map { Presence.key(it) }
        assertFalse(pair.any { it in announced })
    }

    @Test
    fun paddingHidesContactCount() {
        val one = Presence.pad(listOf(Presence.tag(Presence.pairKey(a.priv, b.pub)!!, 1, 1, nonceA)))
        val none = Presence.pad(emptyList())
        assertEquals(Presence.TAG_BUCKET, one.size)
        assertEquals(Presence.TAG_BUCKET, none.size)
        val nine = Presence.pad(List(9) { Crypto.randomBytes(Presence.TAG_BYTES) })
        assertEquals(2 * Presence.TAG_BUCKET, nine.size)
    }

    @Test
    fun probeTagsRoundTripThroughWire() {
        val tags = Presence.pad(listOf(Presence.tag(Presence.pairKey(a.priv, b.pub)!!, 5, 2, nonceA)))
        val probe = Probe(epoch = 5, nonce = nonceA, tags = Probe.joinTags(tags), open = false, relay = true)
        val decoded = Wire.decode(Wire.encode(Frame(t = FrameType.PROBE, probe = probe)))!!.probe!!
        assertEquals(tags.size, decoded.tagList().size)
        tags.forEachIndexed { i, t -> assertArrayEquals(t, decoded.tagList()[i]) }
        assertArrayEquals(nonceA, decoded.nonce)
    }

    @Test
    fun bloomFindsMembersAndRarelyLies() {
        val ids = List(200) { Crypto.randomBytes(16) }
        val bloom = Bloom.of(ids)
        ids.forEach { assertTrue(bloom.mightContain(it)) }
        val others = List(2000) { Crypto.randomBytes(16) }
        val fp = others.count { bloom.mightContain(it) }
        assertTrue("false positives: $fp", fp < 2000 * 0.05)
        val wire = Bloom.fromWire(bloom.toWire())!!
        ids.forEach { assertTrue(wire.mightContain(it)) }
        assertTrue(Bloom.fromWire(BloomWire(ByteArray(0), 4)) == null)
        assertFalse(Bloom.of(emptyList()).mightContain(ids[0]))
    }

    @Test
    fun saturatedBloomIsRecognisable() {
        val honest = Bloom.of(List(200) { Crypto.randomBytes(16) })
        assertTrue(honest.fillRatio() < 0.5)
        val allOnes = Bloom.fromWire(BloomWire(ByteArray(64) { 0xFF.toByte() }, 4))!!
        assertEquals(1.0, allOnes.fillRatio(), 1e-9)
        assertTrue(allOnes.mightContain(Crypto.randomBytes(16)))
    }
}
