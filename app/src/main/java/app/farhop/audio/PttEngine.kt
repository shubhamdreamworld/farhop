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
import app.farhop.util.MeshLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Half-duplex push-to-talk: PCM16 mono at 16 kHz in 20 ms frames, each frame
 * encrypted by [MeshEngine.sendVoice] with the link's voice key. Playback goes
 * straight to an AudioTrack with a small jitter buffer.
 *
 * Opus via MediaCodec is the planned codec; PCM keeps this first version
 * dependency-free and lets the security path (per-frame AEAD, sequence checks)
 * be tested before the codec is swapped in.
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
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val talking = AtomicBoolean(false)
    private var captureJob: Job? = null
    private var playbackJob: Job? = null
    private var track: AudioTrack? = null
    private var lastFrameAt = 0L
    private var receivingTalk: Int? = null
    private var focusRequest: AudioFocusRequest? = null

    init {
        playbackJob = scope.launch { engine.voice.collect { onFrame(it) } }
        scope.launch {
            // Ends a "receiving" state when frames stop arriving without an END marker.
            while (isActive) {
                delay(250)
                if (_state.value.mode == Mode.RECEIVING && System.currentTimeMillis() - lastFrameAt > RECEIVE_TIMEOUT_MS) {
                    stopReceiving()
                }
            }
        }
    }

    // ---- talking ------------------------------------------------------------

    @SuppressLint("MissingPermission") // The UI gates PTT behind RECORD_AUDIO.
    fun startTalking(endpointId: String) {
        if (!talking.compareAndSet(false, true)) return
        if (_state.value.mode == Mode.RECEIVING) stopReceiving()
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
                    val flags = if (first) MeshEngine.VOICE_FLAG_START else 0
                    first = false
                    val ok = engine.sendVoice(endpointId, talk, seq++, flags, buf.copyOf())
                    if (!ok) break
                    _state.value = _state.value.copy(level = rms(buf, FRAME_BYTES), framesSent = seq)
                }
                // Tell the other side the burst is over (empty frame, END flag).
                engine.sendVoice(endpointId, talk, seq, MeshEngine.VOICE_FLAG_END, ByteArray(0))
            } catch (e: Exception) {
                MeshLog.w("capture loop ended", e)
            } finally {
                runCatching { recorder.stop() }
                recorder.release()
                talking.set(false)
                abandonFocus()
                _state.value = State()
            }
        }
    }

    fun stopTalking() {
        talking.set(false)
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
            receivingTalk = frame.talk
            ensureTrack()
            requestFocus()
            _state.value = State(mode = Mode.RECEIVING, peerEndpointId = frame.endpointId)
        }
        val t = track ?: return
        if (frame.pcm.isEmpty()) return
        t.write(frame.pcm, 0, frame.pcm.size)
        _state.value = _state.value.copy(level = rms(frame.pcm, frame.pcm.size), framesReceived = _state.value.framesReceived + 1)
    }

    private fun ensureTrack() {
        if (track != null) return
        val minBuf = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minBuf, FRAME_BYTES * JITTER_FRAMES))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            .also { it.play() }
    }

    private fun stopReceiving() {
        receivingTalk = null
        track?.let { runCatching { it.stop(); it.flush(); it.release() } }
        track = null
        abandonFocus()
        if (_state.value.mode == Mode.RECEIVING) _state.value = State()
    }

    fun release() {
        stopTalking()
        stopReceiving()
        playbackJob?.cancel()
    }

    // ---- audio focus --------------------------------------------------------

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
    }
}
