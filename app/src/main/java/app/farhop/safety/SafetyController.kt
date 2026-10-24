package app.farhop.safety

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import app.farhop.MainActivity
import app.farhop.MeshApp
import app.farhop.R
import app.farhop.mesh.MeshEngine
import app.farhop.protocol.SosBody
import app.farhop.service.MeshService
import app.farhop.sos.Locator
import app.farhop.util.MeshLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Personal safety, for the person holding this phone only, off until they turn it on:
 *  - a check-in ("I'm OK") timer: if it runs out without a tap, the friends they chose get an
 *    alert over the mesh (a sealed SOS parcel to each, with the last known position);
 *  - fall detection (beta): a hard fall followed by stillness asks "Are you OK?" for a minute,
 *    then alerts the same friends.
 * The phone rings for the last minute either way, so a forgotten timer costs a tap, not a scare.
 * Nothing about motion is stored or sent; only the alert itself leaves the phone, and only to
 * the friends chosen here (never the open SOS channel).
 */
class SafetyController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val engine: () -> MeshEngine,
    private val locator: () -> Locator,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val prefs = context.getSharedPreferences("safety", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(restore())
    val state: StateFlow<SafetyState> = _state
    private val _contacts = MutableStateFlow(prefs.getStringSet(KEY_CONTACTS, emptySet())!!.toSet())
    /** The friends who get the alert. */
    val contacts: StateFlow<Set<String>> = _contacts
    private val _fallDetection = MutableStateFlow(prefs.getBoolean(KEY_FALL, false))
    val fallDetection: StateFlow<Boolean> = _fallDetection

    @Volatile private var warned = prefs.getBoolean(KEY_WARNED, false)
    private var ticker: Job? = null
    private var sensorsOn = false
    private val detector = FallDetector()

    /** Called once the mesh service runs: restores a running timer and the fall sensor. */
    fun start() {
        if (ticker != null) return
        ticker = scope.launch {
            while (true) { runCatching { tick() }.onFailure { MeshLog.w("safety tick failed", it) }; delay(1_000) }
        }
        updateSensors()
    }

    fun setContacts(ids: Set<String>) {
        _contacts.value = ids
        prefs.edit { putStringSet(KEY_CONTACTS, ids) }
    }

    fun setFallDetection(on: Boolean) {
        _fallDetection.value = on
        prefs.edit { putBoolean(KEY_FALL, on) }
        updateSensors()
    }

    /** Starts (or restarts) the check-in timer. */
    fun startCheckIn(durationMs: Long) = set(SafetyClock.start(AlertReason.MISSED_CHECK_IN, clock(), durationMs), warnedNow = false)

    /** More time: the ringing stops and starts again a minute before the new deadline. */
    fun extend(byMs: Long) {
        set(SafetyClock.extend(_state.value, byMs), warnedNow = false)
        quiet()
    }

    /** "I'm OK": stops the timer or the fall countdown; after an alert, tells the friends too. */
    fun imOk() {
        val was = _state.value
        set(SafetyState.Idle, warnedNow = false)
        quiet()
        if (was is SafetyState.Alerted && was.sentTo > 0) scope.launch {
            runCatching { engine().sendSosTo(SosBody(at = clock(), battery = battery(), cancel = true), _contacts.value) }
        }
    }

    private fun set(s: SafetyState, warnedNow: Boolean) {
        _state.value = s
        warned = warnedNow
        prefs.edit {
            putBoolean(KEY_WARNED, warnedNow)
            when (s) {
                is SafetyState.Counting -> { putString(KEY_REASON, s.reason.name); putLong(KEY_STARTED, s.startedAt); putLong(KEY_DEADLINE, s.deadline); remove(KEY_ALERTED) }
                is SafetyState.Alerted -> { putString(KEY_REASON, s.reason.name); putLong(KEY_ALERTED, s.at); putInt(KEY_SENT, s.sentTo); remove(KEY_DEADLINE) }
                SafetyState.Idle -> { remove(KEY_REASON); remove(KEY_DEADLINE); remove(KEY_ALERTED) }
            }
        }
    }

    private fun restore(): SafetyState {
        val reason = prefs.getString(KEY_REASON, null)?.let { r -> AlertReason.entries.firstOrNull { it.name == r } } ?: return SafetyState.Idle
        val alerted = prefs.getLong(KEY_ALERTED, 0)
        if (alerted > 0) return SafetyState.Alerted(reason, alerted, prefs.getInt(KEY_SENT, 0))
        val deadline = prefs.getLong(KEY_DEADLINE, 0)
        return if (deadline > 0) SafetyState.Counting(reason, prefs.getLong(KEY_STARTED, deadline), deadline) else SafetyState.Idle
    }

    private suspend fun tick() {
        val s = _state.value
        when (SafetyClock.action(s, clock(), warned)) {
            SafetyClock.Action.WARN -> { warned = true; prefs.edit { putBoolean(KEY_WARNED, true) }; ring(s as SafetyState.Counting) }
            SafetyClock.Action.ALERT -> alert(s as SafetyState.Counting)
            SafetyClock.Action.NONE -> Unit
        }
    }

    private suspend fun alert(s: SafetyState.Counting) {
        val ids = _contacts.value
        // At once with the last known position (never wait for the sky), then again with a fresh fix if one comes.
        val fix = runCatching { locator().lastKnown() }.getOrNull()
        val body = SosBody(fix?.lat, fix?.lon, fix?.accuracyM, battery(), s.reason.note, clock(), fixAt = fix?.at)
        val sent = if (ids.isEmpty()) 0 else runCatching { engine().sendSosTo(body, ids) }.onFailure { MeshLog.w("safety alert failed", it) }.getOrDefault(0)
        if (sent > 0) scope.launch {
            val fresh = runCatching { locator().current(FIX_TIMEOUT_MS) }.getOrNull()
            if (fresh != null && !fresh.stale && (fix == null || fresh.at > fix.at) && _state.value is SafetyState.Alerted) {
                runCatching { engine().sendSosTo(SosBody(fresh.lat, fresh.lon, fresh.accuracyM, battery(), s.reason.note, clock(), fixAt = fresh.at), ids) }
            }
        }
        MeshLog.d("safety alert (${s.reason}) sealed for $sent friend(s)")
        set(SafetyState.Alerted(s.reason, clock(), sent), warnedNow = true)
        notifySelf("Alert sent to $sent friend${if (sent == 1) "" else "s"}", "Tap \"I'm OK\" to tell them you are fine.", sound = false)
    }

    // ---- fall detection ------------------------------------------------------------------

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            if (detector.onSample(e.timestamp / 1_000_000, e.values[0], e.values[1], e.values[2])) onFall()
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private fun updateSensors() {
        val sm = context.getSystemService(SensorManager::class.java) ?: return
        val want = _fallDetection.value && ticker != null
        if (want == sensorsOn) return
        if (want) {
            val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
            // ~50 Hz, delivered in batches of up to a second so the processor can sleep in between.
            sensorsOn = sm.registerListener(listener, acc, 20_000, 1_000_000)
        } else {
            sm.unregisterListener(listener); sensorsOn = false
        }
    }

    /** A fall was felt: ask, and alert if nobody answers. */
    internal fun onFall() {
        if (_state.value is SafetyState.Counting && (_state.value as SafetyState.Counting).reason == AlertReason.POSSIBLE_FALL) return
        if (_state.value is SafetyState.Alerted) return
        val s = SafetyClock.start(AlertReason.POSSIBLE_FALL, clock(), SafetyClock.FALL_GRACE_MS)
        set(s, warnedNow = true)
        ring(s)
    }

    // ---- telling the person --------------------------------------------------------------

    private fun ring(s: SafetyState.Counting) {
        val title = if (s.reason == AlertReason.POSSIBLE_FALL) "Are you OK? It looked like a fall" else "Check-in due in a minute"
        notifySelf(title, "Tap \"I'm OK\" or your friends get an alert.", sound = true)
    }

    private fun notifySelf(title: String, text: String, sound: Boolean) {
        if (sound) {
            val attrs = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ALARM).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            runCatching { app.farhop.audio.Tones.alarm(attrs) }
            runCatching {
                val v: android.os.Vibrator? = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
                else @Suppress("DEPRECATION") (context.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator)
                v?.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 600, 300, 600, 300, 600), -1))
            }
        }
        val ok = PendingIntent.getService(context, 21, Intent(context, MeshService::class.java).setAction(MeshService.ACTION_IM_OK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(context, 22, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(context, MeshApp.CHANNEL_SOS)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .addAction(0, "I'm OK", ok)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            NotificationManagerCompat.from(context).notify(NOTIF_ID, n)
        }
    }

    private fun quiet() = NotificationManagerCompat.from(context).cancel(NOTIF_ID)

    private fun battery(): Int? = (context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager)
        ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }

    private companion object {
        const val NOTIF_ID = 1201
        const val FIX_TIMEOUT_MS = 20_000L
        const val KEY_CONTACTS = "contacts"
        const val KEY_FALL = "fall"
        const val KEY_REASON = "reason"
        const val KEY_STARTED = "started"
        const val KEY_DEADLINE = "deadline"
        const val KEY_ALERTED = "alerted"
        const val KEY_SENT = "sent"
        const val KEY_WARNED = "warned"
    }
}
