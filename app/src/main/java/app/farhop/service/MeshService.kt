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
import kotlinx.coroutines.launch

/**
 * Keeps the mesh alive as a foreground service (type connectedDevice) so
 * Android does not kill discovery while the user is in another app, and feeds
 * the engine's power policy with battery, charging and screen state. Voice is
 * only captured while the activity is visible, so the microphone type is added
 * to the manifest but not promoted here.
 */
class MeshService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var receiverRegistered = false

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
                return START_STICKY
            }
        }
        val container = MeshApp.container(this)
        if (!container.vault.isUnlocked) {
            // After a reboot the keys are gone until the passcode is entered; nothing to run yet.
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundCompat(buildServiceNotification())
        registerPowerInputs(container)
        container.doctor.start()
        container.engine.start()
        scope.launch { container.engine.incoming.collect { notifyIncoming(it) } }
        scope.launch { container.appForeground.collect { fg -> container.engine.updatePower { it.copy(foreground = fg) } } }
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
        super.onDestroy()
    }

    private fun startForegroundCompat(n: Notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun buildServiceNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, MeshService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, MeshApp.CHANNEL_MESH)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(getString(R.string.notification_mesh_title))
            .setContentText(getString(R.string.notification_mesh_text))
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .build()
    }

    private suspend fun notifyIncoming(m: IncomingMessage) {
        val settings = MeshApp.container(this).settings.current()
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
            app.farhop.mesh.IncomingKind.GROUP_MESSAGE -> (if (private) getString(R.string.notification_new_message) else m.groupName ?: "Group") to (if (private) "Open Farhop to read it" else "${m.contactName}: new message")
            else -> (if (private) getString(R.string.notification_new_message) else m.contactName) to (if (private) "Open Farhop to read it" else "New encrypted message")
        }
        val quiet = m.kind == app.farhop.mesh.IncomingKind.REQUEST || m.kind == app.farhop.mesh.IncomingKind.GROUP_INVITE
        val n = NotificationCompat.Builder(this, MeshApp.CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setSilent(quiet)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            NotificationManagerCompat.from(this).notify(m.contactId.hashCode(), n)
        }
    }

    companion object {
        private const val NOTIF_ID = 1001
        const val ACTION_STOP = "app.farhop.STOP"
        const val ACTION_BOOST = "app.farhop.BOOST"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, MeshService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, MeshService::class.java).setAction(ACTION_STOP))
        }

        fun boost(context: Context) {
            context.startService(Intent(context, MeshService::class.java).setAction(ACTION_BOOST))
        }
    }
}
