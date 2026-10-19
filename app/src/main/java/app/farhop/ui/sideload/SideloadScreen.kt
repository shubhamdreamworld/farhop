package app.farhop.ui.sideload

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.farhop.AppContainer
import app.farhop.ui.qr.Qr
import app.farhop.ui.theme.farhop

/**
 * Give Farhop to a phone with no internet: this phone becomes a hotspot and
 * serves the app. Everything stops when the screen closes.
 */
@Composable
fun SideloadScreen(container: AppContainer, onBack: () -> Unit) {
    val m = MaterialTheme.farhop
    val hotspot by container.sideload.hotspot.collectAsStateWithLifecycle()
    val served by container.sideload.served.collectAsStateWithLifecycle()
    val error by container.sideload.error.collectAsStateWithLifecycle()
    DisposableEffect(Unit) {
        container.sideload.start()
        onDispose { container.sideload.stop() }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).windowInsetsPadding(WindowInsets.statusBars)) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
            Text("Give Farhop to a phone nearby", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val h = hotspot
            val err = error
            when {
                err != null -> Text(err, color = m.danger, style = MaterialTheme.typography.bodyLarge)
                h == null -> { CircularProgressIndicator(color = m.signal); Spacer(Modifier.height(12.dp)); Text("Opening a hotspot…", color = m.textMuted) }
                else -> {
                    val px = with(LocalDensity.current) { 240.dp.roundToPx() }
                    val bmp = remember(h.url) { Qr.bitmap("WIFI:T:WPA;S:${h.ssid};P:${h.password};;", px, 0xFF000000.toInt(), 0xFFFFFFFF.toInt()) }
                    Text("On the other phone", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Step("1", "Scan this code with the camera to join the hotspot, or join it by hand:")
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.clip(RoundedCornerShape(16.dp)).background(androidx.compose.ui.graphics.Color.White).padding(12.dp)) {
                        Image(bmp.asImageBitmap(), contentDescription = "Wi-Fi join code", modifier = Modifier.size(240.dp))
                    }
                    Spacer(Modifier.height(10.dp))
                    Mono("Network: ${h.ssid}")
                    Mono("Password: ${h.password}")
                    Spacer(Modifier.height(16.dp))
                    Step("2", "Open this address in its browser:")
                    Spacer(Modifier.height(6.dp))
                    Text(h.url, style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Monospace, color = m.signal, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(16.dp))
                    Step("3", "Tap Download, open the file, allow installs from the browser, tap Install.")
                    Spacer(Modifier.height(20.dp))
                    Text(if (served == 0) "Waiting for a download…" else "Downloaded $served time${if (served == 1) "" else "s"} ✓", style = MaterialTheme.typography.titleSmall, color = if (served == 0) m.textMuted else m.signal)
                    Spacer(Modifier.height(10.dp))
                    Text("The other phone needs no internet and no app store. Leave this screen to close the hotspot.", style = MaterialTheme.typography.bodySmall, color = m.textFaint)
                }
            }
        }
    }
}

@Composable
private fun Step(n: String, text: String) {
    val m = MaterialTheme.farhop
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Box(Modifier.size(26.dp).clip(RoundedCornerShape(99.dp)).background(m.signal), contentAlignment = Alignment.Center) { Text(n, color = m.onSignal, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium) }
        Spacer(Modifier.size(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun Mono(text: String) = Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyLarge)
