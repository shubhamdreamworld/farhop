package app.farhop.ui.onboarding

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.farhop.identity.LocalIdentity
import app.farhop.ui.MeshViewModel
import app.farhop.ui.Permissions
import app.farhop.ui.components.Gap
import app.farhop.ui.components.GlassCard
import app.farhop.ui.components.SignalRings
import app.farhop.ui.components.glow
import app.farhop.ui.components.glowShadow
import app.farhop.ui.components.voidBackground
import androidx.compose.foundation.layout.heightIn
import app.farhop.ui.theme.farhop
import app.farhop.util.groupedFingerprint
import kotlinx.coroutines.launch

/**
 * Three steps: name → key generation reveal → permissions. Nothing here
 * touches the network; the mesh starts only after the last step.
 */
@Composable
fun OnboardingScreen(vm: MeshViewModel, hasVault: Boolean, onDone: () -> Unit) {
    // Passcode first (it seals everything else), unless this phone already has one.
    var step by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(if (hasVault) 1 else 0) }
    var identity by remember { mutableStateOf<LocalIdentity?>(null) }
    val m = MaterialTheme.farhop

    Box(
        Modifier
            .fillMaxSize()
            .voidBackground(MaterialTheme.colorScheme.background, m.signal, m.isDark)
            .systemBarsPadding()
            .imePadding(),
    ) {
        AnimatedContent(
            targetState = step,
            transitionSpec = {
                (fadeIn(tween(260)) + slideInHorizontally(tween(320)) { it / 6 }) togetherWith
                    (fadeOut(tween(160)) + slideOutHorizontally(tween(260)) { -it / 8 })
            },
            label = "onboarding",
        ) { s ->
            when (s) {
                0 -> app.farhop.ui.lock.SetPasscodeScreen(vm, upgrading = false, onDone = { step = 1 })
                1 -> NameStep(onCreated = { identity = it; step = 2 }, vm = vm)
                2 -> KeysStep(identity, onNext = { step = 3 })
                3 -> VisibilityStep(vm = vm, onNext = { step = 4 })
                else -> PermissionsStep(onDone = onDone)
            }
        }
    }
}

@Composable
private fun NameStep(vm: MeshViewModel, onCreated: (LocalIdentity) -> Unit) {
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val m = MaterialTheme.farhop
    val create: () -> Unit = {
        if (name.trim().length >= 2 && !busy) {
            busy = true
            scope.launch { onCreated(vm.createIdentity(name)) }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(120.dp), contentAlignment = Alignment.Center) {
            SignalRings(Modifier.size(120.dp), rings = 3)
            Box(Modifier.size(22.dp).glow(m.signal, radius = 12.dp, alpha = 0.6f).background(m.signal, CircleShape))
        }
        Gap(28.dp)
        Text("Talk without\na network.", style = MaterialTheme.typography.displayMedium)
        Gap(12.dp)
        Text(
            "Farhop sends voice and messages phone to phone over Bluetooth and Wi-Fi, and lets nearby phones carry them further. No SIM, no server, no account.",
            style = MaterialTheme.typography.bodyLarge,
            color = m.textMuted,
        )
        Gap(36.dp)
        Text("What should people call you?", style = MaterialTheme.typography.titleMedium)
        Gap(10.dp)
        OutlinedTextField(
            value = name,
            onValueChange = { if (it.length <= 32) name = it },
            singleLine = true,
            placeholder = { Text("Your name") },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { create() }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = m.signal,
                unfocusedBorderColor = m.line,
                cursorColor = m.signal,
            ),
        )
        Gap(6.dp)
        Text("Shown to people you meet. You can change it later.", style = MaterialTheme.typography.bodySmall, color = m.textFaint)
        Gap(28.dp)
        PrimaryButton(text = if (busy) "Generating keys…" else "Create my identity", enabled = name.trim().length >= 2 && !busy, busy = busy, onClick = create)
        Gap(40.dp)
    }
}

