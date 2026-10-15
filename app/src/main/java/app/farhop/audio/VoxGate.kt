package app.farhop.audio

/**
 * Voice-activated transmit gate. Opens when a frame's level (0..1 RMS, see
 * [PttEngine]) crosses the threshold derived from [sensitivity] and stays open
 * for [hangoverMs] after the last loud frame so words are not chopped.
 *
 * Sensitivity 0..100: 0 needs a shout, 100 opens on a whisper. The mapping is
 * exponential because perceived loudness is.
 */
class VoxGate(sensitivity: Int, private val frameMs: Int = PttEngine.FRAME_MS, private val hangoverMs: Int = HANGOVER_MS) {
    var threshold: Float = thresholdFor(sensitivity)
        private set
    private var quietMs = 0
    private var open = false

    val isOpen: Boolean get() = open

    fun setSensitivity(sensitivity: Int) {
        threshold = thresholdFor(sensitivity)
    }

    /** Returns true when this frame should be transmitted. */
    fun feed(level: Float): Boolean {
        if (level >= threshold) {
            quietMs = 0
            open = true
        } else if (open) {
            quietMs += frameMs
            if (quietMs >= hangoverMs) open = false
        }
        return open
    }

    fun reset() {
        quietMs = 0; open = false
    }

    companion object {
        const val HANGOVER_MS = 700
        const val DEFAULT_SENSITIVITY = 50

        /** 0 → 0.5 (shout), 50 → ~0.11, 100 → 0.025 (whisper). */
        fun thresholdFor(sensitivity: Int): Float {
            val s = sensitivity.coerceIn(0, 100) / 100f
            return (0.5 * Math.pow(0.05, s.toDouble())).toFloat()
        }
    }
}
