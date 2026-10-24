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
 * A burst can go to one link or, for a channel (a group), to every linked
 * member at once: the same packet is sealed per link by the engine, so no new
 * protocol is needed. Codec choice per burst: [OpusCodec] when *every* peer
 * advertised [VoiceCodec.CAP_OPUS] and the local encoder came up, else
 * [PcmCodec]. A receiver that cannot create an Opus decoder drops that burst
 * and logs once.
 *
 * Voice-activated transmit ([startVox]) keeps the microphone open and sends a
 * fresh burst whenever the [VoxGate] opens; the talk key can force it open.
 *
 * Every burst's PCM is also kept (first [Transcriber.MAX_BURST_MS]) as
 * [lastBurst]. When the contact has no direct link, [startRecording] captures
 * without sending frames and, on release, [sendLastBurstAsText] transcribes
 * the burst on this phone and sends it as a normal text bundle through the
 * mesh (to the contact or, for a channel, to the group). Audio itself is far
 * too large to relay; the transcript is a few bytes.
 *
 * The last [ReplayBuffer.CAP_MS] of received audio can be heard again with
 * [replayLast].
 */
class PttEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val engine: MeshEngine,
    private val transcriber: Transcriber,
) {
    enum class Mode {
        IDLE, TALKING, RECORDING, RECEIVING,
        /** Voice-activated transmit is armed: the microphone is open, nothing is sent until you speak. */
        VOX,
        /** Playing back the last received transmission. */
        REPLAY,
    }

    data class State(
        val mode: Mode = Mode.IDLE,
        /** 0..1 microphone or speaker energy, for the UI meter. */
        val level: Float = 0f,
        val peerEndpointId: String? = null,
        val framesSent: Long = 0,
        val framesReceived: Long = 0,
        /** [VoiceCodec] id in use for the current burst, 0 when idle. */
        val codec: Int = 0,
        /** Milliseconds captured so far (also counts while RECORDING, when no frames are sent; replay position while REPLAY). */
        val capturedMs: Int = 0,
        /** How many links the current burst is being sent to (a channel fans out to every linked member). */
        val targets: Int = 0,
        /** Milliseconds of the last received transmission kept for replay. */
        val replayMs: Int = 0,
    )

    /** PCM16 16 kHz mono of the most recent burst, kept until the next one starts or it is sent as text. */
    class Burst(val contactId: String?, val pcm: ByteArray, val durationMs: Int, val groupId: String? = null)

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
    /** Recently ended bursts (talk ids are random per burst): their late frames are dropped. */
    private val endedTalks = ArrayDeque<Int>()
    /** Audio frames played from the current burst, and the count END said to expect (if it came early). */
    private var framesThisTalk = 0L
    private var endAtFrames: Long? = null
    private var focusRequest: AudioFocusRequest? = null

    private val replay = ReplayBuffer()
    private var replayStarted = false
    @Volatile private var replayCancel = false

    /** Frame loss of the last received burst, for the Walkie screen's link bars. */
    val quality = LinkQuality()

    /** While VOX is armed, the talk key forces the gate open (a held key still wins over silence detection). */
    @Volatile private var manualOpen = false

    /** Playback attributes for the current output route; the walkie layer swaps these for the earpiece. */
    @Volatile var playbackAttributes: () -> AudioAttributes = {
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    }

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
    fun startTalking(endpointId: String, contactId: String? = null) = capture(listOf(endpointId), contactId, null, autoSendAsText = false, vox = null)

    /**
     * A channel: the same burst goes to every link in [endpoints]. [groupId]
     * tags the burst so it can be sent to the group as text afterwards.
     */
    fun startTalking(endpoints: List<String>, contactId: String?, groupId: String?) = capture(endpoints, contactId, groupId, autoSendAsText = false, vox = null)

    /**
     * Capture only, for a contact with no direct link: nothing is sent while
     * the button is held; on release the burst is transcribed and sent as a
     * text bundle to [contactId]. Capture stops by itself at [Transcriber.MAX_BURST_MS].
     */
    fun startRecording(contactId: String) = capture(emptyList(), contactId = contactId, groupId = null, autoSendAsText = true, vox = null)

    /**
     * Voice-activated transmit: the microphone stays open and a burst goes to
     * [endpoints] whenever [gate] opens. Ends with [stopTalking]. While armed,
     * [forceOpen] (the talk key) overrides the gate.
     */
    fun startVox(endpoints: List<String>, contactId: String?, groupId: String?, gate: VoxGate) = capture(endpoints, contactId, groupId, autoSendAsText = false, vox = gate)

    fun forceOpen(open: Boolean) {
        manualOpen = open
    }

    val isCapturing: Boolean get() = talking.get()

    @SuppressLint("MissingPermission") // The UI gates PTT behind RECORD_AUDIO.
    private fun capture(endpoints: List<String>, contactId: String?, groupId: String?, autoSendAsText: Boolean, vox: VoxGate?) {
        if (!talking.compareAndSet(false, true)) return
        val live = endpoints.isNotEmpty()
        if (_state.value.mode == Mode.RECEIVING || _state.value.mode == Mode.REPLAY) {
            replayCancel = true
            scope.launch(playbackDispatcher) { stopReceiving() }
        }
        manualOpen = false
        vox?.reset()
        _state.value = State(
            mode = when { vox != null -> Mode.VOX; live -> Mode.TALKING; else -> Mode.RECORDING },
            peerEndpointId = endpoints.firstOrNull(), targets = endpoints.size, replayMs = replay.durationMs,
        )
        _lastBurst.value = null
        if (vox == null) requestFocus()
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
                MeshLog.e("AudioRecord init failed", e); if (vox == null) abandonFocus(); talking.set(false); _state.value = idle(); return@launch
            }
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release(); if (vox == null) abandonFocus(); talking.set(false); _state.value = idle(); return@launch
            }
            // Manual PTT: one codec for the whole burst. VOX: a fresh codec per segment (Opus cannot resume after EOS).
            var codec: AudioCodec? = if (live && vox == null) pickSendCodec(endpoints) else null
            _state.value = _state.value.copy(codec = codec?.id ?: 0)
            var talk = newTalkId()
            var seq = 0L
            var first = true
            var open = vox == null && live
            var holdoffUntil = 0L
            val buf = ByteArray(FRAME_BYTES)
            val burst = BurstBuffer(BurstBuffer.bytesFor(Transcriber.MAX_BURST_MS, SAMPLE_RATE))

            suspend fun endSegment(c: AudioCodec) {
                // Anything the encoder still holds, then tell the other side the burst is over.
                for (p in c.finishEncode()) {
                    if (!fanOut(endpoints, talk, seq++, 0, c.id, p)) break
                }
                fanOut(endpoints, talk, seq, MeshEngine.VOICE_FLAG_END, c.id, ByteArray(0))
            }

            try {
                recorder.startRecording()
                while (talking.get() && isActive) {
                    var read = 0
                    while (read < FRAME_BYTES && talking.get()) {
                        val n = recorder.read(buf, read, FRAME_BYTES - read)
                        if (n <= 0) { MeshLog.w("burst ended: microphone read returned $n"); break }
                        read += n
                    }
                    if (read < FRAME_BYTES) break
                    val level = rms(buf, FRAME_BYTES)

                    if (vox != null) {
                        // Half duplex: never open while the other side is talking, and not right after a
                        // segment or a reception ended (the speaker tail and the roger beep would retrigger it).
                        val now = System.currentTimeMillis()
                        val receiving = _state.value.mode == Mode.RECEIVING
                        val gateOpen = vox.feed(level)
                        val wantOpen = !receiving && now >= holdoffUntil && (manualOpen || gateOpen)
                        if (wantOpen && !open) {
                            codec = pickSendCodec(endpoints)
                            talk = newTalkId(); seq = 0; first = true; open = true
                            burst.clear()
                            requestFocus()
                            _state.value = _state.value.copy(mode = Mode.TALKING, codec = codec?.id ?: 0, framesSent = 0, capturedMs = 0)
                        } else if (!wantOpen && open) {
                            codec?.let { endSegment(it); it.close() }
                            codec = null; open = false
                            holdoffUntil = System.currentTimeMillis() + VOX_HOLDOFF_MS
                            vox.reset()
                            abandonFocus()
                            if (burst.bytes > 0) _lastBurst.value = Burst(contactId, burst.toByteArray(), burst.durationMs(SAMPLE_RATE), groupId)
                            if (_state.value.mode == Mode.TALKING) _state.value = _state.value.copy(mode = Mode.VOX, codec = 0, level = 0f)
                        } else if (!open && !receiving && _state.value.mode != Mode.VOX) {
                            _state.value = _state.value.copy(mode = Mode.VOX, codec = 0)
                        }
                        if (!open) {
                            if (!receiving) _state.value = _state.value.copy(level = level)
                            continue
                        }
                    }

                    // Keep the first MAX_BURST_MS for transcription; a live burst may go on past that.
                    if (!burst.append(buf, FRAME_BYTES) && codec == null) break
                    val c = codec
                    if (c != null && live) {
                        val packets = c.encode(buf) ?: run { MeshLog.w("burst ended: voice encoder failed"); null } ?: break
                        var ok = true
                        for (p in packets) {
                            val flags = if (first) MeshEngine.VOICE_FLAG_START else 0
                            first = false
                            ok = fanOut(endpoints, talk, seq++, flags, c.id, p)
                            if (!ok) break
                        }
                        if (!ok) { MeshLog.w("burst ended: no link took the voice frame"); break }
                    }
                    _state.value = _state.value.copy(level = level, framesSent = seq, capturedMs = burst.durationMs(SAMPLE_RATE))
                }
                if (open) codec?.let { endSegment(it) }
            } catch (e: Exception) {
                MeshLog.w("capture loop ended", e)
            } finally {
                runCatching { recorder.stop() }
                recorder.release()
                codec?.close()
                talking.set(false)
                manualOpen = false
                abandonFocus()
                _state.value = idle()
                if (burst.bytes > 0 && (vox == null || open)) _lastBurst.value = Burst(contactId, burst.toByteArray(), burst.durationMs(SAMPLE_RATE), groupId)
            }
            if (autoSendAsText && burst.bytes > 0) sendLastBurstAsText()
        }
    }

    /** The same encrypted frame to every link; true while at least one link took it. */
    private suspend fun fanOut(endpoints: List<String>, talk: Int, seq: Long, flags: Int, codec: Int, data: ByteArray): Boolean {
        var any = false
        for (ep in endpoints) if (engine.sendVoice(ep, talk, seq, flags, codec, data)) any = true
        return any
    }

    private fun newTalkId(): Int = java.nio.ByteBuffer.wrap(Crypto.randomBytes(4)).int and 0x7FFFFFFF // unpredictable talk id

    private fun idle() = State(replayMs = replay.durationMs)

    /** Forget the last burst once it has been consumed (sent as a note or as text). */
    fun clearLastBurst() { _lastBurst.value = null }

    fun stopTalking() {
        talking.set(false)
    }

    // ---- voice to text ------------------------------------------------------

    /** Whether a burst for an unlinked contact can be delivered at all on this phone. */
    fun voiceToTextAvailable(): Boolean = transcriber.available()

    /**
     * Transcribes [lastBurst] on this phone and sends it to the burst's contact
     * (or group) as "🎙 <text>" ([VoiceText.PREFIX]). The outcome is reported
     * on [notices]. Returns true when a message was queued.
     */
    suspend fun sendLastBurstAsText(): Boolean {
        val burst = _lastBurst.value ?: return false
        val contactId = burst.contactId
        val groupId = burst.groupId
        if (contactId == null && groupId == null) return false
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
                    val id = if (groupId != null) engine.sendGroupText(groupId, VoiceText.wrap(text)) else engine.sendText(contactId!!, VoiceText.wrap(text))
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

    /** Opus only when every peer said it can play it and our encoder starts; PCM otherwise. */
    private fun pickSendCodec(endpoints: List<String>): AudioCodec {
        val links = engine.links.value
        val allOpus = endpoints.isNotEmpty() && endpoints.all { VoiceCodec.CAP_OPUS in (links[it]?.peerCaps ?: emptyList()) }
        if (allOpus) {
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
        // The END marker can overtake the last audio frames (seen on two real phones while Nearby
        // moved a link to Wi-Fi). So END only closes the burst once the frames before it are in, or
        // the usual silence timeout passes; frames that arrive after a burst closed are stragglers,
        // never a new transmission (that used to leave the listener "busy" after the talker let go).
        if (frame.talk in endedTalks) return
        lastFrameAt = System.currentTimeMillis()
        quality.onFrame(frame.seq, first = frame.flags and MeshEngine.VOICE_FLAG_START != 0, now = lastFrameAt)
        if (frame.flags and MeshEngine.VOICE_FLAG_END != 0) {
            if (receivingTalk == frame.talk && framesThisTalk < frame.seq) {
                endAtFrames = frame.seq // frames 0 until seq are still on their way
            } else if (receivingTalk == frame.talk) {
                stopReceiving()
            } else {
                markEnded(frame.talk) // END before any audio: its frames, if any, are stragglers
            }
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
            replayCancel = true
            replayStarted = false
            requestFocus()
            _state.value = State(mode = Mode.RECEIVING, peerEndpointId = frame.endpointId, codec = codec.id, replayMs = replay.durationMs)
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
        if (!replayStarted) { replay.begin(t.sampleRate); replayStarted = true }
        replay.append(pcm)
        t.write(pcm, 0, pcm.size)
        _state.value = _state.value.copy(level = rms(pcm, pcm.size), framesReceived = _state.value.framesReceived + 1)
        framesThisTalk++
        endAtFrames?.let { if (framesThisTalk >= it) stopReceiving() } // the late tail is in: now the burst is over
    }

    private fun markEnded(talk: Int) {
        endedTalks.addLast(talk)
        while (endedTalks.size > ENDED_TALKS_KEPT) endedTalks.removeFirst()
    }

    private fun openReceiveCodec(codecId: Int): AudioCodec? = when (codecId) {
        VoiceCodec.PCM16_16K -> PcmCodec()
        VoiceCodec.OPUS_16K -> OpusCodec().takeIf { it.openDecoder() }
        else -> null
    }

    private fun ensureTrack(sampleRate: Int): AudioTrack? {
        track?.let { if (it.sampleRate == sampleRate) return it else runCatching { it.release() } }
        return newTrack(sampleRate)?.also { track = it }
    }

    private fun newTrack(sampleRate: Int): AudioTrack? {
        val frameBytes = sampleRate * FRAME_MS / 1000 * 2
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        return try {
            AudioTrack.Builder()
                .setAudioAttributes(playbackAttributes())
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
                .also { it.play() }
        } catch (e: Exception) {
            MeshLog.e("AudioTrack init failed at $sampleRate Hz", e)
            null
        }
    }

    private fun stopReceiving() {
        receivingTalk?.let { markEnded(it) }
        receivingTalk = null
        framesThisTalk = 0
        endAtFrames = null
        track?.let { runCatching { it.stop(); it.flush(); it.release() } }
        track = null
        receiveCodec?.let { runCatching { it.close() } }
        receiveCodec = null
        abandonFocus()
        if (_state.value.mode == Mode.RECEIVING) {
            // Back to "armed" when VOX capture is still running, else idle.
            _state.value = if (talking.get()) _state.value.copy(mode = Mode.VOX, level = 0f, replayMs = replay.durationMs) else idle()
        }
    }

    // ---- voice notes --------------------------------------------------------

    /** Records a memo for [contactId] (no live link needed); stop with [stopTalking], then read [lastBurst]. */
    fun startNote(contactId: String) = capture(emptyList(), contactId = contactId, groupId = null, autoSendAsText = false, vox = null)

    /** Plays a received voice note out loud; a new reception or talking interrupts it. */
    fun playNote(bytes: ByteArray): Boolean {
        if (_state.value.mode != Mode.IDLE) return false
        val d = VoiceNote.decode(bytes) ?: return false
        replayCancel = false
        _state.value = State(mode = Mode.REPLAY, replayMs = d.durationMs)
        scope.launch(Dispatchers.IO) {
            requestFocus()
            val t = newTrack(d.sampleRate)
            if (t == null) { abandonFocus(); _state.value = idle(); return@launch }
            val frameBytes = d.sampleRate * FRAME_MS / 1000 * 2
            try {
                var off = 0
                while (off < d.pcm.size && !replayCancel && isActive) {
                    val n = minOf(frameBytes, d.pcm.size - off)
                    t.write(d.pcm, off, n)
                    off += n
                    _state.value = _state.value.copy(level = rms(d.pcm.copyOfRange(off - n, off), n), capturedMs = (off / 2L * 1000L / d.sampleRate).toInt())
                }
                if (!replayCancel) runCatching { t.stop() }
            } finally {
                runCatching { t.release() }
                abandonFocus()
                if (_state.value.mode == Mode.REPLAY) _state.value = idle()
            }
        }
        return true
    }

    // ---- replay -------------------------------------------------------------

    /** Plays the last received transmission (up to [ReplayBuffer.CAP_MS]) again. A new reception or talking interrupts it. */
    fun replayLast() {
        if (replay.isEmpty || _state.value.mode != Mode.IDLE) return
        val pcm = replay.toByteArray()
        val rate = replay.rate
        replayCancel = false
        _state.value = State(mode = Mode.REPLAY, replayMs = replay.durationMs)
        scope.launch(Dispatchers.IO) {
            val t = newTrack(rate)
            if (t == null) { _state.value = idle(); return@launch }
            val frameBytes = rate * FRAME_MS / 1000 * 2
            try {
                var off = 0
                while (off < pcm.size && !replayCancel && isActive) {
                    val n = minOf(frameBytes, pcm.size - off)
                    t.write(pcm, off, n)
                    off += n
                    _state.value = _state.value.copy(level = rms(pcm.copyOfRange(off - n, off), n), capturedMs = (off / 2L * 1000L / rate).toInt())
                }
                if (!replayCancel) runCatching { t.stop() } // let the tail drain before releasing
            } finally {
                runCatching { t.release() }
                if (_state.value.mode == Mode.REPLAY) _state.value = idle()
            }
        }
    }

    fun stopReplay() {
        replayCancel = true
    }

    fun release() {
        stopTalking()
        stopReplay()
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
        private const val ENDED_TALKS_KEPT = 16
        /** After a VOX segment ends, keep the gate shut this long so the beep and speaker tail do not reopen it. */
        private const val VOX_HOLDOFF_MS = 500L
        /** A tap shorter than this is a mis-press, not speech. */
        private const val MIN_BURST_MS = 400

        /** Codecs this phone can play, for Hello.caps. PCM always, Opus when the platform decoder exists. */
        fun localCaps(): List<String> = buildList {
            add(VoiceCodec.CAP_PCM16)
            if (OpusCodec.decoderAvailable()) add(VoiceCodec.CAP_OPUS)
        }
    }
}
