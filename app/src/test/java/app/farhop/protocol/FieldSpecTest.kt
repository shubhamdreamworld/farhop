package app.farhop.protocol

import app.farhop.identity.LocalIdentity
import app.farhop.security.Crypto
import app.farhop.sos.Locator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FieldSpecTest {

    private fun identity(name: String): LocalIdentity {
        val s = Crypto.generateSign(); val d = Crypto.generateDh(); val k = Crypto.Kem.generate()
        return LocalIdentity(name, s.priv, s.pub, d.priv, d.pub, k.priv, k.pub, 0L)
    }

    private val alice = identity("Alice")

    @Test
    fun channelKeyIsTheSameOnBothSidesAndCaseInsensitiveName() {
        assertArrayEquals(ChannelCodec.key("BaseCamp", "sunrise"), ChannelCodec.key("basecamp ", "sunrise"))
        assertFalse(ChannelCodec.key("basecamp", "sunrise").contentEquals(ChannelCodec.key("basecamp", "sunset")))
        assertEquals(ChannelCodec.ID_BYTES, ChannelCodec.id(ChannelCodec.universalKey).size)
    }

    @Test
    fun channelBundleOpensForMembersAndVerifiesForRelays() {
        val key = ChannelCodec.key("medical", "red-cross-7")
        val b = ChannelCodec.seal(alice, key, BundleKind.CHANNEL, Payload(senderSignPub = alice.signPub, senderName = "Alice", text = "Need bandages at tent 4"), 60_000, 7, 4)
        assertTrue(ChannelCodec.isChannel(b))
        assertTrue(BundleCodec.verifyForRelay(b))
        assertTrue(BundleCodec.isWellFormed(b))
        assertEquals("Need bandages at tent 4", ChannelCodec.open(b, key)!!.text)
        // Wrong passphrase: nothing.
        assertNull(ChannelCodec.open(b, ChannelCodec.key("medical", "wrong")))
        // Tampered ciphertext: relays reject it (signature) and members cannot open it.
        val ct = b.ct.copyOf().also { it[3] = (it[3].toInt() xor 1).toByte() }
        val bad = Bundle(b.h, b.hops, b.copies, b.eph, ct, b.sig)
        assertFalse(BundleCodec.verifyForRelay(bad))
        assertNull(ChannelCodec.open(bad, key))
        // A normal sealed bundle is not a channel bundle.
        val normal = BundleCodec.seal(alice, alice.signPub, alice.dhPub, BundleKind.TEXT, Payload(alice.signPub, "a", "x"), 1000, 1, 1)!!
        assertFalse(ChannelCodec.isChannel(normal))
        assertNull(ChannelCodec.open(normal, key))
    }

    @Test
    fun universalSosChannelIsReadableByAnyone() {
        val body = SosBody(lat = 28.6, lon = 77.2, accuracyM = 12, battery = 41, note = "fell, ankle", at = 1_700_000_000_000L)
        val b = ChannelCodec.seal(alice, ChannelCodec.universalKey, BundleKind.SOS, Payload(alice.signPub, "Alice", sos = body), 60_000, BundleCodec.MAX_HOPS_CAP, BundleCodec.MAX_COPIES)
        val p = ChannelCodec.open(b, ChannelCodec.universalKey)
        assertNotNull(p)
        assertEquals(41, p!!.sos!!.battery)
        assertEquals(0, BundleKind.priority(b.h.kind))
        assertTrue(BundleKind.priority(BundleKind.MEDIA_CHUNK) > BundleKind.priority(BundleKind.TEXT))
        assertTrue(BundleKind.priority(BundleKind.TEXT) > BundleKind.priority(BundleKind.SOS))
    }

    @Test
    fun ackCarriesHopCountAndWaypointSurvivesTheWire() {
        val w = Waypoint(51.5, -0.12, 8, "Meet at the bridge", 1, 1_700_000_000_000L)
        val p = Wire.decodePayload(Wire.encodePayload(Payload(alice.signPub, "Alice", hops = 3, waypoint = w)))!!
        assertEquals(3, p.hops)
        assertEquals("Meet at the bridge", p.waypoint!!.label)
        assertEquals(51.5, p.waypoint!!.lat, 1e-9)
    }

    @Test
    fun compassMaths() {
        // Nelson's Column to Big Ben: about 1.0 km, roughly south.
        val d = Locator.distanceM(51.5080, -0.1281, 51.5007, -0.1246)
        assertTrue("distance $d", d in 800.0..900.0)
        val b = Locator.bearingDeg(51.5080, -0.1281, 51.5007, -0.1246)
        assertTrue("bearing $b", b in 150.0..175.0)
        assertEquals("ahead", Locator.describeRelative(10.0))
        assertEquals("to your right", Locator.describeRelative(90.0))
        assertEquals("behind you", Locator.describeRelative(180.0))
        assertEquals("ahead, to your left", Locator.describeRelative(-30.0))
        assertEquals("850 m", Locator.describeDistance(850.0))
        assertEquals("2.3 km", Locator.describeDistance(2300.0))
    }
}
