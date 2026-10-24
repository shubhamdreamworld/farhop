package app.farhop.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import app.farhop.ui.components.glow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Hexagon
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.farhop.BuildConfig
import app.farhop.audio.Transcriber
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
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun SettingsScreen(vm: MeshViewModel, state: MeshUiState, container: app.farhop.AppContainer, onOpenHelp: () -> Unit, onOpenSideload: () -> Unit = {}, onOpenTripPack: () -> Unit = {}) {
    val m = MaterialTheme.farhop
    val s = state.settings
    var showCode by remember { mutableStateOf(false) }
    var showAddFriend by remember { mutableStateOf(false) }
    var showStatus by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var changingPin by remember { mutableStateOf(false) }
    var confirmErase by remember { mutableStateOf(false) }
    val uiScope = rememberCoroutineScope()
    var advanced by remember { mutableStateOf(false) }
    val keystore = remember { vm.keystoreLevel() }
    val context = androidx.compose.ui.platform.LocalContext.current

    Column(Modifier.fillMaxSize()) {
        MeshHeader(title = "Settings", state = state)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Identity
            val me = state.identity
            if (me != null) {
                GlassCard(Modifier.fillMaxWidth(), accent = m.signal) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Avatar(name = me.name, hue = app.farhop.mesh.MeshEngine.hueOf(me.nodeIdHex), size = 56.dp, live = state.running)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(me.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.clickable { renaming = true })
                                    Spacer(Modifier.width(8.dp))
                                    Text(app.farhop.identity.NodeId.handle(me.nodeId), style = MaterialTheme.typography.titleSmall, color = m.textFaint)
                                }
                                Text(
                                    s.statusText.ifBlank { "Tap to set a status" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (s.statusText.isBlank()) m.textFaint else m.signal,
                                    modifier = Modifier.clickable { showStatus = true },
                                )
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
                            Pill("Quantum-safe", m.verified, icon = Icons.Rounded.Hexagon)
                        }
                    }
                }
            }

            SectionLabel("Get started", Modifier.padding(top = 12.dp))
            GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(0.dp)) {
                Column {
                    LinkRow("Add a friend", "Show or scan a code once, in person.") { showAddFriend = true }
                    Hairline()
                    LinkRow("Share the Farhop app", "Send the app itself over Bluetooth or Quick Share — no internet needed.") { app.farhop.util.ShareApp.share(context) }
                    Hairline()
                    LinkRow("Give Farhop to a phone nearby", "Open a hotspot from this phone; the other phone downloads the app from it. No internet, no app store.") { onOpenSideload() }
                    Hairline()
                    LinkRow("Trip pack (one QR for the whole team)", "Channels, groups, who to star and field settings in one code to scan at the trailhead.") { onOpenTripPack() }
                    Hairline()
                    LinkRow("How to use Farhop", "Nine short steps and what to do if something doesn't work.", onClick = onOpenHelp)
                }
            }

            SectionLabel("Privacy", Modifier.padding(top = 12.dp))
            GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(0.dp)) {
                Column {
                    ToggleRow("Let new people find me", "Phones around you see your name and can send a friend request. Off: only friends recognise you.", s.discoverable) { vm.setDiscoverable(it) }
                    Hairline()
                    ToggleRow("Share my position with friends", "A sealed ping every few minutes, for the radar. Friends only, never a server.", s.shareLocation) { vm.setShareLocation(it) }
                    Hairline()
                    ToggleRow("Private notifications", "Show \"New message\" without the sender's name.", s.privateNotifications) { vm.setPrivateNotifications(it) }
                    Hairline()
                    ToggleRow("Block screenshots", "Farhop's screens cannot be captured or shown in the app switcher.", s.blockScreenshots) { vm.setBlockScreenshots(it) }
                }
            }

            SectionLabel("Voice", Modifier.padding(top = 12.dp))
            WalkieCard(container.walkie)
            VoiceCard(vm, s.voiceTextLanguage)

            SectionLabel("Field", Modifier.padding(top = 12.dp))
            GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(0.dp)) {
                Column {
                    ToggleRow("Night mode", "Black screen with red light: keeps your night vision. Also on the Field tab.", s.nightMode) { vm.setNightMode(it) }
                    Hairline()
                    ToggleRow("Listen for SOS calls", "Hear a distress call from any Farhop phone nearby and pass it on. Costs almost nothing.", s.sosListen) { vm.setSosListen(it) }
                    Hairline()
                    ToggleRow("Play voice notes from starred friends out loud", "Like a radio: a note from a starred friend plays the moment it arrives.", s.autoPlayNotes) { vm.setAutoPlayNotes(it) }
                }
            }

            SectionLabel("Safety", Modifier.padding(top = 12.dp))
            SafetyCard(container)

            SectionLabel("On-device AI", Modifier.padding(top = 12.dp))
            AiCard(vm, container, s.aiHelp)

            SectionLabel("Battery", Modifier.padding(top = 12.dp))
            GlassCard(Modifier.fillMaxWidth()) {
                Column {
                    Text("How hard to look for phones", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Auto looks all the time while you use Farhop or charge, and in short bursts otherwise. Reachable looks more often; Saver looks less.",
                        style = MaterialTheme.typography.bodySmall,
                        color = m.textMuted,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ModeChip("Auto", s.powerMode == app.farhop.data.PowerMode.AUTO) { vm.setPowerMode(app.farhop.data.PowerMode.AUTO) }
                        ModeChip("Reachable", s.powerMode == app.farhop.data.PowerMode.REACHABLE) { vm.setPowerMode(app.farhop.data.PowerMode.REACHABLE) }
                        ModeChip("Saver", s.powerMode == app.farhop.data.PowerMode.SAVER) { vm.setPowerMode(app.farhop.data.PowerMode.SAVER) }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        when {
                            !state.running -> "Farhop is off"
                            state.schedule.advertiseOnly -> "Right now: visible to others, not looking (battery low)"
                            state.schedule.continuous -> "Right now: looking all the time"
                            else -> "Right now: looking ${state.schedule.onMs / 1000} s every ${(state.schedule.onMs + state.schedule.offMs) / 1000} s"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = m.signal,
                    )
                }
            }
            GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(0.dp)) {
                ToggleRow(
                    "Smart scanning (beta)",
                    "In the background, learn when people are usually around and look more often then, less when nobody comes by. Learned on this phone only.",
                    s.smartScan,
                ) { vm.setSmartScan(it) }
            }

            SectionLabel("Security", Modifier.padding(top = 12.dp))
            GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(0.dp)) {
                Column {
                    LinkRow("Change passcode", "Six digits. Five wrong tries in a row erase Farhop.") { changingPin = true }
                    Hairline()
                    LinkRow("Lock now", "Ask for the passcode the next time Farhop opens.") { vm.lockNow() }
                    Hairline()
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                        Text("Ask for passcode after", style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ModeChip("Right away", s.lockAfterMinutes == 0) { vm.setLockAfterMinutes(0) }
                            ModeChip("5 min", s.lockAfterMinutes == 5) { vm.setLockAfterMinutes(5) }
                            ModeChip("30 min", s.lockAfterMinutes == 30) { vm.setLockAfterMinutes(30) }
                        }
                    }
                    Hairline()
                    LinkRow("Erase everything", "Deletes identity, friends and messages; Farhop opens like a fresh install.") { confirmErase = true }
                }
            }

            Row(
                Modifier.fillMaxWidth().clickable { advanced = !advanced }.padding(top = 12.dp, bottom = 4.dp, start = 4.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionLabel("Advanced", Modifier.weight(1f))
                Text(if (advanced) "Hide" else "Show", style = MaterialTheme.typography.labelMedium, color = m.signal)
            }
            if (advanced) {
                GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(0.dp)) {
                    Column {
                        ToggleRow("Keep running in the background", "Stay reachable after you leave the app (a quiet notification is shown).", s.meshAutoStart) { vm.setAutoStart(it) }
                        Hairline()
                        ToggleRow("Carry messages for others", "Pass on sealed messages you cannot read. Costs a little battery and storage.", s.relayEnabled) { vm.setRelay(it) }
                        if (app.farhop.transport.WifiAwareTransport.supported(context)) {
                            Hairline()
                            ToggleRow("Fast Wi-Fi links (beta)", "Also use Wi-Fi Aware for direct Wi-Fi-speed links, on phones that support it. Costs some battery.", s.fastWifi) { vm.setFastWifi(it) }
                        }
                    }
                }
                GlassCard(Modifier.fillMaxWidth()) {
                    Column {
                        app.farhop.ui.components.NetworkStatusLine(container.doctor)
                        Spacer(Modifier.height(12.dp))
                        Hairline()
                        Spacer(Modifier.height(12.dp))
                        SliderRow("Message lifetime", "${s.ttlHours} h", s.ttlHours.toFloat(), 1f..336f, 0) { vm.setTtlHours(it.toInt()) }
                        Spacer(Modifier.height(10.dp))
                        SliderRow("Max relay hops", if (s.maxHops == 0) "direct only" else "${s.maxHops}", s.maxHops.toFloat(), 0f..16f, 15) { vm.setMaxHops(it.toInt()) }
                        Spacer(Modifier.height(10.dp))
                        SliderRow("Relay storage", "${s.storageQuotaMb} MB · ${formatBytes(state.heldBytes)} used", s.storageQuotaMb.toFloat(), 8f..512f, 0) { vm.setQuotaMb(it.toInt()) }
                        Spacer(Modifier.height(10.dp))
                        SliderRow("Spray copies", if (s.sprayCopies == 1) "direct only" else "${s.sprayCopies} copies", s.sprayCopies.toFloat(), 1f..8f, 6) { vm.setSprayCopies(it.toInt()) }
                        Text(
                            "Each relay gets half of the remaining copies, so a message fans out to a few carriers instead of flooding every phone.",
                            style = MaterialTheme.typography.bodySmall,
                            color = m.textMuted,
                        )
                    }
                }
                ResearchCard(container, state.identity?.nodeIdHex)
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
    if (showAddFriend) app.farhop.ui.components.AddFriendSheet(container, state.identity) { showAddFriend = false }
    if (showStatus) app.farhop.ui.components.StatusSheet(s.statusText, onSet = { v -> uiScope.launch { container.messages.setStatus(v) } }) { showStatus = false }
    if (changingPin) ChangePasscodeDialog(vm) { changingPin = false }
    if (confirmErase) {
        AlertDialog(
            onDismissRequest = { confirmErase = false },
            title = { Text("Erase everything?") },
            text = { Text("Your identity, friends, groups and messages are deleted from this phone and cannot be recovered. Farhop will open like a fresh install.") },
            confirmButton = { TextButton(onClick = { confirmErase = false; uiScope.launch { vm.eraseEverything(); app.farhop.ui.restartFresh(context) } }) { Text("Erase", color = m.danger) } },
            dismissButton = { TextButton(onClick = { confirmErase = false }) { Text("Cancel") } },
        )
    }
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

/**
 * One switch turns the phone into a walkie-talkie; the rest only appears once
 * it is on. Every row is one sentence of plain English.
 */
@Composable
private fun WalkieCard(walkie: app.farhop.audio.WalkieController) {
    val m = MaterialTheme.farhop
    val scope = rememberCoroutineScope()
    val w by walkie.settings.collectAsStateWithLifecycle()
    GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(0.dp), accent = if (w.enabled) m.signal else null) {
        Column {
            ToggleRow(
                "Walkie mode",
                "Hold the volume-down key to talk, even with the screen off or from a headset button. Tap it once to keep talking, tap again to stop.",
                w.enabled,
            ) { scope.launch { walkie.setEnabled(it) } }
            if (w.enabled) {
                Hairline()
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Text("Talk key", style = MaterialTheme.typography.titleSmall)
                    Text("Which volume key talks while Farhop is open. The other one still changes the volume.", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ModeChip("Volume down", w.talkKey == app.farhop.audio.TalkKey.VOLUME_DOWN) { scope.launch { walkie.setTalkKey(app.farhop.audio.TalkKey.VOLUME_DOWN) } }
                        ModeChip("Volume up", w.talkKey == app.farhop.audio.TalkKey.VOLUME_UP) { scope.launch { walkie.setTalkKey(app.farhop.audio.TalkKey.VOLUME_UP) } }
                    }
                }
                Hairline()
                ToggleRow("Radio sounds", "A short beep when you let go, a chime when someone starts talking, two low buzzes when the channel is busy.", w.rogerBeep) { scope.launch { walkie.setRogerBeep(it) } }
                Hairline()
                ToggleRow(
                    "Voice-activated (VOX)",
                    "Transmits by itself when you speak, hands free, while the Walkie screen is open. Off: only the key or the button transmits.",
                    w.voxEnabled,
                ) { scope.launch { walkie.setVoxEnabled(it) } }
                if (w.voxEnabled) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                        SliderRow(
                            "VOX sensitivity",
                            when { w.voxSensitivity < 34 -> "Low · needs a clear voice"; w.voxSensitivity < 67 -> "Medium"; else -> "High · picks up quiet speech" },
                            w.voxSensitivity.toFloat(), 0f..100f, 0,
                        ) { scope.launch { walkie.setVoxSensitivity(it.toInt()) } }
                        Text("Lower it if background noise keeps triggering it.", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
    }
}

/**
 * Voice-to-text language plus an honest status pill. The support query runs
 * against the system recogniser, so it is re-run whenever the language changes
 * or the user asks for a model download.
 */
@Composable
private fun VoiceCard(vm: MeshViewModel, languageSetting: String) {
    val m = MaterialTheme.farhop
    val scope = rememberCoroutineScope()
    val language = remember(languageSetting) { Transcriber.resolveLanguage(languageSetting) }
    var support by remember { mutableStateOf<Transcriber.Support?>(null) }
    var refresh by remember { mutableStateOf(0) }
    var picking by remember { mutableStateOf(false) }
    LaunchedEffect(language, refresh) {
        support = null
        support = vm.transcriber.support(language)
    }

    GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(0.dp)) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable { picking = true }.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Voice-to-text language", style = MaterialTheme.typography.titleSmall)
                    Text(
                        if (languageSetting.isBlank()) "Device default · ${languageLabel(language)}" else languageLabel(language),
                        style = MaterialTheme.typography.bodySmall,
                        color = m.textMuted,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text("Change", style = MaterialTheme.typography.labelLarge, color = m.signal)
            }
            Hairline()
            Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val sup = support
                val (label, color) = when (sup?.status) {
                    null -> "Checking offline recognition…" to m.textMuted
                    Transcriber.Status.INSTALLED -> "Offline recognition available" to m.signal
                    Transcriber.Status.DOWNLOADABLE -> "Offline recognition · language pack needed" to m.queued
                    Transcriber.Status.LANGUAGE_UNSUPPORTED -> "Offline recognition · ${languageLabel(language)} not supported" to m.danger
                    Transcriber.Status.NEEDS_ANDROID_13 -> "Offline recognition needs Android 13+" to m.danger
                    Transcriber.Status.NOT_ON_THIS_PHONE -> "Offline recognition not on this phone" to m.danger
                    Transcriber.Status.UNKNOWN -> "Offline recognition · status unknown" to m.textMuted
                }
                Pill(label, color)
                if (sup?.status == Transcriber.Status.DOWNLOADABLE) {
                    var requested by remember(language) { mutableStateOf(false) }
                    TextButton(
                        enabled = !requested,
                        contentPadding = PaddingValues(0.dp),
                        onClick = {
                            requested = true
                            scope.launch {
                                vm.transcriber.downloadModel(language)
                                kotlinx.coroutines.delay(4_000) // give the system a moment before asking again
                                refresh++
                            }
                        },
                    ) { Text(if (requested) "Download requested…" else "Download language pack for ${languageLabel(language)}", color = if (requested) m.textMuted else m.signal) }
                }
                Text(
                    "When a contact is out of range, a push-to-talk burst is turned into text by Android's on-device recogniser and sent as a message. " +
                        "Nothing is uploaded; the audio never leaves this phone. Needs Android 13 or newer and a phone that ships on-device speech recognition (Pixels and most phones with Google speech services do).",
                    style = MaterialTheme.typography.bodySmall,
                    color = m.textMuted,
                )
            }
        }
    }

    if (picking) {
        LanguageDialog(
            current = languageSetting,
            offered = support?.supported.orEmpty(),
            installed = support?.installed.orEmpty(),
            onPick = { vm.setVoiceTextLanguage(it); picking = false },
            onDismiss = { picking = false },
        )
    }
}

