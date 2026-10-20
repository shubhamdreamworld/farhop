package app.farhop.ui.lock

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.farhop.security.Vault
import app.farhop.ui.MeshViewModel
import app.farhop.ui.components.PinPad
import app.farhop.ui.components.SignalRings
import app.farhop.ui.components.glow
import app.farhop.ui.components.voidBackground
import app.farhop.ui.theme.farhop
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Covers the app until the passcode is entered. Says how many tries remain
 * after the first miss and counts down the wait after the third; after the
 * fifth the vault has already erased itself and the app restarts fresh.
 */
@Composable
fun LockScreen(vm: MeshViewModel, onWiped: () -> Unit) {
    val m = MaterialTheme.farhop
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var shake by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var waitUntil by remember { mutableLongStateOf(0L) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var confirmErase by remember { mutableStateOf(false) }
    val waiting = waitUntil > now

    LaunchedEffect(waitUntil) {
        while (System.currentTimeMillis() < waitUntil) { now = System.currentTimeMillis(); delay(500) }
        now = System.currentTimeMillis()
    }

    LaunchedEffect(pin) {
        if (pin.length == Vault.PASSCODE_LENGTH && !busy) {
            busy = true
            when (val r = vm.unlock(pin)) {
                Vault.Attempt.Success -> message = null
                is Vault.Attempt.Wrong -> {
                    shake++
                    message = when {
                        r.remaining <= 0 -> null
                        r.remaining == 1 -> "Wrong passcode. 1 try left — the next miss erases Farhop."
                        else -> "Wrong passcode. ${r.remaining} tries left before Farhop erases itself."
                    }
                    if (r.waitMs > 0) waitUntil = System.currentTimeMillis() + r.waitMs
                }
                is Vault.Attempt.Wait -> waitUntil = System.currentTimeMillis() + r.waitMs
                Vault.Attempt.Wiped -> { message = null; onWiped() }
                Vault.Attempt.Unreadable -> message = "This phone can no longer open Farhop's vault (its secure key is gone). No passcode will work — use Forgot it? Erase to start fresh."
            }
            pin = ""
            busy = false
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .voidBackground(MaterialTheme.colorScheme.background, m.signal, m.isDark)
            .systemBarsPadding(),
    ) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(Modifier.size(96.dp), contentAlignment = Alignment.Center) {
                SignalRings(Modifier.size(96.dp), rings = 3, active = !waiting)
                Box(Modifier.size(18.dp).glow(if (waiting) m.danger else m.signal, radius = 10.dp, alpha = 0.6f).background(if (waiting) m.danger else m.signal, CircleShape))
            }
            Spacer(Modifier.height(24.dp))
            Text("Enter your passcode", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(6.dp))
            Text(
                when {
                    waiting -> "Wait ${((waitUntil - now) / 1000).coerceAtLeast(1)} s before trying again."
                    message != null -> message!!
                    else -> "The mesh keeps running in the background; this only unlocks the screen."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (message != null || waiting) m.danger else m.textMuted,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(32.dp))
            PinPad(value = pin, onChange = { pin = it }, enabled = !busy && !waiting, shakeKey = shake)
            Spacer(Modifier.height(8.dp))
            TextButton(modifier = Modifier.heightIn(min = 48.dp), onClick = { confirmErase = true }) { Text("Forgot it? Erase and start over", color = m.textFaint) }
        }
    }

    if (confirmErase) {
        AlertDialog(
            onDismissRequest = { confirmErase = false },
            title = { Text("Erase Farhop?") },
            text = { Text("There is no way to recover a forgotten passcode — that is the point of it. Erasing deletes your identity, friends and messages on this phone. Farhop will open like a fresh install.") },
            confirmButton = { TextButton(onClick = { confirmErase = false; scope.launch { vm.eraseEverything(); app.farhop.ui.onMain(onWiped) } }) { Text("Erase everything", color = m.danger) } },
            dismissButton = { TextButton(onClick = { confirmErase = false }) { Text("Cancel") } },
        )
    }
}

/**
 * Set (or, on upgrade from a build without one, add) the passcode. Two
 * entries must match. On an upgrade the old unencrypted database is replaced,
 * which the screen says plainly.
 */
@Composable
fun SetPasscodeScreen(vm: MeshViewModel, upgrading: Boolean, onDone: () -> Unit) {
    val m = MaterialTheme.farhop
    val scope = rememberCoroutineScope()
    var first by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var shake by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    val confirming = first.isNotEmpty()

    LaunchedEffect(pin) {
        if (pin.length == Vault.PASSCODE_LENGTH && !busy) {
            if (!confirming) {
                if (isWeak(pin)) { error = "Too easy to guess — pick something less obvious."; shake++; pin = ""; return@LaunchedEffect }
                first = pin; pin = ""; error = null
            } else if (pin != first) {
                error = "They don't match. Start again."; shake++; first = ""; pin = ""
            } else {
                busy = true
                val ok = vm.createVault(pin)
                busy = false
                if (ok) onDone() else { error = "Couldn't set the passcode on this phone."; first = ""; pin = "" }
            }
        }
    }

    Box(Modifier.fillMaxSize().voidBackground(MaterialTheme.colorScheme.background, m.signal, m.isDark).systemBarsPadding()) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(if (confirming) "Enter it once more" else "Choose a 6-digit passcode", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(
                when {
                    error != null -> error!!
                    confirming -> "Same six digits, to make sure."
                    upgrading -> "This version locks everything on the phone behind a passcode. Your identity is kept; the old chat database is replaced with an encrypted one, so friends will need to be added again."
                    else -> "It locks everything Farhop stores on this phone. Five wrong tries in a row erase the app. If you forget it, nothing can bring your data back — write it down somewhere safe."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (error != null) m.danger else m.textMuted,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(32.dp))
            PinPad(value = pin, onChange = { pin = it }, enabled = !busy, shakeKey = shake)
            if (busy) {
                Spacer(Modifier.height(8.dp))
                Text("Locking things down… (a few seconds)", style = MaterialTheme.typography.bodySmall, color = m.textFaint)
            }
        }
    }
}

private fun isWeak(pin: String): Boolean {
    if (pin.toSet().size == 1) return true                                   // 111111
    val asc = (0 until pin.length - 1).all { pin[it + 1] - pin[it] == 1 }     // 123456
    val desc = (0 until pin.length - 1).all { pin[it] - pin[it + 1] == 1 }    // 654321
    return asc || desc || pin in setOf("000000", "121212", "112233", "123123", "654321", "999999")
}
