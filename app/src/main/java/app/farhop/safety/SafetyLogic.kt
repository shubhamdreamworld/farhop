package app.farhop.safety

import kotlin.math.sqrt

/**
 * Notices a hard fall of the person carrying the phone, from the phone's own accelerometer:
 * a free fall (near 0 g), then within a second an impact (well above 1 g), then the phone
 * lying still. Only this sequence counts; walking, running, dropping the phone into a bag
 * and sitting down hard do not complete it. Nothing is recorded: samples are looked at and
 * forgotten. Pure Kotlin, fed with (time, x, y, z) in m/s², so it is unit-tested with traces.
 */
class FallDetector(
    private val freeFallG: Double = 0.45,
    private val minFreeFallMs: Long = 60,
    private val impactG: Double = 2.5,
    private val impactWindowMs: Long = 1_000,
    /** After the impact settles, the phone must stay this still for this long. */
    private val stillMs: Long = 2_000,
    private val settleMs: Long = 600,
    private val stillToleranceG: Double = 0.3,
) {
    private enum class Phase { IDLE, FALLING, FELL, IMPACT }
    private var phase = Phase.IDLE
    private var since = 0L
    private var impactAt = 0L

    /** True exactly once per fall, when the stillness after the impact has lasted [stillMs]. */
    fun onSample(tMs: Long, x: Float, y: Float, z: Float): Boolean {
        val g = sqrt((x * x + y * y + z * z).toDouble()) / EARTH
        when (phase) {
            Phase.IDLE -> if (g < freeFallG) { phase = Phase.FALLING; since = tMs }
            Phase.FALLING -> when {
                g < freeFallG -> if (tMs - since >= minFreeFallMs) phase = Phase.FELL
                else -> phase = Phase.IDLE // a blip, not a fall
            }
            Phase.FELL -> when {
                g >= impactG -> { phase = Phase.IMPACT; impactAt = tMs }
                tMs - since > impactWindowMs + minFreeFallMs -> phase = Phase.IDLE
            }
            Phase.IMPACT -> {
                val after = tMs - impactAt
                if (after > settleMs && kotlin.math.abs(g - 1.0) > stillToleranceG) {
                    // Moving again: the person got up (or it was a throw and a catch).
                    phase = if (g < freeFallG) Phase.FALLING.also { since = tMs } else Phase.IDLE
                } else if (after >= settleMs + stillMs) {
                    phase = Phase.IDLE
                    return true
                }
            }
        }
        return false
    }

    companion object {
        const val EARTH = 9.80665
    }
}

/** Why an alert goes to the chosen friends. */
enum class AlertReason(val note: String) {
    MISSED_CHECK_IN("Missed check-in: did not tap \"I'm OK\" in time"),
    POSSIBLE_FALL("Possible fall: did not answer \"Are you OK?\" for a minute"),
}

/**
 * The "I'm OK" timer as a state machine of the clock alone (the controller does the rest):
 * running → warning (the last [WARN_MS], the phone rings) → alert sent. "I'm OK" stops it at any
 * point; after an alert it also sends the all-clear.
 */
sealed interface SafetyState {
    data object Idle : SafetyState
    data class Counting(val reason: AlertReason, val startedAt: Long, val deadline: Long) : SafetyState
    data class Alerted(val reason: AlertReason, val at: Long, val sentTo: Int) : SafetyState
}

object SafetyClock {
    /** The phone starts ringing this long before an alert goes out. */
    const val WARN_MS = 60_000L
    /** "Are you OK?" after a fall waits this long before alerting. */
    const val FALL_GRACE_MS = 60_000L

    enum class Action { NONE, WARN, ALERT }

    fun action(s: SafetyState, now: Long, warned: Boolean): Action = when (s) {
        is SafetyState.Counting -> when {
            now >= s.deadline -> Action.ALERT
            !warned && now >= s.deadline - WARN_MS -> Action.WARN
            else -> Action.NONE
        }
        else -> Action.NONE
    }

    fun start(reason: AlertReason, now: Long, durationMs: Long) =
        SafetyState.Counting(reason, now, now + durationMs.coerceIn(MIN_MS, MAX_MS))

    fun extend(s: SafetyState, byMs: Long): SafetyState =
        if (s is SafetyState.Counting) s.copy(deadline = (s.deadline + byMs).coerceAtMost(s.startedAt + MAX_MS)) else s

    /** Shortest timer (also what the phone test uses) and longest (a long day out). */
    const val MIN_MS = 10_000L
    const val MAX_MS = 24L * 60 * 60 * 1000
}
