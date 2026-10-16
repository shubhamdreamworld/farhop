package app.farhop.audio

/**
 * The one rule every hardware control obeys (volume key, headset button,
 * notification button): **hold** transmits while held, a **tap** (shorter
 * than [TAP_MS]) latches the transmitter until the next tap or [LATCH_MS].
 *
 * Pure state machine so it can be unit-tested; the caller feeds key events
 * with timestamps and acts on the returned [Action]s. Thread-confined to
 * whoever calls it (the controller serialises on the main thread).
 */
class WalkieKeyLogic {
    enum class Action { START, STOP, NONE }

    private var downAt = -1L
    private var latchedAt = -1L
    private var transmitting = false

    val isTransmitting: Boolean get() = transmitting
    val isLatched: Boolean get() = latchedAt >= 0

    /** A key went down. Ignore auto-repeats before calling. */
    fun keyDown(now: Long): Action {
        if (downAt >= 0) return Action.NONE // already down (e.g. two controls at once)
        downAt = now
        if (transmitting && latchedAt >= 0) {
            // Second tap (or press) while latched: this press ends the transmission on release.
            return Action.NONE
        }
        transmitting = true
        return Action.START
    }

    fun keyUp(now: Long): Action {
        if (downAt < 0) return Action.NONE
        val held = now - downAt
        downAt = -1
        return when {
            !transmitting -> Action.NONE
            latchedAt >= 0 -> { latchedAt = -1; transmitting = false; Action.STOP } // the tap that ends a latch
            held < TAP_MS -> { latchedAt = now; Action.NONE } // short tap: keep going (latched)
            else -> { transmitting = false; Action.STOP }
        }
    }

    /** Toggle from a control that cannot hold (the notification button). */
    fun toggle(now: Long): Action {
        if (downAt >= 0) return Action.NONE
        return if (transmitting) {
            latchedAt = -1; transmitting = false; Action.STOP
        } else {
            transmitting = true; latchedAt = now; Action.START
        }
    }

    /** Call periodically: a latch older than [LATCH_MS] is cut off. */
    fun tick(now: Long): Action {
        if (transmitting && latchedAt >= 0 && now - latchedAt >= LATCH_MS) {
            latchedAt = -1; transmitting = false; downAt = -1
            return Action.STOP
        }
        return Action.NONE
    }

    /** The engine stopped by itself (link lost, mic error, channel busy): forget everything. */
    fun reset() {
        downAt = -1; latchedAt = -1; transmitting = false
    }

    companion object {
        const val TAP_MS = 400L
        const val LATCH_MS = 60_000L
    }
}
