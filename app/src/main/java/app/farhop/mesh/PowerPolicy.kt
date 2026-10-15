package app.farhop.mesh

import app.farhop.data.PowerMode

/**
 * Battery policy. The only expensive thing a mesh phone does continuously is
 * *scan*; advertising costs almost nothing and links are short. So the policy
 * is a scan duty cycle chosen from battery level, charging, screen and
 * foreground state, stretched eDiscovery-style while nobody is around and
 * reset the moment a peer appears. Pure functions: tested without Android.
 *
 * Numbers follow the research report (docs/research): continuous only while
 * the user is looking or the phone is charging; 10 s/20 s on screen;
 * 3 s/27 s in the background growing to 2 min; 3 s/57 s under 20 % growing to
 * 5 min; advertising only under 10 %.
 */
object PowerPolicy {

    enum class Tier { ACTIVE, BALANCED, BACKGROUND, SAVER, ULTRA }

    data class Inputs(
        val batteryPercent: Int,
        val charging: Boolean,
        val screenOn: Boolean,
        val foreground: Boolean,
        val mode: Int = PowerMode.AUTO,
        /** User-forced "reachable now" for a limited time, e.g. while waiting for someone. */
        val boostUntil: Long = 0,
        val now: Long = System.currentTimeMillis(),
    )

    /** Scan [onMs] then rest [offMs]; onMs = 0 means advertise only; offMs = 0 means continuous. */
    data class Schedule(val onMs: Long, val offMs: Long) {
        val continuous: Boolean get() = offMs == 0L
        val advertiseOnly: Boolean get() = onMs == 0L
    }

    fun tier(i: Inputs): Tier {
        if (i.mode == PowerMode.REACHABLE || i.boostUntil > i.now || i.charging) return Tier.ACTIVE
        if (i.mode == PowerMode.SAVER) return if (i.batteryPercent <= ULTRA_PERCENT) Tier.ULTRA else Tier.SAVER
        return when {
            i.batteryPercent <= ULTRA_PERCENT -> Tier.ULTRA
            i.batteryPercent <= SAVER_PERCENT -> Tier.SAVER
            i.foreground && i.screenOn -> Tier.ACTIVE
            i.screenOn -> Tier.BALANCED
            else -> Tier.BACKGROUND
        }
    }

    /**
     * [emptyCycles] = consecutive scan windows that found nobody. After two,
     * the rest period grows ×1.5 per cycle up to the tier's cap; any discovery
     * resets it. Never touches advertising, so a phone that *is* scanning can
     * still find us.
     */
    fun schedule(tier: Tier, emptyCycles: Int): Schedule = when (tier) {
        Tier.ACTIVE -> Schedule(onMs = 10_000, offMs = 0)
        Tier.BALANCED -> Schedule(onMs = 10_000, offMs = 20_000)
        Tier.BACKGROUND -> Schedule(onMs = 3_000, offMs = stretch(27_000, emptyCycles, cap = 120_000))
        Tier.SAVER -> Schedule(onMs = 3_000, offMs = stretch(57_000, emptyCycles, cap = 300_000))
        Tier.ULTRA -> Schedule(onMs = 0, offMs = 300_000)
    }

    /** ±10 % jitter so phones on the same schedule do not lock into missing each other. */
    fun jitter(ms: Long, random: Double): Long = (ms * (0.9 + 0.2 * random)).toLong()

    private fun stretch(base: Long, emptyCycles: Int, cap: Long): Long {
        if (emptyCycles < 2) return base
        var v = base.toDouble()
        repeat((emptyCycles - 1).coerceAtMost(8)) { v *= 1.5 }
        return v.toLong().coerceAtMost(cap)
    }

    const val SAVER_PERCENT = 20
    const val ULTRA_PERCENT = 10
    const val BOOST_MS = 10L * 60 * 1000
}
