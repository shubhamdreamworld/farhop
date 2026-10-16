package app.farhop.audio

/**
 * Link quality as 0..4 bars for the Walkie screen, from what we can actually
 * observe: sequence gaps in the last received burst (frames lost in flight)
 * and how long ago we last heard anything. There is no RSSI on a Nearby link.
 */
class LinkQuality {
    private var expectedSeq = -1L
    private var received = 0
    private var lost = 0
    @Volatile private var lastHeardAt = 0L
    @Volatile private var lastLossRatio = 0f

    /** Feed every frame of a burst in arrival order; [first] resets the counters. */
    fun onFrame(seq: Long, first: Boolean, now: Long) {
        if (first || expectedSeq < 0) {
            expectedSeq = seq; received = 0; lost = 0
        }
        if (seq > expectedSeq) lost += (seq - expectedSeq).toInt().coerceAtMost(200)
        expectedSeq = seq + 1
        received++
        lastHeardAt = now
        lastLossRatio = if (received + lost == 0) 0f else lost.toFloat() / (received + lost)
    }

    /** True when any frame has arrived within [FRESH_MS]. */
    fun fresh(now: Long): Boolean = lastHeardAt > 0 && now - lastHeardAt < FRESH_MS

    /**
     * Bars for the UI. A link that is up but never carried voice is a solid
     * 3 (we cannot tell better); a link that just carried voice is rated by
     * loss: <2 % → 4, <8 % → 3, <20 % → 2, else 1. No link → 0.
     */
    fun bars(linked: Boolean, now: Long): Int {
        if (!linked) return 0
        if (!fresh(now)) return 3
        return when {
            lastLossRatio < 0.02f -> 4
            lastLossRatio < 0.08f -> 3
            lastLossRatio < 0.20f -> 2
            else -> 1
        }
    }

    companion object {
        const val FRESH_MS = 30_000L
    }
}
