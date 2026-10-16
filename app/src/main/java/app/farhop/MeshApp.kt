package app.farhop

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.emoji2.bundled.BundledEmojiCompatConfig
import androidx.emoji2.text.EmojiCompat
import java.util.concurrent.Executor

class MeshApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // Bundled emoji font: every emoji, including the newest, renders on every phone without a download.
        EmojiCompat.init(BundledEmojiCompatConfig(this, Executor { it.run() }).setReplaceAll(true))
        container = AppContainer(this)
        createChannels()
    }

    private fun createChannels() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_MESH, getString(R.string.notification_channel_mesh), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.notification_channel_mesh_desc)
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_SOS, "SOS alarms", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Distress calls from friends and nearby phones"
                setBypassDnd(true)
                enableVibration(true)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_MESSAGES, getString(R.string.notification_channel_messages), NotificationManager.IMPORTANCE_HIGH).apply {
                description = getString(R.string.notification_channel_messages_desc)
            },
        )
    }

    companion object {
        const val CHANNEL_MESH = "mesh"
        const val CHANNEL_MESSAGES = "messages"
        const val CHANNEL_SOS = "sos"

        fun container(context: Context): AppContainer = (context.applicationContext as MeshApp).container
    }
}
