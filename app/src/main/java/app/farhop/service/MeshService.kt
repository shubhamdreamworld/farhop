package app.farhop.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.farhop.MainActivity
import app.farhop.MeshApp
import app.farhop.R
import app.farhop.mesh.IncomingMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps the mesh alive as a foreground service (type connectedDevice) so
 * Android does not kill discovery while the user is in another app, and feeds
 * the engine's power policy with battery, charging and screen state. Voice is
 * normally only captured while the activity is visible; with Walkie mode on
 * the service re-promotes itself with the microphone type (which Android 14+
 * only allows while the app is in front) so the talk key, a headset button
 * and the notification's Talk button work with the screen off.
 */
class MeshService : Service() {

    /** Same rule as the container's scope: a failing collector is logged, never fatal to the service. */
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            kotlinx.coroutines.CoroutineExceptionHandler { _, e -> app.farhop.util.MeshLog.e("service task failed", e) },
    )
    private var receiverRegistered = false
    private var started = false

    /** A notification button on a service that is not running must not leave a background service behind. */
    private fun actionDone(): Int {
        if (started) return START_STICKY
        stopSelf()
        return START_NOT_STICKY
    }

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val engine = MeshApp.container(context).engine
            when (intent.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                    val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
                    val pct = if (level >= 0 && scale > 0) level * 100 / scale else 100
                    engine.updatePower { it.copy(batteryPercent = pct, charging = plugged != 0) }
                }
                Intent.ACTION_SCREEN_ON -> engine.updatePower { it.copy(screenOn = true) }
                Intent.ACTION_SCREEN_OFF -> engine.updatePower { it.copy(screenOn = false) }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                MeshApp.container(this).let { if (it.vault.isUnlocked) it.engine.stop() }
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_BOOST -> {
                MeshApp.container(this).let { if (it.vault.isUnlocked) it.engine.boost() }
                return actionDone()
            }
            ACTION_TALK_TOGGLE -> {
                MeshApp.container(this).let { if (it.vault.isUnlocked) it.walkie.toggle() }
                return actionDone()
            }
            ACTION_IM_OK -> {
                MeshApp.container(this).let { if (it.vault.isUnlocked) it.safety.imOk() }
                return actionDone()
            }
            ACTION_ACCEPT -> {
                // "Accept" on a friend-request notification: say yes without opening the app.
                val id = intent.getStringExtra(MainActivity.EXTRA_CONTACT_ID)
                val c = MeshApp.container(this)
                if (id != null && c.vault.isUnlocked) scope.launch { c.engine.consent(id) }
                NotificationManagerCompat.from(this).cancel((id ?: "").hashCode())
                return actionDone()
            }
        }
        if (started) return START_STICKY // already running: a repeated start() must not stack collectors
        val container = MeshApp.container(this)
        if (!container.vault.isUnlocked) {
            // The system restarted us after killing the process: the keys are gone until the passcode
            // is entered, so nothing can run. Say so, or the phone looks reachable while it is not.
            notifyOffUntilUnlocked(this)
            stopSelf()
            return START_NOT_STICKY
        }
        started = true
        startForegroundCompat(buildServiceNotification())
        clearOffNotice(this)
        registerPowerInputs(container)
        container.doctor.start()
        container.engine.start()
        scope.launch { container.engine.incoming.collect { notifyIncoming(it) } }
        container.sos.start()
        container.safety.start()
        scope.launch {
            // Radio mode: a voice note from a starred friend plays out loud as soon as it is whole.
            container.engine.mediaArrived.collect { a ->
                if (a.starred && app.farhop.protocol.Media.isAudio(a.mime) && container.settings.current().autoPlayNotes) {
                    val bytes = container.engine.files.read(a.mediaId) ?: return@collect
                    runCatching { app.farhop.audio.Tones.chime(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION).build()) }
                    kotlinx.coroutines.delay(400)
                    container.ptt.playNote(bytes)
                }
            }
        }
        scope.launch {
            // Radar: a sealed "where I am" to every friend every few minutes while sharing is on.
            while (true) {
                val s = container.settings.current()
                if (s.shareLocation) {
                    val fix = runCatching { container.sos.locator.current(15_000) }.getOrNull()
                    if (fix != null) runCatching { container.engine.sendWaypoint(app.farhop.protocol.Waypoint(fix.lat, fix.lon, fix.accuracyM, null, 0, System.currentTimeMillis())) }
                }
                kotlinx.coroutines.delay(if (s.shareLocation) 3L * 60 * 1000 else 60_000L)
            }
        }
        scope.launch { container.sos.alarms.collect { alarm(it) } }
        scope.launch { container.appForeground.collect { fg -> container.engine.updatePower { it.copy(foreground = fg) } } }
        container.walkie.start()
        scope.launch {
            // Walkie mode: keep the notification's Talk/Stop button current and hold the microphone type while allowed.
            combine(container.walkie.state, container.ptt.state.map { it.mode }, container.appForeground) { w, mode, fg -> Triple(w, mode, fg) }
                .map { (w, mode, fg) -> WalkieFace(w.enabled, w.channelName, mode == app.farhop.audio.PttEngine.Mode.TALKING, fg && micPermitted()) }
                .distinctUntilChanged()
                .collect { face ->
                    if (face.enabled && face.foreground && !container.micServiceReady.value) {
                        // Needs RECORD_AUDIO already granted and the app in front (Android 14+ rules); otherwise try again next time.
                        container.micServiceReady.value = startForegroundCompat(buildServiceNotification(face), withMic = true)
                    } else if (!face.enabled && container.micServiceReady.value) {
                        startForegroundCompat(buildServiceNotification(face), withMic = false)
                        container.micServiceReady.value = false
                    } else if (Build.VERSION.SDK_INT < 33 ||
                        ContextCompat.checkSelfPermission(this@MeshService, android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                    ) {
                        // Without POST_NOTIFICATIONS the foreground notification stays as it was.
                        NotificationManagerCompat.from(this@MeshService).notify(NOTIF_ID, buildServiceNotification(face))
                    }
                }
        }
        return START_STICKY
    }

    private fun registerPowerInputs(container: app.farhop.AppContainer) {
        if (receiverRegistered) return
        receiverRegistered = true
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        // ACTION_BATTERY_CHANGED is sticky, so registering delivers the current level at once.
        ContextCompat.registerReceiver(this, powerReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        container.engine.updatePower { it.copy(screenOn = pm.isInteractive) }
    }

    override fun onDestroy() {
        if (receiverRegistered) runCatching { unregisterReceiver(powerReceiver) }
        receiverRegistered = false
        scope.cancel()
        MeshApp.container(this).micServiceReady.value = false
        super.onDestroy()
    }

    /** What the persistent notification shows for Walkie mode. */
    private data class WalkieFace(val enabled: Boolean, val channel: String, val transmitting: Boolean, val foreground: Boolean)

    private fun micPermitted(): Boolean =
        ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** Returns true when the service now holds the microphone type (false when it had to fall back). */
    /**
     * Connected-device always; microphone for Walkie mode; location while the app may use it, so an
     * SOS repeated (or a check-in alert fired) after the user left the screen can still read a
     * fix. Android refuses a type it does not allow right now (no permission, started from the
     * background on 14+): then the next, smaller set is tried. Location is only ever READ for the
     * user's own SOS / check-in / fall alert and the position sharing they turned on.
     */
    private fun startForegroundCompat(n: Notification, withMic: Boolean = false): Boolean {
        if (Build.VERSION.SDK_INT < 29) { startForeground(NOTIF_ID, n); return withMic }
        val base = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val mic = if (withMic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        val loc = if (app.farhop.ui.Permissions.granted(this, app.farhop.ui.Permissions.location)) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        for (type in listOf(base or mic or loc, base or mic, base).distinct()) {
            try {
                startForeground(NOTIF_ID, n, type)
                locationTyped = type and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION != 0
                return type and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE != 0
            } catch (e: Exception) {
                if (type == base) throw e
                app.farhop.util.MeshLog.w("foreground type $type refused; trying fewer", e)
            }
        }
        return false
    }

    /** True when the service may read the location from the background (diagnostics). */
    @Volatile private var locationTyped = false

    private fun buildServiceNotification(walkie: WalkieFace? = null): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, MeshService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(this, MeshApp.CHANNEL_MESH)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
        if (walkie?.enabled == true) {
            // Walkie mode: a Talk / Stop button that works from the lock screen. Shows the channel name, never content.
            val talk = PendingIntent.getService(
                this, 3, Intent(this, MeshService::class.java).setAction(ACTION_TALK_TOGGLE), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.setContentTitle(if (walkie.transmitting) "Transmitting · ${walkie.channel}" else "Walkie · ${walkie.channel}")
                .setContentText(if (walkie.transmitting) "Tap Stop when you are done" else "Tap Talk, or hold the talk key or your headset button")
                .addAction(0, if (walkie.transmitting) "Stop" else "Talk", talk)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        } else {
            b.setContentTitle(getString(R.string.notification_mesh_title))
                .setContentText(getString(R.string.notification_mesh_text))
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
        }
        return b.addAction(0, "Stop mesh", stop).build()
    }

    private suspend fun notifyIncoming(m: IncomingMessage) {
        val container = MeshApp.container(this)
        // The chat that is open on screen shows the message itself; no banner on top of it.
        if (m.kind == app.farhop.mesh.IncomingKind.MESSAGE && container.appForeground.value && container.currentChatId.value == m.contactId) return
        val settings = container.settings.current()
        val open = PendingIntent.getActivity(
            this, 2,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_CONTACT_ID, m.contactId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val private = settings.privateNotifications
        val (title, text) = when (m.kind) {
            app.farhop.mesh.IncomingKind.REQUEST -> "Friend request" to (if (private) "Someone nearby wants to be friends" else "${m.contactName} wants to be friends")
            app.farhop.mesh.IncomingKind.ACCEPTED -> "You're now friends" to (if (private) "A request was accepted" else "${m.contactName} accepted your request")
            app.farhop.mesh.IncomingKind.GROUP_INVITE -> "Group invite" to (if (private) "You were invited to a group" else "${m.contactName} invited you to ${m.groupName}")
            app.farhop.mesh.IncomingKind.CHANNEL_MESSAGE -> (if (private) getString(R.string.notification_new_message) else m.groupName ?: "Channel") to (if (private) "Open Farhop to read it" else "${m.contactName}: new message")
            app.farhop.mesh.IncomingKind.WAYPOINT -> "Pin from ${if (private) "a friend" else m.contactName}" to (if (private) "Open the radar to see it" else (m.groupName ?: "A place to find"))
            app.farhop.mesh.IncomingKind.GROUP_MESSAGE -> (if (private) getString(R.string.notification_new_message) else m.groupName ?: "Group") to (if (private) "Open Farhop to read it" else "${m.contactName}: new message")
            else -> (if (private) getString(R.string.notification_new_message) else m.contactName) to (if (private) "Open Farhop to read it" else "New encrypted message")
        }
        val quiet = m.kind == app.farhop.mesh.IncomingKind.GROUP_INVITE
        val builder = NotificationCompat.Builder(this, MeshApp.CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setSilent(quiet)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        if (m.kind == app.farhop.mesh.IncomingKind.REQUEST) {
            val accept = PendingIntent.getService(
                this, m.contactId.hashCode(),
                Intent(this, MeshService::class.java).setAction(ACTION_ACCEPT).putExtra(MainActivity.EXTRA_CONTACT_ID, m.contactId),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(0, "Accept", accept)
            builder.addAction(0, "Open", open)
        }
        val n = builder.build()
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            NotificationManagerCompat.from(this).notify(m.contactId.hashCode(), n)
        }
    }

    /** When each friend's sealed call last arrived: the open-channel copy of the same call must not replace it. */
    private val friendCallAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** A distress call: loud tone, vibration and a notification that opens the SOS screen, however the phone is set. */
    private fun alarm(ev: app.farhop.data.db.SosEventEntity) {
        // A friend's SOS comes twice: sealed to us (name, note, accuracy) and on the open channel
        // (anonymous, for strangers). Both used one notification id, so whichever came second won:
        // usually the anonymous copy, "SOS nearby · Someone needs help". The sealed one wins now.
        val now = System.currentTimeMillis()
        if (ev.tier == 0) friendCallAt[ev.senderId] = now
        else if (now - (friendCallAt[ev.senderId] ?: 0L) < FRIEND_CALL_COVERS_MS) return
        val attrs = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ALARM).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        runCatching { app.farhop.audio.Tones.alarm(attrs) }
        runCatching {
            // VibratorManager exists from Android 12 only; older phones use the plain Vibrator service.
            val v: android.os.Vibrator? = if (Build.VERSION.SDK_INT >= 31) getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
            else @Suppress("DEPRECATION") (getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator)
            v?.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 400, 150, 400, 150, 800), -1))
        }
        val open = PendingIntent.getActivity(this, 7, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN, "sos"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val where = app.farhop.sos.SosPosition.sane(ev.lat, ev.lon, ev.accuracyM)?.let { " · at " + app.farhop.sos.SosPosition.describe(it.lat, it.lon, it.accuracyM, ev.fixAt, System.currentTimeMillis()) } ?: " · no position sent"
        val n = NotificationCompat.Builder(this, MeshApp.CHANNEL_SOS)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(if (ev.tier == 0) "SOS from ${ev.senderName}" else "SOS nearby")
            .setContentText((ev.note ?: "Someone needs help") + where + (ev.battery?.let { " · battery $it%" } ?: ""))
            .setStyle(NotificationCompat.BigTextStyle().bigText((ev.note ?: "Someone needs help") + where + (ev.battery?.let { " · battery $it%" } ?: "")))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            NotificationManagerCompat.from(this).notify(("sos" + ev.senderId).hashCode(), n)
        }
    }

    companion object {
        private const val NOTIF_ID = 1001
        /** The open-channel copy of a friend's call is not announced again for this long. */
        private const val FRIEND_CALL_COVERS_MS = 60L * 60 * 1000
        const val ACTION_STOP = "app.farhop.STOP"
        const val ACTION_BOOST = "app.farhop.BOOST"
        const val ACTION_TALK_TOGGLE = "app.farhop.TALK_TOGGLE"
        const val ACTION_ACCEPT = "app.farhop.ACCEPT"
        const val ACTION_IM_OK = "app.farhop.IM_OK"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, MeshService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, MeshService::class.java).setAction(ACTION_STOP))
        }

        fun boost(context: Context) {
            context.startService(Intent(context, MeshService::class.java).setAction(ACTION_BOOST))
        }

        private const val OFF_NOTIF_ID = 1002

        /**
         * After a reboot, or after Android killed the process in the background, the mesh cannot
         * restart by itself: its keys need the passcode. For anyone who asked to stay reachable,
         * a loud notification says so instead of leaving them silently offline.
         */
        fun notifyOffUntilUnlocked(context: Context) {
            val s = runCatching { kotlinx.coroutines.runBlocking { MeshApp.container(context).settings.current() } }.getOrNull() ?: return
            if (!s.onboarded || !s.meshAutoStart) return
            if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
            val open = PendingIntent.getActivity(context, 4, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(context, MeshApp.CHANNEL_MESSAGES)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle("Farhop is off")
                .setContentText("Nobody can reach you. Tap and enter your passcode to reconnect.")
                .setContentIntent(open)
                .setAutoCancel(true)
                .setOngoing(false)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .build()
            NotificationManagerCompat.from(context).notify(OFF_NOTIF_ID, n)
        }

        /** Unlocked and running again: the warning is no longer true. */
        fun clearOffNotice(context: Context) = NotificationManagerCompat.from(context).cancel(OFF_NOTIF_ID)
    }
}
