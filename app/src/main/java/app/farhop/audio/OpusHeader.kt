package app.farhop.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Codec-specific data the Android Opus decoder needs (pure Kotlin so it can be
 * unit-tested without a device). Layout follows RFC 7845 section 5.1.
 */
object OpusHeader {
    const val SAMPLE_RATE = 16_000
    const val CHANNELS = 1

    /** Samples (at 48 kHz) the decoder discards at the start of a stream: the encoder's lookahead. */
    const val PRE_SKIP_SAMPLES = 312
    const val PRE_SKIP_NS = 6_500_000L
    const val SEEK_PREROLL_NS = 80_000_000L

    /** csd-0: the 19-byte OpusHead. */
    fun opusHead(): ByteArray = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("OpusHead".toByteArray(Charsets.US_ASCII))
        put(1) // version
        put(CHANNELS.toByte())
        putShort(PRE_SKIP_SAMPLES.toShort())
        putInt(SAMPLE_RATE) // original input sample rate, informational
        putShort(0) // output gain, Q7.8 dB
        put(0) // channel mapping family 0 = mono/stereo
    }.array()

    /** csd-1 / csd-2: a nanosecond count as 8 bytes little-endian. */
    fun nanos(value: Long): ByteArray = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array()
}