@Composable
private fun KeysStep(identity: LocalIdentity?, onNext: () -> Unit) {
    val m = MaterialTheme.farhop
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Your keys live\nonly on this phone.", style = MaterialTheme.typography.displayMedium)
        Gap(12.dp)
        Text(
            "Farhop just generated a signing key and an encryption key for you. Messages are sealed for one recipient; relays in between can carry them but never read them.",
            style = MaterialTheme.typography.bodyLarge,
            color = m.textMuted,
        )
        Gap(28.dp)
        GlassCard(accent = m.signal) {
            Column {
                Text("YOUR FINGERPRINT", style = MaterialTheme.typography.labelSmall, color = m.textFaint)
                Gap(10.dp)
                Text(
                    identity?.fingerprint?.groupedFingerprint() ?: "",
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, lineHeight = androidx.compose.ui.unit.TextUnit(22f, androidx.compose.ui.unit.TextUnitType.Sp)),
                    color = m.signal,
                )
                Gap(12.dp)
                Text(
                    "When you meet someone, compare fingerprints or scan each other's code once. After that, a key change will be flagged.",
                    style = MaterialTheme.typography.bodySmall,
                    color = m.textMuted,
                )
            }
        }
        Gap(28.dp)
        PrimaryButton(text = "Continue", onClick = onNext)
        Gap(40.dp)
    }
}

/** The choice that decides whether nearby strangers see a name or just noise. */
@Composable
private fun VisibilityStep(vm: MeshViewModel, onNext: () -> Unit) {
    val m = MaterialTheme.farhop
    var open by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Who can see you\nnearby?", style = MaterialTheme.typography.displayMedium)
        Gap(12.dp)
        Text(
            "Either way, nobody can message you until you've both agreed to be friends. This only decides whether strangers' phones show your name.",
            style = MaterialTheme.typography.bodyLarge,
            color = m.textMuted,
        )
        Gap(28.dp)
        ChoiceCard(
            title = "Only friends",
            body = "Your name is invisible to strangers; their phones see random tags. You add friends by scanning each other's codes. Most private.",
            selected = !open,
            onClick = { open = false },
        )
        Gap(12.dp)
        ChoiceCard(
            title = "Anyone nearby with Farhop",
            body = "Other discoverable phones see your name and can send you a friend request to accept or ignore. Easiest for meeting people. You can switch any time.",
            selected = open,
            onClick = { open = true },
        )
        Gap(28.dp)
        PrimaryButton(text = "Continue", onClick = { vm.setDiscoverable(open); onNext() })
        Gap(40.dp)
    }
}

@Composable
private fun ChoiceCard(title: String, body: String, selected: Boolean, onClick: () -> Unit) {
    val m = MaterialTheme.farhop
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (selected) Modifier.glowShadow(m.signal, RoundedCornerShape(18.dp), 10.dp) else Modifier)
            .clip(RoundedCornerShape(18.dp))
            // Opaque on purpose: a tinted shadow shows through a translucent fill.
            .background(if (selected) m.signal.copy(alpha = 0.14f).compositeOver(m.surface2) else m.surface2)
            .border(1.dp, if (selected) m.signal else m.lineBright, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .heightIn(min = 64.dp)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = if (selected) m.signal else MaterialTheme.colorScheme.onSurface)
            Text(body, style = MaterialTheme.typography.bodySmall, color = m.textMuted)
        }
        Spacer(Modifier.width(10.dp))
        Box(
            Modifier.size(22.dp).background(if (selected) m.signal else m.surface3, CircleShape),
            contentAlignment = Alignment.Center,
        ) { if (selected) Icon(Icons.Rounded.Check, contentDescription = null, tint = m.onSignal, modifier = Modifier.size(14.dp)) }
    }
}

