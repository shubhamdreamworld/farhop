package app.farhop.protocol

import app.farhop.security.Crypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PresenceAndBloomTest {

    private val a = Crypto.generateDh()
    private val b = Crypto.generateDh()
    private val c = Crypto.generateDh()

    @Test
    fun pairKeyIsSymmetricAndPrivate() {
        assertArrayEquals(Presence.pairKey(a.priv, b.pub), Presence.pairKey(b.priv, a.pub))
        assertFalse(Presence.pairKey(a.priv, b.pub).contentEquals(Presence.pairKey(a.priv, c.pub)))
    }

    @Test
    fun contactsRecogniseEachOtherAcrossAdjacentEpochs() {
        val kab = Presence.pairKey(a.priv, b.pub)
        val epoch = 1_234_567L
        val announced = Presence.announceTags(kab, epoch).map { Presence.key(it) }.toSet()
        // The receiver may be one epoch ahead or behind.
        for (e in listOf(epoch - 1, epoch, epoch + 1)) {
            val accepted = Presence.acceptTags(Presence.pairKey(b.priv, a.pub), e).map { Presence.key(it) }
            assertTrue("epoch $e", accepted.any { it in announced })
        }
        // A stranger's expected tags never match.
        val strangerAccepts = Presence.acceptTags(Presence.pairKey(c.priv, a.pub), epoch).map { Presence.key(it) }
        assertFalse(strangerAccepts.any { it in announced })
    }

    @Test
    fun tagsRotateEveryEpoch() {
        val k = Presence.pairKey(a.priv, b.pub)
        assertFalse(Presence.tag(k, 10).contentEquals(Presence.tag(k, 11)))
        assertEquals(Presence.TAG_BYTES, Presence.tag(k, 10).size)
    }

    @Test
    fun paddingHidesContactCount() {
        val one = Presence.pad(listOf(Presence.tag(Presence.pairKey(a.priv, b.pub), 1)))
        val none = Presence.pad(emptyList())
        assertEquals(Presence.TAG_BUCKET, one.size)
        assertEquals(Presence.TAG_BUCKET, none.size)
        val nine = Presence.pad(List(9) { Crypto.randomBytes(Presence.TAG_BYTES) })
        assertEquals(2 * Presence.TAG_BUCKET, nine.size)
    }

    @Test
    fun probeTagsRoundTripThroughWire() {
        val tags = Presence.pad(listOf(Presence.tag(Presence.pairKey(a.priv, b.pub), 5)))
        val probe = Probe(epoch = 5, nonce = Crypto.randomBytes(32), tags = Probe.joinTags(tags), open = false, relay = true)
        val decoded = Wire.decode(Wire.encode(Frame(t = FrameType.PROBE, probe = probe)))!!.probe!!
        assertEquals(tags.size, decoded.tagList().size)
        tags.forEachIndexed { i, t -> assertArrayEquals(t, decoded.tagList()[i]) }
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
}
