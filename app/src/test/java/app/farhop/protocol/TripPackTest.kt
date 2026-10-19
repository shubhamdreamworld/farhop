package app.farhop.protocol

import app.farhop.security.Crypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripPackTest {
    private fun member(i: Int) = MemberCard("Member $i", Crypto.generateSign().pub, Crypto.generateDh().pub, Crypto.randomBytes(32))

    @Test
    fun roundTripsAndFitsOneQr() {
        val p = TripPack(
            name = "Annapurna base camp",
            channels = listOf(TripPack.Channel("basecamp", "sunrise-2026", 72), TripPack.Channel("medical", "red cross", 72)),
            groups = listOf(TripPack.Group(Crypto.randomBytes(16), "Team A", Crypto.randomBytes(16), List(12) { member(it) })),
            star = List(3) { Crypto.randomBytes(16).joinToString("") { "%02x".format(it) } },
            shareLocation = true, sosListen = true, nightMode = null,
        )
        val bytes = TripPack.encode(p)
        assertTrue("pack is ${bytes.size} bytes", bytes.size <= TripPack.MAX_BYTES)
        val back = TripPack.decode(bytes)
        assertNotNull(back)
        assertEquals("Annapurna base camp", back!!.name)
        assertEquals(2, back.channels.size)
        assertEquals("sunrise-2026", back.channels[0].passphrase)
        assertEquals(12, back.groups[0].members.size)
        assertEquals(p.groups[0].members[5].signPub.toList(), back.groups[0].members[5].signPub.toList())
        assertEquals(true, back.shareLocation)
        assertNull(back.nightMode)
    }

    @Test
    fun rejectsGarbageAndInsanePacks() {
        assertNull(TripPack.decode(ByteArray(0)))
        assertNull(TripPack.decode(byteArrayOf(1, 2, 3, 4, 5)))
        val bad = TripPack(name = "", channels = listOf(TripPack.Channel("x", "ab", 1)))
        assertNull(TripPack.decode(TripPack.encode(bad)))
        val badKey = TripPack(name = "ok", groups = listOf(TripPack.Group(Crypto.randomBytes(16), "g", Crypto.randomBytes(16), listOf(MemberCard("m", ByteArray(5), ByteArray(32))))))
        assertNull(TripPack.decode(TripPack.encode(badKey)))
    }
}
