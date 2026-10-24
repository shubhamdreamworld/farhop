package app.farhop.mesh

import java.util.Calendar
import java.util.Locale
import java.util.Random
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * "Smart scanning": learns how long to rest between scan windows in the background tiers.
 *
 * Model: new phones show up as a Poisson process whose rate depends on the context: the power
 * tier (BACKGROUND or SAVER) and the time of day (six 4-hour slots). A window that scans and
 * then rests for T in total finds someone with probability 1 − e^(−rate·T), assuming a phone
 * that arrives during the rest is still around at the next scan. Each finished window is
 * evidence about the rate (Gamma posterior: exposure T, plus one arrival if it found anyone),
 * and every window length informs the same rate, so learning is fast.
 *
 * Decision: Thompson sampling. Draw a rate from the posterior, then pick the rest period that
 * maximises useful scanning: expected finds per hour minus [ENERGY_WEIGHT] per minute of
 * scanning per hour. Busy context → short rests; quiet context → long rests. Old evidence
 * decays, so a changed routine is picked up.
 *
 * ACTIVE, BALANCED and ULTRA are never touched: when the user is looking, charging, or the
 * battery is nearly empty, [PowerPolicy] decides alone. Pure Kotlin: tested without Android.
 */
class ScanLearner(
    state: String? = null,
    private val random: Random = Random(),
) {
    data class Choice(val tier: PowerPolicy.Tier, val slot: Int, val arm: Int, val schedule: PowerPolicy.Schedule)

    /** Gamma(shape, rate) posterior over arrivals per second, per (tier, slot). */
    private val shape = DoubleArray(TIERS.size * SLOTS) { PRIOR_SHAPE }
    private val rateParam = DoubleArray(TIERS.size * SLOTS) { PRIOR_EXPOSURE_S }

    init { state?.let { restore(it) } }

    fun handles(tier: PowerPolicy.Tier) = tier in TIERS

    fun choose(tier: PowerPolicy.Tier, now: Long = System.currentTimeMillis()): Choice? {
        val t = TIERS.indexOf(tier).takeIf { it >= 0 } ?: return null
        val slot = slotOf(now)
        val i = t * SLOTS + slot
        val arrivalsPerSecond = sampleGamma(shape[i]) / rateParam[i]
        val best = bestArm(t, arrivalsPerSecond)
        return Choice(tier, slot, best, PowerPolicy.Schedule(ON_MS[t], OFF_MS[t][best]))
    }

    /**
     * One scan window finished. [exposureMs] is how long phones had to show up unseen: the rest
     * *before* this scan plus the scan itself. [found]: discovery saw any phone in the scan.
     */
    fun observe(tier: PowerPolicy.Tier, slot: Int, exposureMs: Long, found: Boolean) {
        val t = TIERS.indexOf(tier).takeIf { it >= 0 } ?: return
        if (exposureMs <= 0 || slot !in 0 until SLOTS) return
        val i = t * SLOTS + slot
        // Forget a little first, so new routines win over old habits.
        shape[i] = PRIOR_SHAPE + (shape[i] - PRIOR_SHAPE) * DECAY
        rateParam[i] = PRIOR_EXPOSURE_S + (rateParam[i] - PRIOR_EXPOSURE_S) * DECAY
        rateParam[i] += exposureMs / 1000.0
        if (found) shape[i] += 1.0
    }

    /** Convenience for simulations: the window's own rest + scan as the exposure. */
    fun update(choice: Choice, found: Boolean) =
        observe(choice.tier, choice.slot, choice.schedule.onMs + choice.schedule.offMs, found)

    /** Posterior mean arrivals per hour in this context (for display and tests). */
    fun arrivalsPerHour(tier: PowerPolicy.Tier, slot: Int): Double {
        val t = TIERS.indexOf(tier).takeIf { it >= 0 } ?: return 0.0
        val i = t * SLOTS + slot
        return shape[i] / rateParam[i] * 3600.0
    }

    /** The rest period the policy would pick at the posterior mean (no exploration). */
    fun preferredOffMs(tier: PowerPolicy.Tier, slot: Int): Long {
        val t = TIERS.indexOf(tier).takeIf { it >= 0 } ?: return 0
        val i = t * SLOTS + slot
        return OFF_MS[t][bestArm(t, shape[i] / rateParam[i])]
    }

    private fun bestArm(t: Int, arrivalsPerSecond: Double): Int {
        var best = 0
        var bestUtility = Double.NEGATIVE_INFINITY
        for (a in 0 until ARMS) {
            val period = (ON_MS[t] + OFF_MS[t][a]) / 1000.0
            val p = 1 - exp(-arrivalsPerSecond * period)
            val u = utility(p, ON_MS[t], OFF_MS[t][a], ENERGY_WEIGHT[t])
            if (u > bestUtility) { bestUtility = u; best = a }
        }
        return best
    }

    /** Compact text form for persistence: "shape,rate;shape,rate;..." */
    fun save(): String = shape.indices.joinToString(";") { "%.4f,%.2f".format(Locale.ROOT, shape[it], rateParam[it]) }

    private fun restore(s: String) {
        val parts = s.split(';')
        if (parts.size != shape.size) return // layout changed: start fresh rather than misread
        val parsed = parts.map { p -> p.split(',').mapNotNull { it.toDoubleOrNull() } }
        if (parsed.any { it.size != 2 || it[0] < PRIOR_SHAPE || it[1] < PRIOR_EXPOSURE_S }) return
        parsed.forEachIndexed { i, (a, b) -> shape[i] = a; rateParam[i] = b }
    }

    /** Gamma(shape, 1) by Marsaglia–Tsang; seeded [random] keeps tests deterministic. */
    private fun sampleGamma(k: Double): Double {
        if (k < 1.0) return sampleGamma(k + 1.0) * Math.pow(random.nextDouble(), 1.0 / k)
        val d = k - 1.0 / 3.0
        val c = 1.0 / sqrt(9.0 * d)
        while (true) {
            var x: Double
            var v: Double
            do { x = random.nextGaussian(); v = 1.0 + c * x } while (v <= 0)
            v *= v * v
            val u = random.nextDouble()
            if (u < 1 - 0.0331 * x * x * x * x) return d * v
            if (ln(u) < 0.5 * x * x + d * (1 - v + ln(v))) return d * v
        }
    }

    companion object {
        val TIERS = listOf(PowerPolicy.Tier.BACKGROUND, PowerPolicy.Tier.SAVER)
        const val SLOTS = 6
        const val ARMS = 5

        /** Scan length per tier (kept from [PowerPolicy]); only the rest period is learned. */
        val ON_MS = longArrayOf(3_000, 3_000)

        /** Candidate rest periods. Index 1 is the fixed policy's base value for that tier. */
        val OFF_MS = arrayOf(
            longArrayOf(15_000, 27_000, 45_000, 90_000, 180_000),
            longArrayOf(30_000, 57_000, 120_000, 240_000, 300_000),
        )

        /**
         * Finds per hour that one minute of scanning per hour is worth giving up. Higher in
         * SAVER, where a found phone must be worth more battery. The policy's main knob, and an
         * explicit research parameter.
         */
        val ENERGY_WEIGHT = doubleArrayOf(0.25, 1.0)

        /** Prior: about one new phone per 10 minutes, worth 10 minutes of evidence. */
        const val PRIOR_SHAPE = 1.0
        const val PRIOR_EXPOSURE_S = 600.0

        /** Per-window forgetting; ~1/(1−DECAY) = 200 windows of memory per context. */
        const val DECAY = 0.995

        fun slotOf(now: Long): Int = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY) / (24 / SLOTS)

        /** Expected finds per hour minus the cost of the scanning it takes. */
        fun utility(findProbability: Double, onMs: Long, offMs: Long, energyWeight: Double): Double {
            val windowsPerHour = 3_600_000.0 / (onMs + offMs)
            val scanMinutesPerHour = windowsPerHour * onMs / 60_000.0
            return findProbability * windowsPerHour - energyWeight * scanMinutesPerHour
        }
    }
}
