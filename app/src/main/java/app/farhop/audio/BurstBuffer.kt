package app.farhop.audio

/**
 * Keeps the PCM of one push-to-talk burst so it can be transcribed after the
 * button is released. Bounded: once [capBytes] is reached further frames are
 * dropped and [isFull] turns true, so a stuck button cannot grow the heap.
 */
class BurstBuffer(private val capBytes: Int) {
    private var data = ByteArray(minOf(capBytes, INITIAL_BYTES))
    private var size = 0

    val bytes: Int get() = size
    val isFull: Boolean get() = size >= capBytes

    /** Appends [len] bytes of [frame]. Returns false when the frame did not fit (buffer stays at the cap). */
    fun append(frame: ByteArray, len: Int = frame.size): Boolean {
        val n = minOf(len, frame.size)
        if (n <= 0) return true
        if (size + n > capBytes) return false
        if (size + n > data.size) data = data.copyOf(minOf(capBytes, maxOf(data.size * 2, size + n)))
        System.arraycopy(frame, 0, data, size, n)
        size += n
        return true
    }

    fun toByteArray(): ByteArray = data.copyOf(size)

    fun clear() {
        size = 0
    }

    /** Length of the buffered audio for PCM16 mono at [sampleRate]. */
    fun durationMs(sampleRate: Int): Int = (size / 2L * 1000L / sampleRate).toInt()

    companion object {
        private const val INITIAL_BYTES = 64 * 1024

        /** Bytes needed for [ms] of PCM16 mono at [sampleRate]. */
        fun bytesFor(ms: Int, sampleRate: Int): Int = (sampleRate.toLong() * ms / 1000L * 2L).toInt()
    }
}