@Composable
private fun LanguageDialog(current: String, offered: List<String>, installed: List<String>, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val m = MaterialTheme.farhop
    var custom by remember { mutableStateOf(if (current.isNotBlank() && current !in offered) current else "") }
    // What the recogniser reports, else a short list of common tags so the row is never empty.
    val choices = remember(offered) { if (offered.isNotEmpty()) offered.sorted() else COMMON_LANGUAGES }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Voice-to-text language") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                LanguageRow("Device default", Locale.getDefault().toLanguageTag(), selected = current.isBlank()) { onPick("") }
                for (tag in choices) {
                    LanguageRow(languageLabel(tag), if (tag in installed) "$tag · installed" else tag, selected = tag.equals(current, ignoreCase = true)) { onPick(tag) }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = custom,
                    onValueChange = { if (it.length <= 35) custom = it },
                    singleLine = true,
                    label = { Text("Other (BCP-47 tag, e.g. hi-IN)") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { if (custom.isNotBlank()) onPick(custom.trim()) else onDismiss() }) { Text(if (custom.isNotBlank()) "Use ${custom.trim()}" else "Done", color = m.signal) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun LanguageRow(title: String, sub: String, selected: Boolean, onClick: () -> Unit) {
    val m = MaterialTheme.farhop
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (selected) m.signal else MaterialTheme.colorScheme.onSurface)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = m.textMuted)
        }
        if (selected) Text("✓", color = m.signal)
    }
}

