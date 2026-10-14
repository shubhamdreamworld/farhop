package app.farhop.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import app.farhop.mesh.IncomingVoice
import app.farhop.mesh.MeshEngine
import app.farhop.protocol.VoiceCodec
import app.farhop.util.MeshLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Half-duplex push-to-talk. The microphone is read as PCM16 mono 16 kHz in
 * 20 ms frames, run through an [AudioCodec] and every packet is encrypted by
 * [MeshEngine.sendVoice] with the link's voice key. Playback decodes each
 * packet and writes it to an AudioTrack with a small jitter buffer.
 *
 * Codec choice per burst: [OpusCodec] when the peer advertised
 * [VoiceCodec.CAP_OPUS] and the local encoder came up, else [PcmCodec]. A
 * receiver that cannot create an Opus decoder drops that burst and logs once.
 */
class PttEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val engine: MeshEngine,
) {
    enum class Mode { IDLE, TALKING, RECEIVING }

    data class State(
        val mode: Mode = Mode.IDLE,
        /** 0..1 microphone or speaker energy, for the UI meter. */
        val level: Float = 0f,
        val peerEndpointId: String? = null,
        val framesSent: Long = 0,
        val framesReceived: Long = 0,
        /** [VoiceCodec] id in use for the current burst, 0 when idle. */
        val codec: Int = 0,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val talking = AtomicBoolean(false)
    private var captureJob: Job? = null
    private var playbackJob: Job? = null

    /** All playback state below is touched only on this single thread. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val playbackDispatcher = Dispatchers.IO.limitedParallelism(1)
    private var track: AudioTrack? = null
    private var receiveCodec: AudioCodec? = null
    @Volatile private var lastFrameAt = 0L
    private var receivingTalk: Int? = null
    private var focusRequest: AudioFocusRequest? = null

    init {
        playbackJob = scope.launch(playbackDispatcher) { engine.voice.collect { onFrame(it) } }
        scope.launch {
            // Ends a "receiving" state when frames stop arriving without an END marker.
            while (isActive) {
                delay(250)
                if (_state.value.mode == Mode.RECEIVING && System.currentTimeMillis() - lastFrameAt > RECEIVE_TIMEOUT_MS) {
                    launch(playbackDispatcher) { stopReceiving() }
                }
            }
        }
    }

    // ---- talking ------------------------------------------------------------

    @SuppressLint("MissingPermission") // The UI gates PTT behind RECORD_AUDIO.
    fun startTalking(endpointId: String) {
        if (!talking.compareAndSet(false, true)) return
        if (_state.value.mode == Mode.RECEIVING) scope.launch(playbackDispatcher) { stopReceiving() }
        _state.value = State(mode = Mode.TALKING, peerEndpointId = endpointId)
        requestFocus()
        captureJob = scope.launch(Dispatchers.IO) {
            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val recorder = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf, FRAME_BYTES * 8),
                )
            } catch (e: Exception) {
                MeshLog.e("AudioRecord init failed", e); talking.set(false); _state.value = State(); return@launch
            }
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release(); talking.set(false); _state.value = State(); return@launch
            }
            val codec = pickSendCodec(endpointId)
            _state.value = _state.value.copy(codec = codec.id)
            val talk = (System.nanoTime() and 0x7FFFFFFF).toInt()
            var seq = 0L
            val buf = ByteArray(FRAME_BYTES)
            try {
                recorder.startRecording()
                var first = true
                while (talking.get() && isActive) {
                    var read = 0
                    while (read < FRAME_BYTES && talking.get()) {
                        val n = recorder.read(buf, read, FRAME_BYTES - read)
                        if (n <= 0) break
                        read += n
                    }
                    if (read < FRAME_BYTES) break
                    val packets = codec.encode(buf) ?: break
                    var ok = true
                    for (p in packets) {
                        val flags = if (first) MeshEngine.VOICE_FLAG_START else 0
                        first = false
                        ok = engine.sendVoice(endpointId, talk, seq++, flags, codec.id, p)
                        if (!ok) break
                    }
                    if (!ok) break
                    _state.value = _state.value.copy(level = rms(buf, FRAME_BYTES), framesSent = seq)
                }
                // Anything the encoder still holds, then tell the other side the burst is over.
                for (p in codec.finishEncode()) {
                    if (!engine.sendVoice(endpointId, talk, seq++, 0, codec.id, p)) break
                }
                engine.sendVoice(endpointId, talk, seq, MeshEngine.VOICE_FLAG_END, codec.id, ByteArray(0))
            } catch (e: Exception) {
                MeshLog.w("capture loop ended", e)
            } finally {
                runCatching { recorder.stop() }
                recorder.release()
                codec.close()
                talking.set(false)
                abandonFocus()
                _state.value = State()
            }
        }
    }

    fun stopTalking() {
        talking.set(false)
    }

    /** Opus only when the peer said it can play it and our encoder starts; PCM otherwise. */
    private fun pickSendCodec(endpointId: String): AudioCodec {
        val peerCaps = engine.links.value[endpointId]?.peerCaps ?: emptyList()
        if (VoiceCodec.CAP_OPUS in peerCaps) {
            val opus = OpusCodec()
            if (opus.openEncoder()) return opus
            opus.close()
            MeshLog.w("falling back to PCM voice")
        }
        return PcmCodec()
    }

    // ---- receiving ----------------------------------------------------------

    private fun onFrame(frame: IncomingVoice) {
        if (_state.value.mode == Mode.TALKING) return // half duplex: ignore while we talk
        lastFrameAt = System.currentTimeMillis()
        if (frame.flags and MeshEngine.VOICE_FLAG_END != 0) {
            if (receivingTalk == frame.talk) stopReceiving()
            return
        }
        if (receivingTalk != frame.talk) {
            if (receivingTalk != null) stopReceiving()
            receivingTalk = frame.talk
            val codec = openReceiveCodec(frame.codec)
            if (codec == null) {
                // Decoder missing: swallow this burst (receivingTalk stays set so we do not retry per frame).
                MeshLog.w("dropping voice burst with codec ${frame.codec}")
                return
            }
            receiveCodec = codec
            requestFocus()
            _state.value = State(mode = Mode.RECEIVING, peerEndpointId = frame.endpointId, codec = codec.id)
        }
        val codec = receiveCodec ?: return
        if (frame.codec != codec.id) return // a burst never changes codec mid-way
        if (frame.data.isEmpty()) return
        val pcm = codec.decode(frame.data)
        if (pcm == null) {
            // Decoder died mid-burst: drop the rest of it.
            stopReceiving()
            receivingTalk = frame.talk
            return
        }
        if (pcm.isEmpty()) return
        val t = ensureTrack(codec.outputSampleRate) ?: return
        t.write(pcm, 0, pcm.size)
        _state.value = _state.value.copy(level = rms(pcm, pcm.size), framesReceived = _state.value.framesReceived + 1)
    }

    private fun openReceiveCodec(codecId: Int): AudioCodec? = when (codecId) {
        VoiceCodec.PCM16_16K -> PcmCodec()
        VoiceCodec.OPUS_16K -> OpusCodec().takeIf { it.openDecoder() }
        else -> null
    }

    private fun ensureTrack(sampleRate: Int): AudioTrack? {
        track?.let { if (it.sampleRate == sampleRate) return it else runCatching { it.release() } }
        val frameBytes = sampleRate * FRAME_MS / 1000 * 2
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        return try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(maxOf(minBuf, frameBytes * JITTER_FRAMES))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
                .also { it.play(); track = it }
        } catch (e: Exception) {
            MeshLog.e("AudioTrack init failed at $sampleRate Hz", e)
            track = null
            null
        }
    }

    private fun stopReceiving() {
        receivingTalk = null
        track?.let { runCatching { it.stop(); it.flush(); it.release() } }
        track = null
        receiveCodec?.let { runCatching { it.close() } }
        receiveCodec = null
        abandonFocus()
        if (_state.value.mode == Mode.RECEIVING) _state.value = State()
    }

    fun release() {
        stopTalking()
        playbackJob?.cancel()
        scope.launch(playbackDispatcher) { stopReceiving() }
    }

    // ---- audio focus --------------------------------------------------------

    @Synchronized
    private fun requestFocus() {
        if (focusRequest != null) return
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            .setOnAudioFocusChangeListener { }
            .build()
        audioManager.requestAudioFocus(req)
        focusRequest = req
    }

    @Synchronized
    private fun abandonFocus() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    private fun rms(pcm: ByteArray, len: Int): Float {
        var sum = 0.0
        var i = 0
        val n = min(len, pcm.size) / 2
        while (i < n * 2) {
            val s = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toInt()
            sum += s.toDouble() * s
            i += 2
        }
        if (n == 0) return 0f
        return (sqrt(sum / n) / 6000.0).coerceIn(0.0, 1.0).toFloat()
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_MS = 20
        const val FRAME_BYTES = SAMPLE_RATE * FRAME_MS / 1000 * 2
        private const val JITTER_FRAMES = 6
        private const val RECEIVE_TIMEOUT_MS = 700L

        /** Codecs this phone can play, for Hello.caps. PCM always, Opus when the platform decoder exists. */
        fun localCaps(): List<String> = buildList {
            add(VoiceCodec.CAP_PCM16)
            if (OpusCodec.decoderAvailable()) add(VoiceCodec.CAP_OPUS)
        }
    }
}
