package app.farhop.audio

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.KeyEvent
import app.farhop.data.db.MeshDatabase
import app.farhop.identity.IdentityStore
import app.farhop.mesh.LinkInfo
import app.farhop.mesh.MeshEngine
import app.farhop.util.MeshLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The walkie-talkie layer on top of [PttEngine]: one object the activity
 * (volume key), the media session (headset button), the foreground service
 * (notification button) and the Walkie screen all talk to.
 *
 * It resolves the chosen channel (a friend or a group) to the links that can
 * hear it right now, runs the one key rule ([WalkieKeyLogic]), arms VOX while
 * the Walkie screen is open, plays the radio sounds, buzzes on key-down /
 * key-up, and keeps the output route (speaker / earpiece / loud) applied.
 *
 * Nothing here touches the database until [start] is called after the vault
 * is open.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WalkieController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val prefs: WalkiePrefs,
    private val ptt: PttEngine,
    private val engine: MeshEngine,
    private val db: () -> MeshDatabase,
    private val identity: IdentityStore,
) {
    /** One channel entry for the picker and the header. */
    data class Channel(val key: String, val name: String, val isGroup: Boolean, val hue: Float, val memberIds: Set<String>)

    data class State(
        val settings: WalkieSettings = WalkieSettings(),
        val channel: Channel? = null,
        /** Links that can hear this channel right now. */
        val endpoints: List<String> = emptyList(),
        val linkedNames: List<String> = emptyList(),
        /** 0..4 link bars. */
        val bars: Int = 0,
        val battery: Int = -1,
        val charging: Boolean = false,
        /** The key / button latched the transmitter (tap-to-talk); it stops on the next tap or after 60 s. */
        val latched: Boolean = false,
    ) {
        val enabled: Boolean get() = settings.enabled
        val channelName: String get() = channel?.name ?: "No channel"
        val inRange: Boolean get() = endpoints.isNotEmpty()
    }

    /** Short radio events the screen reacts to (toast-like text and a busy flash). */
    enum class Event { BUSY, OUT_OF_RANGE, NO_MIC }

    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 8)
    val events: SharedFlow<Event> = _events

    private val keys = WalkieKeyLogic()
    private val main = Handler(Looper.getMainLooper())
    private val route = AudioRoute(context)
    private var mediaSession: MediaSession? = null
    private var started = false
    private var vox: VoxGate? = null
    private var voxEndpoints: List<String> = emptyList()
    private var lastMode = PttEngine.Mode.IDLE
    /** The Walkie screen sets this; VOX is only armed while it is open. */
    private val screenOpen = MutableStateFlow(false)
    private val battery = MutableStateFlow(-1 to false)
    private val latched = MutableStateFlow(false)
    /** Once a second, so link bars and battery refresh without any other change. */
    private val tick = MutableStateFlow(0L)
    /** Set by the activity: true while Farhop is on screen (the volume key only works then anyway). */
    @Volatile var micAllowed: () -> Boolean = { true }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    val settings: StateFlow<WalkieSettings> = prefs.settings.stateIn(scope, SharingStarted.Eagerly, WalkieSettings())

    /** Call once the vault is open (idempotent). */
    fun start() {
        if (started) return
        started = true
        scope.launch { resolved().collect { _state.value = it } }
        scope.launch { settings.collect { applySettings(it) } }
        scope.launch { ptt.state.collect { onPttState(it.mode) } }
        scope.launch {
            // VOX arms while the Walkie screen is open; re-arms when the audience changes.
            combine(screenOpen, settings, _state.map { it.endpoints }.distinctUntilChanged()) { open, s, eps -> Triple(open && s.enabled && s.voxEnabled, s.voxSensitivity, eps) }
                .distinctUntilChanged()
                .collect { (want, sens, eps) -> syncVox(want, sens, eps) }
        }
        scope.launch {
            while (isActive) {
                delay(1_000)
                val now = System.currentTimeMillis()
                withContext(Dispatchers.Main.immediate) { act(keys.tick(now)) }
                latched.value = keys.isLatched
                battery.value = readBattery()
                tick.value = now
            }
        }
    }

    private fun resolved() = combine(settings, engine.links, battery, latched, tick) { s, links, bat, l, _ -> Quad(s, links, bat, l) }
        .flatMapLatest { (s, links, bat, l) ->
            channelFor(s.channel).map { ch ->
                val me = identity.current?.nodeIdHex
                val live = links.values.filter { it.authenticated && it.friend && it.nodeId != null && it.nodeId != me }
                val audience = ch?.let { c -> live.filter { it.nodeId in c.memberIds } } ?: emptyList()
                val eps = audience.map { it.endpointId }
                State(
                    settings = s, channel = ch, endpoints = eps,
                    linkedNames = audience.mapNotNull { it.peerName }.sorted(),
                    bars = ptt.quality.bars(linked = eps.isNotEmpty(), now = System.currentTimeMillis()),
                    battery = bat.first, charging = bat.second, latched = l,
                )
            }
        }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    /** The chosen channel, or the most useful friend when none was chosen yet. */
    private fun channelFor(key: String) = when {
        key.startsWith("g:") -> {
            val id = key.substring(2)
            combine(db().groups().observe(id), db().groups().observeMembers(id)) { g, members ->
                if (g == null || !g.joined) null else Channel(key, g.name, isGroup = true, hue = g.hue, memberIds = members.map { it.nodeId }.toSet())
            }
        }
        key.startsWith("c:") -> db().contacts().observe(key.substring(2)).map { c ->
            if (c == null || c.blocked || !c.mutual) null else Channel(key, c.name, isGroup = false, hue = c.hue, memberIds = setOf(c.nodeId))
        }
        else -> combine(db().contacts().observeFriends(), engine.links) { friends, links ->
            val linked = links.values.filter { it.authenticated && it.friend }.mapNotNull { it.nodeId }.toSet()
            val c = friends.filter { !it.blocked }.sortedWith(compareByDescending<app.farhop.data.db.ContactEntity> { it.nodeId in linked }.thenByDescending { it.lastSeenAt }).firstOrNull()
            c?.let { Channel("c:${it.nodeId}", it.name, isGroup = false, hue = it.hue, memberIds = setOf(it.nodeId)) }
        }
    }

    // ---- inputs -------------------------------------------------------------

    /**
     * Volume keys from the activity. Returns true when the event was the talk
     * key and Walkie mode is on, so the activity swallows it (no volume change).
     */
    fun onVolumeKey(keyCode: Int, down: Boolean, repeat: Int): Boolean {
        val s = settings.value
        if (!s.enabled) return false
        val wanted = if (s.talkKey == TalkKey.VOLUME_UP) KeyEvent.KEYCODE_VOLUME_UP else KeyEvent.KEYCODE_VOLUME_DOWN
        if (keyCode != wanted) return false
        if (repeat > 0) return true
        key(down)
        return true
    }

    /** Headset / Bluetooth media buttons, from the media session. */
    private fun onMediaKey(event: KeyEvent): Boolean {
        when (event.keyCode) {
            KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> Unit
            else -> return false
        }
        if (event.repeatCount > 0) return true
        when (event.action) {
            KeyEvent.ACTION_DOWN -> key(true)
            KeyEvent.ACTION_UP -> key(false)
        }
        return true
    }

    /** The on-screen button: plain hold-to-talk, no latch. */
    fun buttonDown() = key(true)
    fun buttonUp() = key(false)

    /** The notification's Talk / Stop button (cannot sense a hold). */
    fun toggle() {
        main.post { act(keys.toggle(System.currentTimeMillis())) }
    }

    private fun key(down: Boolean) {
        main.post {
            val now = System.currentTimeMillis()
            act(if (down) keys.keyDown(now) else keys.keyUp(now))
            latched.value = keys.isLatched
        }
    }

    private fun act(action: WalkieKeyLogic.Action) {
        when (action) {
            WalkieKeyLogic.Action.START -> if (!startTalking()) keys.reset()
            WalkieKeyLogic.Action.STOP -> { MeshLog.d("walkie: talk key released"); stopTalking() }
            WalkieKeyLogic.Action.NONE -> Unit
        }
        latched.value = keys.isLatched
    }

    private fun startTalking(): Boolean {
        val st = _state.value
        val mode = ptt.state.value.mode
        if (mode == PttEngine.Mode.RECEIVING) {
            MeshLog.d("walkie: channel busy"); busy(); return false
        }
        if (!micAllowed() || androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            MeshLog.w("walkie: microphone not allowed now"); _events.tryEmit(Event.NO_MIC); buzz(BUZZ_BUSY); return false
        }
        val ch = st.channel
        if (ch == null) {
            MeshLog.w("walkie: no channel"); _events.tryEmit(Event.OUT_OF_RANGE); buzz(BUZZ_BUSY); return false
        }
        MeshLog.d("walkie: talk to ${st.endpoints.size} link(s), mode was $mode")
        if (mode == PttEngine.Mode.REPLAY) ptt.stopReplay()
        buzz(BUZZ_DOWN)
        if (mode == PttEngine.Mode.VOX) {
            ptt.forceOpen(true)
            return true
        }
        if (st.endpoints.isEmpty()) {
            // Nobody in range: a single friend still gets the words as text through the mesh.
            if (!ch.isGroup && ptt.voiceToTextAvailable()) {
                ptt.startRecording(ch.memberIds.first())
                return true
            }
            _events.tryEmit(Event.OUT_OF_RANGE); buzz(BUZZ_BUSY); return false
        }
        if (st.settings.rogerBeep) Tones.key(route.attributes())
        ptt.startTalking(st.endpoints, contactId = if (ch.isGroup) null else ch.memberIds.first(), groupId = if (ch.isGroup) ch.key.substring(2) else null)
        return true
    }

    private fun stopTalking() {
        buzz(BUZZ_UP)
        if (ptt.state.value.mode == PttEngine.Mode.VOX || vox != null) ptt.forceOpen(false) else ptt.stopTalking()
    }

    private fun busy() {
        _events.tryEmit(Event.BUSY)
        buzz(BUZZ_BUSY)
        if (settings.value.rogerBeep) Tones.busy(route.attributes())
    }

    // ---- reactions ----------------------------------------------------------

    private fun onPttState(mode: PttEngine.Mode) {
        val was = lastMode
        lastMode = mode
        if (was == mode) return
        val s = settings.value
        if (!s.enabled) return
        val talkEnded = was == PttEngine.Mode.TALKING && (mode == PttEngine.Mode.IDLE || mode == PttEngine.Mode.VOX)
        if (talkEnded && s.rogerBeep) Tones.roger(route.attributes())
        if (mode == PttEngine.Mode.RECEIVING && s.rogerBeep) Tones.chime(route.attributes())
        if (mode == PttEngine.Mode.IDLE && keys.isTransmitting) main.post { keys.reset(); latched.value = false } // the engine stopped by itself
    }

    private fun applySettings(s: WalkieSettings) {
        if (s.enabled) {
            route.apply(s.output, s.loud)
            ptt.playbackAttributes = { route.attributes() }
            if (mediaSession == null) main.post { mediaSession = openMediaSession() }
        } else {
            route.release()
            ptt.playbackAttributes = { route.attributes() }
            main.post { mediaSession?.let { runCatching { it.isActive = false; it.release() } }; mediaSession = null }
            syncVox(false, s.voxSensitivity, emptyList())
        }
    }

    private fun syncVox(want: Boolean, sensitivity: Int, endpoints: List<String>) {
        val g = vox
        if (want && endpoints.isNotEmpty() && micAllowed()) {
            if (g != null && voxEndpoints == endpoints) { g.setSensitivity(sensitivity); return }
            if (g != null) ptt.stopTalking() // audience changed: restart with the new links
            scope.launch {
                while (ptt.isCapturing) delay(50)
                val gate = VoxGate(sensitivity)
                vox = gate; voxEndpoints = endpoints
                val ch = _state.value.channel
                ptt.startVox(endpoints, contactId = ch?.takeIf { !it.isGroup }?.memberIds?.first(), groupId = ch?.takeIf { it.isGroup }?.key?.substring(2), gate = gate)
            }
        } else if (g != null) {
            vox = null; voxEndpoints = emptyList()
            ptt.stopTalking()
        }
    }

    /** The Walkie screen is on screen (VOX may arm) or not. */
    fun setScreenOpen(open: Boolean) {
        screenOpen.value = open
    }

    fun hasEarpiece(): Boolean = route.hasEarpiece()

    // ---- settings -----------------------------------------------------------

    suspend fun setEnabled(v: Boolean) = prefs.setEnabled(v)
    suspend fun setTalkKey(v: Int) = prefs.setTalkKey(v)
    suspend fun setRogerBeep(v: Boolean) = prefs.setRogerBeep(v)
    suspend fun setVoxEnabled(v: Boolean) = prefs.setVoxEnabled(v)
    suspend fun setVoxSensitivity(v: Int) = prefs.setVoxSensitivity(v)
    suspend fun setOutput(v: Int) = prefs.setOutput(v)
    suspend fun setLoud(v: Boolean) = prefs.setLoud(v)
    suspend fun setChannel(key: String) = prefs.setChannel(key)

    // ---- platform bits ------------------------------------------------------

    private fun openMediaSession(): MediaSession? = try {
        MediaSession(context, "Farhop walkie").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    @Suppress("DEPRECATION")
                    val ev = mediaButtonIntent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
                    return onMediaKey(ev)
                }
                override fun onPlay() = toggle()
                override fun onPause() = toggle()
                override fun onStop() = toggle()
            })
            // "Playing" makes us the session that receives headset buttons.
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP)
                    .setState(PlaybackState.STATE_PLAYING, 0, 1f)
                    .build(),
            )
            isActive = true
        }
    } catch (e: Exception) {
        MeshLog.w("media session failed", e); null
    }

    private fun readBattery(): Pair<Int, Boolean> {
        val i = runCatching { context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull() ?: return -1 to false
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else -1
        return pct to (i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
    }

    private val vibrator: Vibrator? by lazy {
        runCatching {
            if (Build.VERSION.SDK_INT >= 31) (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            else @Suppress("DEPRECATION") context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }.getOrNull()
    }

    private fun buzz(kind: Int) {
        val v = vibrator ?: return
        runCatching {
            v.vibrate(
                when (kind) {
                    BUZZ_DOWN -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
                    BUZZ_UP -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                    else -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK)
                },
            )
        }
    }

    companion object {
        private const val BUZZ_DOWN = 0
        private const val BUZZ_UP = 1
        private const val BUZZ_BUSY = 2

        fun channelKey(contactId: String) = "c:$contactId"
        fun groupKey(groupId: String) = "g:$groupId"
    }
}
