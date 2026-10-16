package app.farhop.audio

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import app.farhop.protocol.VoiceCodec
import app.farhop.util.MeshLog
import java.nio.ByteBuffer

/**
 * Opus through the platform software codec (`c2.android.opus.*`, API 29+), so
 * no NDK or bundled libopus. Encodes 16 kHz mono at ~24 kbps in 20 ms frames;
 * the platform decoder always renders at 48 kHz, which [outputSampleRate]
 * reports once the first packet has been decoded.
 *
 * Both halves are created lazily; a failure marks that half broken, after
 * which [encode] / [decode] return null and the caller falls back or drops
 * the burst. The synchronous MediaCodec API is used because the PTT loops
 * already run on their own threads.
 */
class OpusCodec(private val bitRate: Int = BIT_RATE) : AudioCodec {
    override val id: Int = VoiceCodec.OPUS_16K

    @Volatile private var decoderRate = DECODER_RATE_DEFAULT
    override val outputSampleRate: Int get() = decoderRate

    private var encoder: MediaCodec? = null
    private var decoder: MediaCodec? = null
    private var encoderBroken = false
    private var decoderBroken = false
    private var encPtsUs = 0L
    private var decPtsUs = 0L
    private val info = MediaCodec.BufferInfo()

    // ---- encoder ------------------------------------------------------------

