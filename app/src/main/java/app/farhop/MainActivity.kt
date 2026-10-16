package app.farhop

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import app.farhop.ui.FarhopApp
import app.farhop.ui.theme.FarhopTheme

class MainActivity : ComponentActivity() {

    private var openContactId by mutableStateOf<String?>(null)
    /** "sos" / "radar": a screen to open from a notification. */
    private var openScreen by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        openContactId = contactIdFrom(intent)
        openScreen = intent?.getStringExtra(EXTRA_OPEN)?.takeIf { it == "sos" || it == "radar" }
        val container = MeshApp.container(this)

        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = null)
            LaunchedEffect(settings?.blockScreenshots) {
                if (settings?.blockScreenshots == true) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
            FarhopTheme(night = settings?.nightMode == true) {
                FarhopApp(container = container, openContactId = openContactId, onContactOpened = { openContactId = null; intent?.removeExtra(EXTRA_CONTACT_ID) }, openScreen = openScreen, onScreenOpened = { openScreen = null; intent?.removeExtra(EXTRA_OPEN) })
            }
        }
    }

    private var stoppedAt = 0L

    /** Set while the camera, gallery picker or code scanner is in front: coming back from those is not "being away". */
    @Deprecated("Called by the activity-result machinery; kept to detect our own launches")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        MeshApp.container(this).ownActivityInFront = true
        super.startActivityForResult(intent, requestCode, options)
    }

    override fun onStart() {
        super.onStart()
        val c = MeshApp.container(this)
        c.appForeground.value = true
        // Auto-lock: ask for the passcode again after being away for the configured time.
        val own = c.ownActivityInFront
        c.ownActivityInFront = false
        if (stoppedAt > 0 && c.vault.isUnlocked && !own) {
            lifecycleScope.launch {
                val minutes = c.settings.current().lockAfterMinutes
                if (System.currentTimeMillis() - stoppedAt >= minutes * 60_000L) c.vault.lockUi()
            }
        }
    }

    override fun onStop() {
        MeshApp.container(this).appForeground.value = false
        stoppedAt = System.currentTimeMillis()
        super.onStop()
    }

    // Walkie mode: the chosen volume key is the talk key while Farhop is in front (volume works normally otherwise).
    // Nothing is touched before the vault is open: the walkie layer needs the database.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val c = MeshApp.container(this)
        return (c.vault.isUnlocked && c.walkie.onVolumeKey(keyCode, down = true, repeat = event.repeatCount)) || super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        val c = MeshApp.container(this)
        return (c.vault.isUnlocked && c.walkie.onVolumeKey(keyCode, down = false, repeat = 0)) || super.onKeyUp(keyCode, event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openContactId = contactIdFrom(intent)
        openScreen = intent.getStringExtra(EXTRA_OPEN)?.takeIf { it == "sos" || it == "radar" }
    }

    /** Any app can start this activity with extras; only a well-formed node id is honoured. */
    private fun contactIdFrom(intent: Intent?): String? =
        intent?.getStringExtra(EXTRA_CONTACT_ID)?.takeIf { NODE_ID_HEX.matches(it) }

    companion object {
        const val EXTRA_CONTACT_ID = "contactId"
        const val EXTRA_OPEN = "open"
        private val NODE_ID_HEX = Regex("^[0-9a-f]{32}$")
    }
}