private fun languageLabel(tag: String): String {
    val l = Locale.forLanguageTag(tag)
    val name = l.getDisplayName(Locale.getDefault())
    return if (name.isBlank() || name == tag) tag else name
}

private val COMMON_LANGUAGES = listOf(
    "en-US", "en-IN", "en-GB", "hi-IN", "bn-IN", "ta-IN", "te-IN", "mr-IN",
    "es-ES", "fr-FR", "de-DE", "pt-BR", "it-IT", "ru-RU", "ja-JP", "ko-KR", "zh-CN", "id-ID", "ar",
)

@Composable
private fun ChangePasscodeDialog(vm: MeshViewModel, onDismiss: () -> Unit) {
    val m = MaterialTheme.farhop
    val scope = rememberCoroutineScope()
    var old by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val digits = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword)
    val hide = androidx.compose.ui.text.input.PasswordVisualTransformation()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Change passcode") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = old, onValueChange = { if (it.length <= 6) old = it.filter(Char::isDigit) }, label = { Text("Current passcode") }, singleLine = true, keyboardOptions = digits, visualTransformation = hide)
                OutlinedTextField(value = new, onValueChange = { if (it.length <= 6) new = it.filter(Char::isDigit) }, label = { Text("New passcode (6 digits)") }, singleLine = true, keyboardOptions = digits, visualTransformation = hide)
                OutlinedTextField(value = again, onValueChange = { if (it.length <= 6) again = it.filter(Char::isDigit) }, label = { Text("New passcode again") }, singleLine = true, keyboardOptions = digits, visualTransformation = hide)
                if (error != null) Text(error!!, color = m.danger, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && old.length == 6 && new.length == 6 && again.length == 6, onClick = {
                if (new != again) { error = "The new passcodes don't match."; return@TextButton }
                busy = true
                scope.launch {
                    val ok = vm.changePasscode(old, new)
                    busy = false
                    if (ok) onDismiss() else error = "Current passcode is wrong."
                }
            }) { Text(if (busy) "Working…" else "Change", color = m.signal) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun LinkRow(title: String, body: String, onClick: () -> Unit) {
    val m = MaterialTheme.farhop
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodySmall, color = m.textMuted)
        }
        Spacer(Modifier.width(12.dp))
        androidx.compose.material3.Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = m.signal)
    }
}