    /** Creates the encoder now instead of on the first frame. False = use PCM instead. */
    fun openEncoder(): Boolean {
        if (encoder != null) return true
        if (encoderBroken) return false
        return try {
            val fmt = MediaFormat.createAudioFormat(MIME, OpusHeader.SAMPLE_RATE, OpusHeader.CHANNELS).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, PttEngine.FRAME_BYTES * 2)
            }
            encoder = MediaCodec.createEncoderByType(MIME).apply {
                configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
            encPtsUs = 0L
            true
        } catch (e: Exception) {
            MeshLog.w("opus encoder unavailable: ${e.javaClass.simpleName}")
            encoderBroken = true
            encoder?.let { runCatching { it.release() } }
            encoder = null
            false
        }
    }

    override fun encode(pcm: ByteArray): List<ByteArray>? {
        if (!openEncoder()) return null
        val c = encoder ?: return null
        return try {
            val idx = c.dequeueInputBuffer(INPUT_TIMEOUT_US)
            if (idx >= 0) {
                val buf = c.getInputBuffer(idx) ?: return null
                buf.clear()
                buf.put(pcm)
                c.queueInputBuffer(idx, 0, pcm.size, encPtsUs, 0)
                encPtsUs += PttEngine.FRAME_MS * 1000L
            } else {
                MeshLog.w("opus encoder input stalled; frame skipped")
            }
            drain(c, OUTPUT_TIMEOUT_US, untilEos = false)
        } catch (e: Exception) {
            MeshLog.w("opus encode failed", e)
            breakEncoder()
            null
        }
    }

    override fun finishEncode(): List<ByteArray> {
        val c = encoder ?: return emptyList()
        return try {
            val idx = c.dequeueInputBuffer(INPUT_TIMEOUT_US)
            if (idx < 0) return emptyList()
            c.queueInputBuffer(idx, 0, 0, encPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            val out = drain(c, EOS_TIMEOUT_US, untilEos = true)
            c.flush() // back to a usable state for the next burst
            encPtsUs = 0L
            out
        } catch (e: Exception) {
            MeshLog.w("opus encoder flush failed", e)
            breakEncoder()
            emptyList()
        }
    }

    private fun breakEncoder() {
        encoder?.let { runCatching { it.stop() }; runCatching { it.release() } }
        encoder = null
        encoderBroken = true
    }

    // ---- decoder ------------------------------------------------------------

    /** Creates the decoder with the fixed stream header. False = this burst cannot be played. */
    fun openDecoder(): Boolean {
        if (decoder != null) return true
        if (decoderBroken) return false
        return try {
            val fmt = MediaFormat.createAudioFormat(MIME, OpusHeader.SAMPLE_RATE, OpusHeader.CHANNELS).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(OpusHeader.opusHead()))
                setByteBuffer("csd-1", ByteBuffer.wrap(OpusHeader.nanos(OpusHeader.PRE_SKIP_NS)))
                setByteBuffer("csd-2", ByteBuffer.wrap(OpusHeader.nanos(OpusHeader.SEEK_PREROLL_NS)))
            }
            decoder = MediaCodec.createDecoderByType(MIME).apply {
                configure(fmt, null, null, 0)
                start()
            }
            decPtsUs = 0L
            true
        } catch (e: Exception) {
            if (!decoderWarned) {
                decoderWarned = true
                MeshLog.w("opus decoder unavailable: ${e.javaClass.simpleName}; Opus bursts will be dropped")
            }
            decoderBroken = true
            decoder?.let { runCatching { it.release() } }
            decoder = null
            false
        }
    }

    override fun decode(packet: ByteArray): ByteArray? {
        if (!openDecoder()) return null
        val c = decoder ?: return null
        return try {
            val idx = c.dequeueInputBuffer(INPUT_TIMEOUT_US)
            if (idx >= 0) {
                val buf = c.getInputBuffer(idx) ?: return null
                buf.clear()
                buf.put(packet)
                c.queueInputBuffer(idx, 0, packet.size, decPtsUs, 0)
                decPtsUs += PttEngine.FRAME_MS * 1000L
            } else {
                MeshLog.w("opus decoder input stalled; packet dropped")
            }
            val chunks = drain(c, OUTPUT_TIMEOUT_US, untilEos = false)
            when (chunks.size) {
                0 -> EMPTY
                1 -> chunks[0]
                else -> ByteArray(chunks.sumOf { it.size }).also { all ->
                    var off = 0
                    chunks.forEach { it.copyInto(all, off); off += it.size }
                }
            }
        } catch (e: Exception) {
            MeshLog.w("opus decode failed", e)
            decoder?.let { runCatching { it.stop() }; runCatching { it.release() } }
            decoder = null
            decoderBroken = true
            null
        }
    }

    // ---- shared -------------------------------------------------------------

    /**
     * Pulls every output buffer that is ready. The first dequeue waits up to
     * [firstWaitUs] so a frame queued just now can come back in the same call.
     */
    private fun drain(c: MediaCodec, firstWaitUs: Long, untilEos: Boolean): List<ByteArray> {
        val out = ArrayList<ByteArray>(2)
        var wait = firstWaitUs
        var spins = 0
        while (spins++ < MAX_DRAIN_SPINS) {
            val idx = c.dequeueOutputBuffer(info, wait)
            when {
                idx >= 0 -> {
                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (!config && info.size > 0) {
                        val buf = c.getOutputBuffer(idx)
                        if (buf != null) {
                            val bytes = ByteArray(info.size)
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            buf.get(bytes)
                            out.add(bytes)
                        }
                    }
                    c.releaseOutputBuffer(idx, false)
                    if (eos) return out
                    wait = if (untilEos) firstWaitUs else 0L
                }
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (c === decoder) {
                        runCatching { c.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) }
                            .getOrNull()?.let { decoderRate = it }
                    }
                }
                idx == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> Unit
                else -> return out // INFO_TRY_AGAIN_LATER
            }
        }
        return out
    }

    override fun close() {
        encoder?.let { runCatching { it.stop() }; runCatching { it.release() } }
        decoder?.let { runCatching { it.stop() }; runCatching { it.release() } }
        encoder = null
        decoder = null
    }

    companion object {
        const val MIME = MediaFormat.MIMETYPE_AUDIO_OPUS
        const val BIT_RATE = 24_000
        /** Voice notes through the mesh: SILK-ish narrowband, ~1 KB per second. */
        const val NOTE_BIT_RATE = 8_000
        private const val DECODER_RATE_DEFAULT = 48_000
        private const val INPUT_TIMEOUT_US = 20_000L
        private const val OUTPUT_TIMEOUT_US = 10_000L
        private const val EOS_TIMEOUT_US = 100_000L
        private const val MAX_DRAIN_SPINS = 16
        private val EMPTY = ByteArray(0)

        @Volatile private var decoderWarned = false

        /** Whether this device can decode Opus at all, i.e. whether to advertise "voice-opus". */
        fun decoderAvailable(): Boolean = try {
            val fmt = MediaFormat.createAudioFormat(MIME, OpusHeader.SAMPLE_RATE, OpusHeader.CHANNELS)
            MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(fmt) != null
        } catch (_: Throwable) {
            false
        }
    }
}
