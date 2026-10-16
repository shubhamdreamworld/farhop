package app.farhop.audio

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Store-and-forward voice notes: a run of Opus packets at ~8 kbps, so a
 * 15-second memo is about 15 KB and crosses the mesh like a photo.
 *
 *   "FHVN" ‖ version(1) ‖ sampleRate(u16) ‖ durationMs(u32) ‖ { len(u16) ‖ packet }*
 */
object VoiceNote {
    private val MAGIC = "FHVN".toByteArray()
    private const val VERSION = 1

    class Decoded(val pcm: ByteArray, val sampleRate: Int, val durationMs: Int)

    /** Encodes 16 kHz mono PCM16; null when the platform has no Opus encoder. */
    fun encode(pcm: ByteArray, sampleRate: Int = PttEngine.SAMPLE_RATE): ByteArray? {
        val codec = OpusCodec(OpusCodec.NOTE_BIT_RATE)
        if (!codec.openEncoder()) return null
        val out = ByteArrayOutputStream()
        val durationMs = (pcm.size / 2L * 1000L / sampleRate).toInt()
        out.write(MAGIC); out.write(VERSION)
        out.write(ByteBuffer.allocate(6).putShort(sampleRate.toShort()).putInt(durationMs).array())
        fun put(p: ByteArray) { if (p.isEmpty() || p.size > 0xFFFF) return; out.write(ByteBuffer.allocate(2).putShort(p.size.toShort()).array()); out.write(p) }
        try {
            var off = 0
            val frame = PttEngine.FRAME_BYTES
            while (off + frame <= pcm.size) {
                val packets = codec.encode(pcm.copyOfRange(off, off + frame)) ?: return null
                packets.forEach(::put)
                off += frame
            }
            codec.finishEncode().forEach(::put)
        } finally {
            runCatching { codec.close() }
        }
        return out.toByteArray()
    }

    fun durationMs(bytes: ByteArray): Int? {
        if (bytes.size < 11 || !bytes.copyOf(4).contentEquals(MAGIC)) return null
        return ByteBuffer.wrap(bytes, 7, 4).int
    }

    /** Decodes to PCM at the decoder's output rate (48 kHz on the platform codec). */
    fun decode(bytes: ByteArray): Decoded? {
        if (bytes.size < 11 || !bytes.copyOf(4).contentEquals(MAGIC) || bytes[4].toInt() != VERSION) return null
        val b = ByteBuffer.wrap(bytes); b.position(5)
        b.short; val durationMs = b.int
        val codec = OpusCodec()
        if (!codec.openDecoder()) return null
        val out = ByteArrayOutputStream()
        try {
            while (b.remaining() >= 2) {
                val len = b.short.toInt() and 0xFFFF
                if (len == 0 || len > b.remaining()) break
                val packet = ByteArray(len).also { b.get(it) }
                val pcm = codec.decode(packet) ?: break
                out.write(pcm)
            }
        } finally {
            runCatching { codec.close() }
        }
        if (out.size() == 0) return null
        return Decoded(out.toByteArray(), codec.outputSampleRate, durationMs)
    }
}
