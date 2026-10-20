package app.farhop.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * After a restart the mesh needs the passcode before it can run. Without this the phone
 * would sit in a pocket, apparently fine, reachable by nobody.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        Thread {
            try { MeshService.notifyOffUntilUnlocked(context) } finally { pending.finish() }
        }.start()
    }
}
