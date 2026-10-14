package app.farhop.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class OpusHeaderTest {
    @Test
    fun opusHeadMatchesRfc7845Layout() {
        val h = OpusHeader.opusHead()
        assertEquals(19, h.size)
        assertEquals("OpusHead", String(h, 0, 8, Charsets.US_ASCII))
        assertEquals(1, h[8].toInt()) // version
        assertEquals(1, h[9].toInt()) // channels
        assertEquals(312, le16(h, 10)) // pre-skip
        assertEquals(16_000, le32(h, 12)) // input sample rate
        assertEquals(0, le16(h, 16)) // output gain
        assertEquals(0, h[18].toInt()) // mapping family
    }

    @Test
    fun nanosAreLittleEndian64() {
        assertArrayEquals(
            byteArrayOf(0xA0.toByte(), 0x2E, 0x63, 0x00, 0, 0, 0, 0), // 6_500_000 = 0x632EA0
            OpusHeader.nanos(OpusHeader.PRE_SKIP_NS),
        )
        assertArrayEquals(
            byteArrayOf(0x00, 0xB4.toByte(), 0xC4.toByte(), 0x04, 0, 0, 0, 0), // 80_000_000 = 0x4C4B400
            OpusHeader.nanos(OpusHeader.SEEK_PREROLL_NS),
        )
    }

    private fun le16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    private fun le32(b: ByteArray, at: Int) = le16(b, at) or (le16(b, at + 2) shl 16)
}
