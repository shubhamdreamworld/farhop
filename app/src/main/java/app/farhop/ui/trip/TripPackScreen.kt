package app.farhop.ui.trip

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.farhop.AppContainer
import app.farhop.protocol.TripPack
import app.farhop.ui.MeshUiState
import app.farhop.ui.components.Hairline
import app.farhop.ui.qr.Qr
import app.farhop.ui.theme.farhop
import kotlinx.coroutines.launch

/**
 * Build one QR for the whole team: channels (name, passphrase, lifetime),
 * groups to hand out with their member keys, friends to star, and field
 * settings. Teammates scan it from Add a friend → Scan.
 */
@Composable
fun TripPackScreen(container: AppContainer, state: MeshUiState, onBack: () -> Unit) {
    val m = MaterialTheme.farhop
    val scope = rememberCoroutineScope()
    val friends by remember() { container.messages.friends() }.collectAsStateWithLifecycle(initialValue = emptyList())
    var name by remember { mutableStateOf("") }
    val channels = remember { mutableStateListOf(Triple("basecamp", "", 72)) }
    var groups by remember { mutableStateOf<List<TripPack.Group>>(emptyList()) }
    val pickedGroups = remember { mutableStateListOf<String>() }
    val pickedStars = remember { mutableStateListOf<String>() }
    var shareLocation by remember { mutableStateOf(true) }
    var sosListen by remember { mutableStateOf(true) }
    var qr by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { groups = container.messages.groupsForPack() }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).windowInsetsPadding(WindowInsets.statusBars)) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (qr != null) qr = null else onBack() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
            Text("Trip pack", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        }
        val code = qr
        if (code != null) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val px = with(LocalDensity.current) { 300.dp.roundToPx() }
                val bmp = remember(code) { Qr.bitmap(code, px, 0xFF000000.toInt(), 0xFFFFFFFF.toInt()) }
                Text(name.ifBlank { "Trip" }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text("Teammates: Add a friend → Scan their code. One scan joins the channels, stores the groups and applies the settings.", style = MaterialTheme.typography.bodyMedium, color = m.textMuted)
                Spacer(Modifier.height(14.dp))
                Box(Modifier.clip(RoundedCornerShape(16.dp)).background(Color.White).padding(12.dp)) { Image(bmp.asImageBitmap(), contentDescription = "Trip pack code", modifier = Modifier.size(300.dp)) }
                Spacer(Modifier.height(10.dp))
                Text("${code.length} characters · a dense code, hold the phone steady", style = MaterialTheme.typography.labelSmall, color = m.textFaint)
            }
            return@Column
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp)) {
            OutlinedTextField(value = name, onValueChange = { name = it.take(40) }, label = { Text("Trip name") }, placeholder = { Text("Annapurna base camp") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(16.dp))
            Text("Channels", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("Rooms everyone joins. Choose a passphrase of 4+ characters; the pack carries it.", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
            channels.forEachIndexed { i, (cn, cp, hours) ->
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = cn, onValueChange = { channels[i] = Triple(it.take(32), cp, hours) }, label = { Text("#name") }, singleLine = true, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(value = cp, onValueChange = { channels[i] = Triple(cn, it.take(64), hours) }, label = { Text("passphrase") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                    listOf(12, 24, 72).forEach { h ->
                        val sel = hours == h
                        Text("$h h", color = if (sel) m.onSignal else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(if (sel) m.signal else m.surface3).clickable { channels[i] = Triple(cn, cp, h) }.padding(horizontal = 12.dp, vertical = 6.dp))
                    }
                    Spacer(Modifier.weight(1f))
                    if (channels.size > 1) TextButton(onClick = { channels.removeAt(i) }) { Text("Remove", color = m.danger) }
                }
            }
            if (channels.size < 8) TextButton(onClick = { channels.add(Triple("", "", 24)) }) { Text("+ Another channel", color = m.signal) }
            Spacer(Modifier.height(12.dp)); Hairline(); Spacer(Modifier.height(12.dp))
            Text("Groups to hand out", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (groups.isEmpty()) Text("You have no groups yet. Create one from Chats first.", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
            groups.forEach { g ->
                val id = g.id.joinToString("") { "%02x".format(it) }
                Row(Modifier.fillMaxWidth().clickable { if (id in pickedGroups) pickedGroups.remove(id) else pickedGroups.add(id) }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = id in pickedGroups, onCheckedChange = { if (it) pickedGroups.add(id) else pickedGroups.remove(id) })
                    Text("${g.name} · ${g.members.size} members", style = MaterialTheme.typography.bodyLarge)
                }
            }
            Spacer(Modifier.height(12.dp)); Hairline(); Spacer(Modifier.height(12.dp))
            Text("Star (emergency contacts)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("Their voice notes play out loud on every phone that scans.", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
            friends.forEach { f ->
                Row(Modifier.fillMaxWidth().clickable { if (f.nodeId in pickedStars) pickedStars.remove(f.nodeId) else pickedStars.add(f.nodeId) }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = f.nodeId in pickedStars, onCheckedChange = { if (it) pickedStars.add(f.nodeId) else pickedStars.remove(f.nodeId) })
                    Text(f.name, style = MaterialTheme.typography.bodyLarge)
                }
            }
            Spacer(Modifier.height(12.dp)); Hairline(); Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text("Share positions with friends", modifier = Modifier.weight(1f)); Switch(checked = shareLocation, onCheckedChange = { shareLocation = it }) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text("Listen for SOS beacons", modifier = Modifier.weight(1f)); Switch(checked = sosListen, onCheckedChange = { sosListen = it }) }
            error?.let { Spacer(Modifier.height(8.dp)); Text(it, color = m.danger, style = MaterialTheme.typography.bodySmall) }
            Spacer(Modifier.height(16.dp))
            app.farhop.ui.onboarding.PrimaryButton(text = "Make the code", onClick = {
                val chans = channels.filter { it.first.isNotBlank() }.map { TripPack.Channel(it.first.trim().removePrefix("#"), it.second.trim(), it.third) }
                if (chans.any { it.passphrase.length < 4 }) { error = "Every channel needs a passphrase of at least 4 characters."; return@PrimaryButton }
                val pack = TripPack(name = name.trim().ifEmpty { "Trip" }, channels = chans, groups = groups.filter { g -> g.id.joinToString("") { "%02x".format(it) } in pickedGroups }, star = pickedStars.toList(), shareLocation = shareLocation, sosListen = sosListen)
                val text = Qr.encodeTrip(pack)
                if (text == null) { error = "Too much for one code: fewer groups or members."; return@PrimaryButton }
                scope.launch { chans.forEach { container.messages.joinChannel(it.name, it.passphrase, it.hours * 60L * 60 * 1000) } }
                error = null; qr = text
            })
            Spacer(Modifier.height(24.dp))
        }
    }
}
