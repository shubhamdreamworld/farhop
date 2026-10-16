package app.farhop.audio

import app.farhop.audio.WalkieKeyLogic.Action
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WalkieKeyLogicTest {
    @Test
    fun holdTransmitsWhileHeld() {
        val k = WalkieKeyLogic()
        assertEquals(Action.START, k.keyDown(0))
        assertEquals(Action.STOP, k.keyUp(1_000))
        assertFalse(k.isTransmitting)
    }

    @Test
    fun tapLatchesUntilNextTap() {
        val k = WalkieKeyLogic()
        assertEquals(Action.START, k.keyDown(0))
        assertEquals(Action.NONE, k.keyUp(100))
        assertTrue(k.isLatched)
        assertTrue(k.isTransmitting)
        assertEquals(Action.NONE, k.keyDown(5_000))
        assertEquals(Action.STOP, k.keyUp(5_050))
        assertFalse(k.isTransmitting)
        assertFalse(k.isLatched)
    }

    @Test
    fun latchCutsOffAfterSixtySeconds() {
        val k = WalkieKeyLogic()
        k.keyDown(0); k.keyUp(50)
        assertEquals(Action.NONE, k.tick(30_000))
        assertEquals(Action.NONE, k.tick(50 + WalkieKeyLogic.LATCH_MS - 1))
        assertEquals(Action.STOP, k.tick(50 + WalkieKeyLogic.LATCH_MS))
        assertFalse(k.isTransmitting)
        // The next tap starts again cleanly.
        assertEquals(Action.START, k.keyDown(70_000))
    }

    @Test
    fun autoRepeatAndStrayUpsAreIgnored() {
        val k = WalkieKeyLogic()
        assertEquals(Action.NONE, k.keyUp(0)) // up without down
        assertEquals(Action.START, k.keyDown(10))
        assertEquals(Action.NONE, k.keyDown(20)) // second down while held
        assertEquals(Action.STOP, k.keyUp(1_000))
    }

    @Test
    fun toggleFromNotification() {
        val k = WalkieKeyLogic()
        assertEquals(Action.START, k.toggle(0))
        assertTrue(k.isLatched)
        assertEquals(Action.STOP, k.toggle(1_000))
        assertEquals(Action.START, k.toggle(2_000))
        assertEquals(Action.STOP, k.tick(2_000 + WalkieKeyLogic.LATCH_MS))
    }

    @Test
    fun resetAfterEngineStoppedByItself() {
        val k = WalkieKeyLogic()
        k.keyDown(0); k.keyUp(50)
        k.reset()
        assertFalse(k.isTransmitting)
        assertEquals(Action.START, k.keyDown(100))
    }
}

class VoxGateTest {
    @Test
    fun thresholdIsMonotonic() {
        assertTrue(VoxGate.thresholdFor(0) > VoxGate.thresholdFor(50))
        assertTrue(VoxGate.thresholdFor(50) > VoxGate.thresholdFor(100))
        assertEquals(0.5f, VoxGate.thresholdFor(0), 1e-6f)
        assertEquals(0.025f, VoxGate.thresholdFor(100), 1e-4f)
    }

    @Test
    fun opensOnSpeechAndHangsOver() {
        val g = VoxGate(50, frameMs = 20, hangoverMs = 100)
        assertFalse(g.feed(0.01f))
        assertTrue(g.feed(0.5f))
        // 100 ms of silence keeps it open, then it closes.
        repeat(4) { assertTrue(g.feed(0f)) }
        assertFalse(g.feed(0f))
        assertFalse(g.isOpen)
    }

    @Test
    fun speechResetsHangover() {
        val g = VoxGate(50, frameMs = 20, hangoverMs = 60)
        g.feed(0.5f)
        g.feed(0f); g.feed(0f)
        g.feed(0.5f)
        g.feed(0f); g.feed(0f)
        assertTrue(g.isOpen)
        g.feed(0f)
        assertFalse(g.isOpen)
    }
}

class ReplayBufferTest {
    private fun pcm(n: Int, start: Int = 0) = ByteArray(n) { (start + it).toByte() }

    @Test
    fun keepsEverythingWhenShort() {
        val r = ReplayBuffer(capMs = 1_000)
        r.begin(1_000) // 1 kHz → 2000 bytes per second
        r.append(pcm(100))
        assertArrayEquals(pcm(100), r.toByteArray())
        assertEquals(50, r.durationMs)
    }

    @Test
    fun keepsOnlyTheTailWhenLong() {
        val r = ReplayBuffer(capMs = 10)
        r.begin(1_000) // cap = 20 bytes
        r.append(pcm(15))
        r.append(pcm(15, start = 15))
        val out = r.toByteArray()
        assertEquals(20, out.size)
        assertArrayEquals(pcm(20, start = 10), out)
        assertEquals(10, r.durationMs)
    }

    @Test
    fun oversizedChunkKeepsItsTail() {
        val r = ReplayBuffer(capMs = 10)
        r.begin(1_000)
        r.append(pcm(50))
        assertArrayEquals(pcm(20, start = 30), r.toByteArray())
    }

    @Test
    fun beginClearsOldAudio() {
        val r = ReplayBuffer(capMs = 1_000)
        r.begin(1_000); r.append(pcm(10))
        r.begin(1_000)
        assertTrue(r.isEmpty)
        r.begin(2_000); r.append(pcm(4))
        assertEquals(1, r.durationMs)
    }
}

class LinkQualityTest {
    @Test
    fun noLinkIsZeroAndUnheardLinkIsThree() {
        val q = LinkQuality()
        assertEquals(0, q.bars(linked = false, now = 0))
        assertEquals(3, q.bars(linked = true, now = 0))
    }

    @Test
    fun cleanBurstIsFourBars() {
        val q = LinkQuality()
        for (s in 0L until 100L) q.onFrame(s, first = s == 0L, now = 1_000 + s)
        assertEquals(4, q.bars(linked = true, now = 2_000))
    }

    @Test
    fun lossLowersBars() {
        val q = LinkQuality()
        var seq = 0L
        q.onFrame(seq++, first = true, now = 1_000)
        repeat(90) { q.onFrame(seq++, first = false, now = 1_000) }
        seq += 10 // ten frames never arrived
        q.onFrame(seq, first = false, now = 1_000)
        assertEquals(2, q.bars(linked = true, now = 1_000))
    }

    @Test
    fun staleBurstFallsBackToThree() {
        val q = LinkQuality()
        q.onFrame(0, first = true, now = 1_000)
        q.onFrame(5, first = false, now = 1_000) // 80 % loss
        assertEquals(1, q.bars(linked = true, now = 1_000))
        assertEquals(3, q.bars(linked = true, now = 1_000 + LinkQuality.FRESH_MS + 1))
    }
}
