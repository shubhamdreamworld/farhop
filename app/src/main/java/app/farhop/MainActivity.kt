package app.farhop

import android.content.Intent
import android.os.Bundle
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
import app.farhop.ui.FarhopApp
import app.farhop.ui.theme.FarhopTheme

class MainActivity : ComponentActivity() {

    private var openContactId by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        openContactId = intent?.getStringExtra(EXTRA_CONTACT_ID)
        val container = MeshApp.container(this)

        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = null)
            LaunchedEffect(settings?.blockScreenshots) {
                if (settings?.blockScreenshots == true) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
            FarhopTheme {
                FarhopApp(container = container, openContactId = openContactId)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        MeshApp.container(this).appForeground.value = true
    }

    override fun onStop() {
        MeshApp.container(this).appForeground.value = false
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openContactId = intent.getStringExtra(EXTRA_CONTACT_ID)
    }

    companion object {
        const val EXTRA_CONTACT_ID = "contactId"
    }
}
