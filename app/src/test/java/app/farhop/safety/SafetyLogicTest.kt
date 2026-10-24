package app.farhop.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** Fall detection on synthetic accelerometer traces (50 Hz), and the check-in clock. */
class SafetyLogicTest {
    private val g = FallDetector.EARTH.toFloat()
    private val rnd = Random(1)

    /** Feeds [gs] (magnitudes in g, one per 20 ms, along z with a little noise); counts detections. */
    private fun run(d: FallDetector, gs: List<Double>, t0: Long = 0): Int {
        var n = 0
        gs.forEachIndexed { i, v ->
            val noise = (rnd.nextDouble() - 0.5) * 0.04
            if (d.onSample(t0 + i * 20L, 0.02f * g, 0.01f * g, ((v + noise) * g).toFloat())) n++
        }
        return n
    }

    private fun hold(gv: Double, ms: Int) = List(ms / 20) { gv }

    @Test
    fun aFallThenStillnessIsDetectedOnce() {
        val trace = hold(1.0, 1_000) + hold(0.15, 300) + hold(3.8, 60) + listOf(1.6, 0.6, 1.3, 0.9) + hold(1.0, 3_000)
        assertEquals(1, run(FallDetector(), trace))
    }

    @Test
    fun walkingRunningAndSittingDownAreNotFalls() {
        val walk = List(500) { 1.0 + 0.6 * sin(2 * PI * it / 25) } // 2 Hz, 0.4..1.6 g
        assertEquals(0, run(FallDetector(), walk))
        val run = List(500) { 1.0 + 1.6 * sin(2 * PI * it / 17) } // hard running: dips near 0 g and spikes, but never lies still
        assertEquals(0, run(FallDetector(), run))
        val sitDown = hold(1.0, 500) + hold(0.7, 200) + hold(2.0, 60) + hold(1.0, 3_000) // no free fall, a soft landing
        assertEquals(0, run(FallDetector(), sitDown))
    }

    @Test
    fun aDropThatIsPickedUpOrABlipIsNotAFall() {
        val pickedUp = hold(1.0, 500) + hold(0.1, 300) + hold(3.5, 60) + hold(1.0, 700) + List(150) { 1.0 + 0.7 * sin(2 * PI * it / 20) }
        assertEquals(0, run(FallDetector(), pickedUp))
        val blip = hold(1.0, 500) + hold(0.2, 20) + hold(3.0, 40) + hold(1.0, 3_000) // 20 ms below the free-fall line
        assertEquals(0, run(FallDetector(), blip))
        val noImpact = hold(1.0, 500) + hold(0.1, 300) + hold(1.0, 3_000) // caught in the air
        assertEquals(0, run(FallDetector(), noImpact))
    }

    @Test
    fun checkInClockWarnsOnceThenAlerts() {
        val t = 1_000_000L
        val s = SafetyClock.start(AlertReason.MISSED_CHECK_IN, t, 30 * 60_000L)
        assertEquals(t + 30 * 60_000L, s.deadline)
        assertEquals(SafetyClock.Action.NONE, SafetyClock.action(s, t + 10_000, warned = false))
        assertEquals(SafetyClock.Action.WARN, SafetyClock.action(s, s.deadline - SafetyClock.WARN_MS, warned = false))
        assertEquals(SafetyClock.Action.NONE, SafetyClock.action(s, s.deadline - 1_000, warned = true))
        assertEquals(SafetyClock.Action.ALERT, SafetyClock.action(s, s.deadline, warned = true))
        assertEquals(SafetyClock.Action.NONE, SafetyClock.action(SafetyState.Idle, s.deadline, warned = false))
        assertEquals(SafetyClock.Action.NONE, SafetyClock.action(SafetyState.Alerted(AlertReason.MISSED_CHECK_IN, t, 1), s.deadline + 1, warned = true))
    }

    @Test
    fun timersStayWithinBounds() {
        val t = 5_000L
        assertEquals(t + SafetyClock.MIN_MS, SafetyClock.start(AlertReason.MISSED_CHECK_IN, t, 1).deadline)
        assertEquals(t + SafetyClock.MAX_MS, SafetyClock.start(AlertReason.MISSED_CHECK_IN, t, Long.MAX_VALUE / 2).deadline)
        val s = SafetyClock.start(AlertReason.MISSED_CHECK_IN, t, 60 * 60_000L)
        val e = SafetyClock.extend(s, 30 * 60_000L) as SafetyState.Counting
        assertEquals(s.deadline + 30 * 60_000L, e.deadline)
        assertEquals(t + SafetyClock.MAX_MS, (SafetyClock.extend(s, SafetyClock.MAX_MS * 2) as SafetyState.Counting).deadline)
        assertTrue(SafetyClock.extend(SafetyState.Idle, 1000) is SafetyState.Idle)
        assertFalse(AlertReason.POSSIBLE_FALL.note.isBlank())
    }
}
