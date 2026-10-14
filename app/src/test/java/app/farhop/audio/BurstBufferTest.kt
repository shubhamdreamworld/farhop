package app.farhop.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BurstBufferTest {
    @Test
    fun bytesForMatchesPcm16Mono() {
        assertEquals(32_000, BurstBuffer.bytesFor(1_000, 16_000))
        assertEquals(1_920_000, BurstBuffer.bytesFor(Transcriber.MAX_BURST_MS, PttEngine.SAMPLE_RATE))
    }

    @Test
    fun appendsFramesInOrderAndGrows() {
        val b = BurstBuffer(capBytes = 10)
        assertTrue(b.append(byteArrayOf(1, 2, 3)))
        assertTrue(b.append(byteArrayOf(4, 5), 2))
        assertEquals(5, b.bytes)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), b.toByteArray())
        assertFalse(b.isFull)
    }

    @Test
    fun refusesFramesPastTheCapWithoutPartialWrites() {
        val b = BurstBuffer(capBytes = 6)
        assertTrue(b.append(byteArrayOf(1, 2, 3, 4)))
        assertFalse(b.append(byteArrayOf(5, 6, 7))) // would overflow: dropped whole
        assertEquals(4, b.bytes)
        assertTrue(b.append(byteArrayOf(5, 6)))
        assertTrue(b.isFull)
        assertFalse(b.append(byteArrayOf(9)))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6), b.toByteArray())
    }

    @Test
    fun durationCountsSamplesNotBytes() {
        val b = BurstBuffer(capBytes = 1 shl 20)
        b.append(ByteArray(PttEngine.FRAME_BYTES * 50)) // 50 × 20 ms
        assertEquals(1_000, b.durationMs(PttEngine.SAMPLE_RATE))
        b.clear()
        assertEquals(0, b.bytes)
        assertEquals(0, b.durationMs(PttEngine.SAMPLE_RATE))
    }

    @Test
    fun sixtySecondCapHoldsExactlySixtySecondsOfFrames() {
        val b = BurstBuffer(BurstBuffer.bytesFor(Transcriber.MAX_BURST_MS, PttEngine.SAMPLE_RATE))
        val frame = ByteArray(PttEngine.FRAME_BYTES)
        var accepted = 0
        while (b.append(frame)) accepted++
        assertEquals(Transcriber.MAX_BURST_MS / PttEngine.FRAME_MS, accepted)
        assertEquals(Transcriber.MAX_BURST_MS, b.durationMs(PttEngine.SAMPLE_RATE))
    }
}
