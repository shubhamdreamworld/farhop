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
import app.farhop.protocol.VoiceText
import app.farhop.security.Crypto
import app.farhop.util.MeshLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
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
 *
 * Every burst's PCM is also kept (first [Transcriber.MAX_BURST_MS]) as
 * [lastBurst]. When the contact has no direct link, [startRecording] captures
 * without sending frames and, on release, [sendLastBurstAsText] transcribes
 * the burst on this phone and sends it as a normal text bundle through the
 * mesh. Audio itself is far too large to relay; the transcript is a few bytes.
 */
class PttEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val engine: MeshEngine,
    private val transcriber: Transcriber,
) {
    enum class Mode { IDLE, TALKING, RECORDING, RECEIVING }

    data class State(
        val mode: Mode = Mode.IDLE,
        /** 0..1 microphone or speaker energy, for the UI meter. */
        val level: Float = 0f,
        val peerEndpointId: String? = null,
        val framesSent: Long = 0,
        val framesReceived: Long = 0,
        /** [VoiceCodec] id in use for the current burst, 0 when idle. */
        val codec: Int = 0,
        /** Milliseconds captured so far (also counts while RECORDING, when no frames are sent). */
        val capturedMs: Int = 0,
    )

    /** PCM16 16 kHz mono of the most recent burst, kept until the next one starts or it is sent as text. */
    class Burst(val contactId: String?, val pcm: ByteArray, val durationMs: Int)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val _lastBurst = MutableStateFlow<Burst?>(null)
    val lastBurst: StateFlow<Burst?> = _lastBurst

    private val _transcribing = MutableStateFlow(false)
    /** True while a burst is being turned into text. */
    val transcribing: StateFlow<Boolean> = _transcribing

    /** One-line, human-readable outcomes of [sendLastBurstAsText] for the Talk screen. */
    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val notices: SharedFlow<String> = _notices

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

    /**
     * Live push-to-talk over the authenticated link [endpointId]. [contactId]
     * (the peer's node id) tags the burst so it can later be sent as text.
     */
    fun startTalking(endpointId: String, contactId: String? = null) = capture(endpointId, contactId, autoSendAsText = false)

    /**
     * Capture only, for a contact with no direct link: nothing is sent while
     * the button is held; on release the burst is transcribed and sent as a
     * text bundle to [contactId]. Capture stops by itself at [Transcriber.MAX_BURST_MS].
     */
    fun startRecording(contactId: String) = capture(endpointId = null, contactId = contactId, autoSendAsText = true)

    @SuppressLint("MissingPermission") // The UI gates PTT behind RECORD_AUDIO.
    private fun capture(endpointId: String?, contactId: String?, autoSendAsText: Boolean) {
        if (!talking.compareAndSet(false, true)) return
        if (_state.value.mode == Mode.RECEIVING) scope.launch(playbackDispatcher) { stopReceiving() }
        _state.value = State(mode = if (endpointId != null) Mode.TALKING else Mode.RECORDING, peerEndpointId = endpointId)
        _lastBurst.value = null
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
            val codec = if (endpointId != null) pickSendCodec(endpointId) else null
            _state.value = _state.value.copy(codec = codec?.id ?: 0)
            val talk = java.nio.ByteBuffer.wrap(Crypto.randomBytes(4)).int and 0x7FFFFFFF // unpredictable talk id
            var seq = 0L
            val buf = ByteArray(FRAME_BYTES)
            val burst = BurstBuffer(BurstBuffer.bytesFor(Transcriber.MAX_BURST_MS, SAMPLE_RATE))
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
                    // Keep the first MAX_BURST_MS for transcription; a live burst may go on past that.
                    if (!burst.append(buf, FRAME_BYTES) && codec == null) break
                    if (codec != null && endpointId != null) {
                        val packets = codec.encode(buf) ?: break
                        var ok = true
                        for (p in packets) {
                            val flags = if (first) MeshEngine.VOICE_FLAG_START else 0
                            first = false
                            ok = engine.sendVoice(endpointId, talk, seq++, flags, codec.id, p)
                            if (!ok) break
                        }
                        if (!ok) break
                    }
                    _state.value = _state.value.copy(level = rms(buf, FRAME_BYTES), framesSent = seq, capturedMs = burst.durationMs(SAMPLE_RATE))
                }
                if (codec != null && endpointId != null) {
                    // Anything the encoder still holds, then tell the other side the burst is over.
                    for (p in codec.finishEncode()) {
                        if (!engine.sendVoice(endpointId, talk, seq++, 0, codec.id, p)) break
                    }
                    engine.sendVoice(endpointId, talk, seq, MeshEngine.VOICE_FLAG_END, codec.id, ByteArray(0))
                }
            } catch (e: Exception) {
                MeshLog.w("capture loop ended", e)
            } finally {
                runCatching { recorder.stop() }
                recorder.release()
                codec?.close()
                talking.set(false)
                abandonFocus()
                _state.value = State()
                if (burst.bytes > 0) _lastBurst.value = Burst(contactId, burst.toByteArray(), burst.durationMs(SAMPLE_RATE))
            }
            if (autoSendAsText && burst.bytes > 0) sendLastBurstAsText()
        }
    }

    fun stopTalking() {
        talking.set(false)
    }

    // ---- voice to text ------------------------------------------------------

    /** Whether a burst for an unlinked contact can be delivered at all on this phone. */
    fun voiceToTextAvailable(): Boolean = transcriber.available()

    /**
     * Transcribes [lastBurst] on this phone and sends it to the burst's contact
     * as "🎙 <text>" ([VoiceText.PREFIX]). The outcome is reported on [notices].
     * Returns true when a message was queued.
     */
    suspend fun sendLastBurstAsText(): Boolean {
        val burst = _lastBurst.value ?: return false
        val contactId = burst.contactId ?: return false
        if (!_transcribing.compareAndSet(expect = false, update = true)) return false
        try {
            if (burst.durationMs < MIN_BURST_MS) {
                notice("Too short to transcribe"); return false
            }
            if (!transcriber.available()) {
                notice("Offline voice-to-text is not available on this phone"); return false
            }
            val text = transcriber.transcribe(burst.pcm, SAMPLE_RATE)
            when {
                text == null -> notice("Could not transcribe that")
                text.isBlank() -> notice("No words heard")
                else -> {
                    val id = engine.sendText(contactId, VoiceText.wrap(text))
                    if (id == null) {
                        notice("Could not send the message")
                    } else {
                        if (_lastBurst.value === burst) _lastBurst.value = null
                        notice("Sent as text: “${text.take(80)}${if (text.length > 80) "…" else ""}”")
                        return true
                    }
                }
            }
            return false
        } finally {
            _transcribing.value = false
        }
    }

    private fun notice(text: String) {
        _notices.tryEmit(text)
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
        if (_state.value.mode == Mode.TALKING || _state.value.mode == Mode.RECORDING) return // half duplex: ignore while we talk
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
        /** A tap shorter than this is a mis-press, not speech. */
        private const val MIN_BURST_MS = 400

        /** Codecs this phone can play, for Hello.caps. PCM always, Opus when the platform decoder exists. */
        fun localCaps(): List<String> = buildList {
            add(VoiceCodec.CAP_PCM16)
            if (OpusCodec.decoderAvailable()) add(VoiceCodec.CAP_OPUS)
        }
    }
}