@Composable
private fun ModeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val m = MaterialTheme.farhop
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        color = if (selected) m.onSignal else m.textMuted,
        modifier = Modifier
            .then(if (selected) Modifier.glow(m.signal, radius = 4.dp, alpha = 0.35f) else Modifier)
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) m.signal else m.surface3)
            .border(1.dp, if (selected) m.signal else m.lineBright, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .heightIn(min = 40.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    )
}

@Composable
private fun ToggleRow(title: String, body: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val m = MaterialTheme.farhop
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 14.dp),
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

/**
 * Check-in timer and fall detection for the person holding this phone. Off until used; the
 * alert goes only to the friends ticked here, over the mesh.
 */
@Composable
private fun SafetyCard(container: app.farhop.AppContainer) {
    val m = MaterialTheme.farhop
    val safety = container.safety
    val st by safety.state.collectAsStateWithLifecycle()
    val chosen by safety.contacts.collectAsStateWithLifecycle()
    val fall by safety.fallDetection.collectAsStateWithLifecycle()
    val friends by remember { container.db.contacts().observeFriends() }.collectAsStateWithLifecycle(initialValue = emptyList())
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var askFall by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(st) { while (st is app.farhop.safety.SafetyState.Counting) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(1_000) } }
    val picked = friends.filter { it.nodeId in chosen }
    GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(0.dp)) {
        Column {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Check-in timer", style = MaterialTheme.typography.titleSmall)
                when (val s = st) {
                    is app.farhop.safety.SafetyState.Counting -> {
                        val left = ((s.deadline - now) / 1000).coerceAtLeast(0)
                        Text(
                            (if (s.reason == app.farhop.safety.AlertReason.POSSIBLE_FALL) "Possible fall. Alert in " else "Alert in ") +
                                "%d:%02d:%02d".format(left / 3600, left / 60 % 60, left % 60) + " unless you tap I'm OK.",
                            style = MaterialTheme.typography.bodyMedium, color = m.signal,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ModeChip("I'm OK", false) { safety.imOk() }
                            if (s.reason == app.farhop.safety.AlertReason.MISSED_CHECK_IN) ModeChip("+30 min", false) { safety.extend(30 * 60_000L) }
                        }
                    }
                    is app.farhop.safety.SafetyState.Alerted -> {
                        Text("Alert sent to ${s.sentTo} friend${if (s.sentTo == 1) "" else "s"} at ${java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(s.at))}.", style = MaterialTheme.typography.bodyMedium, color = m.danger)
                        ModeChip("I'm OK, tell them", false) { safety.imOk() }
                    }
                    app.farhop.safety.SafetyState.Idle -> {
                        Text(
                            if (picked.isEmpty()) "Pick who gets the alert below, then start a timer. If you don't tap I'm OK in time, they get an alert with your last known position."
                            else "If you don't tap I'm OK in time, ${picked.joinToString { it.name }} get an alert with your last known position. Your phone rings a minute before.",
                            style = MaterialTheme.typography.bodySmall, color = m.textMuted,
                        )
                        if (picked.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for ((label, mins) in listOf("30 min" to 30, "1 h" to 60, "2 h" to 120, "4 h" to 240)) ModeChip(label, false) { safety.startCheckIn(mins * 60_000L) }
                        }
                    }
                }
            }
            Hairline()
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text("Who gets the alert", style = MaterialTheme.typography.titleSmall)
                if (friends.isEmpty()) Text("Add a friend first.", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
                for (f in friends) Row(
                    Modifier.fillMaxWidth().clickable { safety.setContacts(if (f.nodeId in chosen) chosen - f.nodeId else chosen + f.nodeId) }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.Checkbox(checked = f.nodeId in chosen, onCheckedChange = { on -> safety.setContacts(if (on) chosen + f.nodeId else chosen - f.nodeId) })
                    Text(f.name, style = MaterialTheme.typography.bodyMedium)
                }
            }
            Hairline()
            ToggleRow(
                "Fall detection (beta)",
                "If this phone feels a hard fall and then lies still, it asks \"Are you OK?\" for a minute, then alerts the friends above. Uses the motion sensor while Farhop runs; nothing is recorded.",
                fall,
            ) { on -> if (on) askFall = true else safety.setFallDetection(false) }
        }
    }
    if (askFall) AlertDialog(
        onDismissRequest = { askFall = false },
        title = { Text("Turn on fall detection?") },
        text = {
            Text(
                "This is for you, the person carrying this phone. Farhop watches this phone's motion sensor for a hard fall followed by stillness. " +
                    "Then it rings and asks if you are OK; if you don't answer within a minute, the friends you ticked get an alert with your last known position.\n\n" +
                    "Motion is never stored or sent. It uses a little battery while Farhop runs. It can miss a fall or ring after a hard drop of the phone.",
            )
        },
        confirmButton = { TextButton(enabled = picked.isNotEmpty(), onClick = { askFall = false; safety.setFallDetection(true) }) { Text(if (picked.isEmpty()) "Pick a friend first" else "Turn on", color = m.signal) } },
        dismissButton = { TextButton(onClick = { askFall = false }) { Text("Cancel") } },
    )
}