@Composable
private fun PermissionsStep(onDone: () -> Unit) {
    val context = LocalContext.current
    val m = MaterialTheme.farhop
    var meshOk by remember { mutableStateOf(Permissions.meshGranted(context)) }
    var micOk by remember { mutableStateOf(Permissions.micGranted(context)) }
    var notifOk by remember { mutableStateOf(Permissions.granted(context, Permissions.notifications())) }

    val meshLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { meshOk = Permissions.meshGranted(context) }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { micOk = Permissions.micGranted(context) }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { notifOk = Permissions.granted(context, Permissions.notifications()) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Four permissions,\nall local.", style = MaterialTheme.typography.displayMedium)
        Gap(12.dp)
        Text("Farhop never uses the internet or your location. These only let it reach phones around you.", style = MaterialTheme.typography.bodyLarge, color = m.textMuted)
        Gap(28.dp)
        PermissionRow(
            icon = Icons.Rounded.Bluetooth,
            title = "Nearby devices",
            body = "Bluetooth and Wi-Fi to discover and link with phones nearby.",
            granted = meshOk,
            onRequest = { meshLauncher.launch(Permissions.mesh().toTypedArray()) },
        )
        Gap(12.dp)
        PermissionRow(
            icon = Icons.Rounded.Mic,
            title = "Microphone",
            body = "Only while you hold the talk button.",
            granted = micOk,
            onRequest = { micLauncher.launch(Permissions.microphone.toTypedArray()) },
        )
        if (Permissions.notifications().isNotEmpty()) {
            Gap(12.dp)
            PermissionRow(
                icon = Icons.Rounded.Notifications,
                title = "Notifications",
                body = "To tell you a message arrived. Content is never shown.",
                granted = notifOk,
                onRequest = { notifLauncher.launch(Permissions.notifications().toTypedArray()) },
            )
        }
        Gap(12.dp)
        val pm = remember { context.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager }
        var bgOk by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(context.packageName)) }
        val bgLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { bgOk = pm.isIgnoringBatteryOptimizations(context.packageName) }
        PermissionRow(
            icon = Icons.Rounded.BatteryChargingFull,
            title = "Run in the background",
            body = "So friends can reach you while the screen is off. Farhop scans in short bursts to spare the battery.",
            granted = bgOk,
            onRequest = {
                runCatching {
                    bgLauncher.launch(
                        android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                            .setData(android.net.Uri.parse("package:" + context.packageName)),
                    )
                }
            },
        )
        Gap(28.dp)
        PrimaryButton(text = if (meshOk) "Start the mesh" else "Continue without nearby", onClick = onDone)
        if (!meshOk) {
            TextButton(onClick = onDone, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text("You can grant this later in Settings", color = m.textFaint)
            }
        }
        Gap(40.dp)
    }
}

@Composable
private fun PermissionRow(icon: ImageVector, title: String, body: String, granted: Boolean, onRequest: () -> Unit) {
    val m = MaterialTheme.farhop
    GlassCard(padding = androidx.compose.foundation.layout.PaddingValues(14.dp), accent = if (granted) m.signal else null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(42.dp).then(if (granted) Modifier.glow(m.signal, radius = 4.dp, alpha = 0.35f) else Modifier).background(if (granted) m.signal.copy(alpha = 0.16f) else m.surface3, CircleShape).border(1.dp, if (granted) m.signal.copy(alpha = 0.5f) else m.line, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(if (granted) Icons.Rounded.Check else icon, contentDescription = null, tint = if (granted) m.signal else m.textMuted, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(body, style = MaterialTheme.typography.bodySmall, color = m.textMuted)
            }
            Spacer(Modifier.width(10.dp))
            if (!granted) {
                Button(
                    onClick = onRequest,
                    modifier = Modifier.heightIn(min = 44.dp),
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = m.signal.copy(alpha = 0.16f), contentColor = m.signal),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
                ) { Text("Allow", fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold) }
            }
        }
    }
}

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, busy: Boolean = false) {
    val m = MaterialTheme.farhop
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .then(if (enabled) Modifier.glowShadow(m.signal, RoundedCornerShape(16.dp), 12.dp) else Modifier)
            .height(54.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = m.signal, contentColor = m.onSignal, disabledContainerColor = m.surface3, disabledContentColor = m.textFaint),
    ) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = m.onSignal)
            Spacer(Modifier.width(10.dp))
        }
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
}
