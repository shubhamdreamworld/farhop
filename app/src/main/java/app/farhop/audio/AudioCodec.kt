package app.farhop.audio

import app.farhop.protocol.VoiceCodec

/**
 * One push-to-talk codec. Input to [encode] and output of [decode] are PCM16
 * mono; the encoder side always consumes 16 kHz / 20 ms frames
 * ([PttEngine.FRAME_BYTES]), the decoder side produces [outputSampleRate].
 *
 * A codec is used for one direction at a time (PTT is half duplex) and is
 * closed at the end of each talk burst.
 */
interface AudioCodec : AutoCloseable {
    /** The [VoiceCodec] id carried in every frame. */
    val id: Int

    /** Sample rate of the PCM that [decode] returns. Only reliable after the first non-empty decode. */
    val outputSampleRate: Int

    /**
     * Encodes one 20 ms PCM16 16 kHz frame. Returns zero or more packets (a
     * codec may buffer), or null when the encoder is broken and the burst
     * should stop.
     */
    fun encode(pcm: ByteArray): List<ByteArray>?

    /** Packets still buffered in the encoder at the end of a burst. */
    fun finishEncode(): List<ByteArray> = emptyList()

    /**
     * Decodes one packet. Returns PCM16 mono at [outputSampleRate] (possibly
     * empty while the decoder primes), or null when the decoder is broken.
     */
    fun decode(packet: ByteArray): ByteArray?

    override fun close()
}

/** Identity codec: frames are raw PCM16 mono 16 kHz. Always available. */
class PcmCodec : AudioCodec {
    override val id: Int = VoiceCodec.PCM16_16K
    override val outputSampleRate: Int = PttEngine.SAMPLE_RATE
    override fun encode(pcm: ByteArray): List<ByteArray> = listOf(pcm.copyOf())
    override fun decode(packet: ByteArray): ByteArray = packet
    override fun close() = Unit
}
