package app.farhop.audio

/**
 * Keeps the last [capMs] of received PCM16 mono so the person can hear a
 * transmission again. A ring: once full, the oldest audio is overwritten.
 * One sample rate per recording; a new rate clears the buffer.
 */
class ReplayBuffer(private val capMs: Int = CAP_MS) {
    private var data = ByteArray(0)
    private var sampleRate = 0
    private var writePos = 0
    private var filled = 0

    val durationMs: Int get() = if (sampleRate == 0) 0 else (filled / 2L * 1000L / sampleRate).toInt()
    val rate: Int get() = sampleRate
    val isEmpty: Boolean get() = filled == 0

    /** Start a fresh recording (a new burst) at [rate]. */
    fun begin(rate: Int) {
        if (rate != sampleRate || data.isEmpty()) {
            sampleRate = rate
            data = ByteArray(BurstBuffer.bytesFor(capMs, rate))
        }
        writePos = 0
        filled = 0
    }

    fun append(pcm: ByteArray, len: Int = pcm.size) {
        if (data.isEmpty()) return
        var off = 0
        var n = len.coerceAtMost(pcm.size)
        if (n > data.size) { off = n - data.size; n = data.size } // only the tail can matter
        var i = 0
        while (i < n) {
            val chunk = minOf(n - i, data.size - writePos)
            System.arraycopy(pcm, off + i, data, writePos, chunk)
            writePos = (writePos + chunk) % data.size
            i += chunk
        }
        filled = minOf(filled + n, data.size)
    }

    /** The audio in playback order (oldest first). */
    fun toByteArray(): ByteArray {
        if (filled == 0) return ByteArray(0)
        val out = ByteArray(filled)
        if (filled < data.size) {
            System.arraycopy(data, 0, out, 0, filled)
        } else {
            val tail = data.size - writePos
            System.arraycopy(data, writePos, out, 0, tail)
            System.arraycopy(data, 0, out, tail, writePos)
        }
        return out
    }

    companion object {
        const val CAP_MS = 20_000
    }
}
