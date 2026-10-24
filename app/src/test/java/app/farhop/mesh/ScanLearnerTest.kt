package app.farhop.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.exp

class ScanLearnerTest {
    private val tier = PowerPolicy.Tier.BACKGROUND
    private val now = 1_792_850_000_000L
    private val slot = ScanLearner.slotOf(now)
    private val offs = ScanLearner.OFF_MS[0]

    /** Simulates [n] windows in a world where new phones arrive [perHour] times an hour. */
    private fun train(learner: ScanLearner, n: Int, perHour: Double, rng: Random): IntArray {
        val picks = IntArray(ScanLearner.ARMS)
        repeat(n) {
            val c = learner.choose(tier, now)!!
            picks[c.arm]++
            val seconds = (c.schedule.onMs + c.schedule.offMs) / 1000.0
            learner.update(c, rng.nextDouble() < 1 - exp(-perHour / 3600.0 * seconds))
        }
        return picks
    }

    @Test
    fun nobodyAroundLearnsToRestLongest() {
        val learner = ScanLearner(random = Random(1))
        train(learner, 300, perHour = 0.0, rng = Random(2))
        assertEquals(offs.last(), learner.preferredOffMs(tier, slot))
        assertTrue(learner.arrivalsPerHour(tier, slot) < 1.0)
    }

    @Test
    fun busyPlaceLearnsToScanOften() {
        val learner = ScanLearner(random = Random(3))
        val picks = train(learner, 300, perHour = 180.0, rng = Random(4)) // a new phone every 20 s
        assertEquals(offs.first(), learner.preferredOffMs(tier, slot))
        assertEquals(0, picks.indices.maxBy { picks[it] })
    }

    @Test
    fun moderateTrafficPicksSomethingInBetween() {
        val learner = ScanLearner(random = Random(5))
        train(learner, 300, perHour = 6.0, rng = Random(6)) // a new phone every 10 minutes
        val off = learner.preferredOffMs(tier, slot)
        assertTrue("picked $off", off > offs.first() && off < offs.last())
        assertEquals(6.0, learner.arrivalsPerHour(tier, slot), 3.0)
    }

    @Test
    fun onlyBackgroundTiersAreLearned() {
        val learner = ScanLearner(random = Random(7))
        assertNull(learner.choose(PowerPolicy.Tier.ACTIVE, now))
        assertNull(learner.choose(PowerPolicy.Tier.BALANCED, now))
        assertNull(learner.choose(PowerPolicy.Tier.ULTRA, now))
        assertTrue(learner.choose(PowerPolicy.Tier.SAVER, now)!!.schedule.onMs > 0)
    }

    @Test
    fun stateSurvivesSaveAndRestore() {
        val learner = ScanLearner(random = Random(8))
        train(learner, 100, perHour = 30.0, rng = Random(9))
        val restored = ScanLearner(learner.save(), Random(8))
        assertEquals(learner.arrivalsPerHour(tier, slot), restored.arrivalsPerHour(tier, slot), 0.05)
        assertEquals(learner.preferredOffMs(tier, slot), restored.preferredOffMs(tier, slot))
    }

    @Test
    fun corruptStateStartsFromThePrior() {
        val learner = ScanLearner("garbage", Random(10))
        assertEquals(6.0, learner.arrivalsPerHour(tier, 0), 1e-9)
    }

    @Test
    fun utilityRewardsFindsAndChargesScanning() {
        assertTrue(ScanLearner.utility(0.8, 3_000, 15_000, 0.25) > ScanLearner.utility(0.8, 3_000, 180_000, 0.25))
        assertTrue(ScanLearner.utility(0.0, 3_000, 15_000, 0.25) < ScanLearner.utility(0.0, 3_000, 180_000, 0.25))
    }
}
