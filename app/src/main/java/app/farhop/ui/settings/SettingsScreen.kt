package app.farhop.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.farhop.BuildConfig
import app.farhop.security.KeystoreWrap
import app.farhop.ui.MeshUiState
import app.farhop.ui.MeshViewModel
import app.farhop.ui.components.Avatar
import app.farhop.ui.components.GlassCard
import app.farhop.ui.components.Hairline
import app.farhop.ui.components.MeshHeader
import app.farhop.ui.components.Pill
import app.farhop.ui.components.SectionLabel
import app.farhop.ui.components.formatBytes
import app.farhop.ui.contact.MyCodeSheet
import app.farhop.ui.theme.farhop
import app.farhop.util.groupedFingerprint

@Composable
fun SettingsScreen(vm: MeshViewModel, state: MeshUiState) {
    val m = MaterialTheme.farhop
    val s = state.settings
    var showCode by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    val keystore = remember { vm.keystoreLevel() }

    Column(Modifier.fillMaxSize()) {
        MeshHeader(title = "Settings", state = state)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Identity
            val me = state.identity
            if (me != null) {
                GlassCard(Modifier.fillMaxWidth()) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Avatar(name = me.name, hue = app.farhop.mesh.MeshEngine.hueOf(me.nodeIdHex), size = 56.dp)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(me.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.clickable { renaming = true })
                                Text("Tap name to change", style = MaterialTheme.typography.bodySmall, color = m.textFaint)
                            }
                            TextButton(onClick = { showCode = true }) { Text("My code", color = m.signal) }
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            me.fingerprint.groupedFingerprint(),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = m.textMuted,
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val (label, color) = when (keystore) {
                                KeystoreWrap.Level.STRONGBOX -> "Keys in StrongBox" to m.signal
                                KeystoreWrap.Level.TEE -> "Keys in secure hardware" to m.signal
                                KeystoreWrap.Level.SOFTWARE -> "Keys in software keystore" to m.queued
                                KeystoreWrap.Level.UNKNOWN -> "Keystore level unknown" to m.textMuted
                            }
                            Pill(label, color)
                            Pill("Ed25519 · X25519", m.textMuted)
                        }
                    }
                }
            }

            SectionLabel("Mesh", Modifier.padding(top = 12.dp))
            GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(0.dp)) {
                Column {
                    ToggleRow("Carry messages for others", "Store and forward encrypted bundles you cannot read. Costs a little battery and storage.", s.relayEnabled) { vm.setRelay(it) }
                    Hairline()
                    ToggleRow("Keep mesh running", "Stay discoverable after you leave the app (a quiet notification is shown).", s.meshAutoStart) { vm.setAutoStart(it) }
                }
            }

            SectionLabel("Delivery", Modifier.padding(top = 12.dp))
            GlassCard(Modifier.fillMaxWidth()) {
                Column {
                    SliderRow("Message lifetime", "${s.ttlHours} h", s.ttlHours.toFloat(), 1f..336f, 0) { vm.setTtlHours(it.toInt()) }
                    Spacer(Modifier.height(10.dp))
                    SliderRow("Max relay hops", if (s.maxHops == 0) "direct only" else "${s.maxHops}", s.maxHops.toFloat(), 0f..16f, 15) { vm.setMaxHops(it.toInt()) }
                    Spacer(Modifier.height(10.dp))
                    SliderRow("Relay storage", "${s.storageQuotaMb} MB · ${formatBytes(state.heldBytes)} used", s.storageQuotaMb.toFloat(), 8f..512f, 0) { vm.setQuotaMb(it.toInt()) }
                }
            }

            SectionLabel("Privacy", Modifier.padding(top = 12.dp))
            GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(0.dp)) {
                Column {
                    ToggleRow("Private notifications", "Show \"New message\" without the sender's name.", s.privateNotifications) { vm.setPrivateNotifications(it) }
                    Hairline()
                    ToggleRow("Block screenshots", "Marks Farhop's screens as secure. Not a guarantee against a compromised phone.", s.blockScreenshots) { vm.setBlockScreenshots(it) }
                }
            }

            SectionLabel("About", Modifier.padding(top = 12.dp))
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Farhop ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleSmall)
                    Text("Wire protocol v${app.farhop.protocol.Wire.VERSION} · Nearby Connections P2P cluster · CBOR bundles", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
                    Text("No server, no account, no analytics. Everything stays on this phone and the phones you link with.", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showCode) state.identity?.let { MyCodeSheet(it) { showCode = false } }
    if (renaming) {
        var name by remember { mutableStateOf(state.identity?.name ?: "") }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Your name") },
            text = { OutlinedTextField(value = name, onValueChange = { if (it.length <= 32) name = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { if (name.trim().length >= 2) vm.rename(name); renaming = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ToggleRow(title: String, body: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val m = MaterialTheme.farhop
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodySmall, color = m.textMuted)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = m.signal, checkedThumbColor = m.onSignal, uncheckedTrackColor = m.surface4, uncheckedThumbColor = m.textMuted, uncheckedBorderColor = m.line),
        )
    }
}

@Composable
private fun SliderRow(title: String, value: String, current: Float, range: ClosedFloatingPointRange<Float>, steps: Int, onChange: (Float) -> Unit) {
    val m = MaterialTheme.farhop
    var local by remember(current) { mutableStateOf(current) }
    Column {
        Row {
            Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text(value, style = MaterialTheme.typography.labelMedium, color = m.signal)
        }
        Slider(
            value = local,
            onValueChange = { local = it },
            onValueChangeFinished = { onChange(local) },
            valueRange = range,
            steps = steps,
            colors = SliderDefaults.colors(thumbColor = m.signal, activeTrackColor = m.signal, inactiveTrackColor = m.surface4),
        )
    }
}