/**
 * On-device AI: the phone's built-in model if it has one, a model downloaded into Farhop if not,
 * and the switch that lets friends use it. Everything runs on phones, never on a server.
 */
@Composable
private fun AiCard(vm: MeshViewModel, container: app.farhop.AppContainer, aiHelp: Boolean) {
    val m = MaterialTheme.farhop
    val nanoStatus by container.nano.status.collectAsStateWithLifecycle()
    val local = container.localModel
    val localStatus by local.status.collectAsStateWithLifecycle()
    val spec by local.spec.collectAsStateWithLifecycle()
    val progress by local.progress.collectAsStateWithLifecycle()
    val useLocal by local.enabled.collectAsStateWithLifecycle()
    val queued by container.meshAi.queued.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf(false) }
    GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(0.dp)) {
        Column {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Built-in AI", style = MaterialTheme.typography.titleSmall)
                Text(
                    when (nanoStatus) {
                        app.farhop.ai.AiStatus.READY -> "Gemini Nano is on this phone (${container.nano.modelName ?: "ready"}). Translations run here."
                        app.farhop.ai.AiStatus.CHECKING -> "Checking…"
                        app.farhop.ai.AiStatus.DOWNLOADING -> "Android is still installing Gemini Nano."
                        else -> "This phone has no built-in AI. Download a model below, or a friend's phone can help."
                    },
                    style = MaterialTheme.typography.bodySmall, color = m.textMuted,
                )
            }
            if (nanoStatus != app.farhop.ai.AiStatus.READY || localStatus != app.farhop.ai.AiStatus.NEEDS_DOWNLOAD) {
                Hairline()
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Farhop AI model", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "A small open model, downloaded once (the only time Farhop uses the internet), then it works offline. It runs only while Farhop is open and leaves memory a minute after the last answer.",
                        style = MaterialTheme.typography.bodySmall, color = m.textMuted,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (o in app.farhop.ai.LocalModelSpec.entries) ModeChip(o.label + if (local.downloaded(o)) " ✓" else "", o == spec) { local.choose(o) }
                    }
                    Text((if (spec == app.farhop.ai.LocalModelSpec.DEFAULT) "Recommended. " else "") + "${spec.detail} · ${spec.mb} MB · licence ${spec.licence}", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
                    when (localStatus) {
                        app.farhop.ai.AiStatus.DOWNLOADING -> {
                            androidx.compose.material3.LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = m.signal)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Downloading ${(progress * 100).toInt()} % of ${spec.mb} MB", style = MaterialTheme.typography.labelMedium, color = m.signal, modifier = Modifier.weight(1f))
                                TextButton(onClick = { local.cancelDownload() }) { Text("Cancel", color = m.danger) }
                            }
                        }
                        app.farhop.ai.AiStatus.NEEDS_DOWNLOAD -> TextButton(onClick = { local.download() }) { Text("Download (${spec.mb} MB)", color = m.signal) }
                        else -> Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Downloaded · ${local.sizeMb(spec)} MB on this phone", style = MaterialTheme.typography.labelMedium, color = m.signal, modifier = Modifier.weight(1f))
                            TextButton(onClick = { confirmDelete = true }) { Text("Delete", color = m.danger) }
                        }
                    }
                }
                if (local.downloaded(spec)) {
                    Hairline()
                    ToggleRow("Use the downloaded model", if (nanoStatus == app.farhop.ai.AiStatus.READY) "The built-in AI answers first; this model only if it cannot." else "Translate with it on this phone.", useLocal) { local.setEnabled(it) }
                }
            }
            Hairline()
            ToggleRow(
                "Help friends with my phone's AI",
                "Friends linked to you can ask this phone to translate a message. Their text is read by the model here while Farhop is open, and not kept." +
                    if (queued > 0) " $queued waiting." else "",
                aiHelp,
            ) { vm.setAiHelp(it) }
        }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete the AI model?") },
        text = { Text("${spec.label} (${local.sizeMb(spec)} MB) is removed from this phone. You can download it again later.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; local.delete(spec) }) { Text("Delete", color = m.danger) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}

/**
 * Research mode: an opt-in log of link, routing and battery events for mesh research
 * (no message content, names or locations; ids are pseudonyms). Export is a zip the user
 * shares on purpose; nothing is ever sent automatically.
 */
@Composable
private fun ResearchCard(container: app.farhop.AppContainer, selfNodeId: String?) {
    val m = MaterialTheme.farhop
    val research = container.research
    val enabled by research.enabled.collectAsStateWithLifecycle()
    val code by research.studyCode.collectAsStateWithLifecycle()
    val stats by research.stats.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf(false) }
    var editingCode by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(0.dp)) {
        Column {
            ToggleRow(
                "Research mode",
                "Keep a private log of how the mesh behaves (links, routing, battery) to help research. No messages, names or places. Stays on this phone until you export it.",
                enabled,
            ) { on -> if (on) asking = true else research.setEnabled(false) }
            if (enabled || stats.events > 0) {
                Hairline()
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${"%,d".format(stats.events)} events · ${formatBytes(stats.bytes)}", style = MaterialTheme.typography.bodyMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Study code", style = MaterialTheme.typography.titleSmall)
                            Text("$code · phones in the same study use the same code so their logs line up", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
                        }
                        TextButton(onClick = { editingCode = true }) { Text("Change", color = m.signal) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(enabled = stats.events > 0, onClick = {
                            scope.launch {
                                val zip = research.export(selfNodeId)
                                val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", zip)
                                val send = android.content.Intent(android.content.Intent.ACTION_SEND)
                                    .setType("application/zip")
                                    .putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                runCatching { context.startActivity(android.content.Intent.createChooser(send, "Export research log")) }
                            }
                        }) { Text("Export", color = m.signal) }
                        TextButton(enabled = stats.events > 0, onClick = { confirmDelete = true }) { Text("Delete log", color = m.danger) }
                    }
                }
            }
        }
    }

    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("Turn on research mode?") },
        text = {
            Text(
                "Farhop will record when links open and close, which messages were handed on and delivered (sizes and timing only), scan settings and battery level.\n\n" +
                    "It never records message text, photos, names, keys or your location, and every phone id is replaced by a code.\n\n" +
                    "The log stays on this phone. It only leaves if you tap Export and share it yourself. You can delete it any time.",
            )
        },
        confirmButton = { TextButton(onClick = { asking = false; research.setEnabled(true) }) { Text("Turn on", color = m.signal) } },
        dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } },
    )
    if (editingCode) {
        var value by remember { mutableStateOf(code) }
        AlertDialog(
            onDismissRequest = { editingCode = false },
            title = { Text("Study code") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Use the code your study gave you. Phones with the same code produce matching codes for each other, so their logs can be merged.", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
                    OutlinedTextField(value = value, onValueChange = { if (it.length <= 32) value = it }, singleLine = true)
                }
            },
            confirmButton = { TextButton(enabled = value.trim().length >= 4, onClick = { research.setStudyCode(value); editingCode = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { editingCode = false }) { Text("Cancel") } },
        )
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete the research log?") },
        text = { Text("All recorded events on this phone are deleted. Research mode stays as it is.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; research.deleteAll() }) { Text("Delete", color = m.danger) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}
