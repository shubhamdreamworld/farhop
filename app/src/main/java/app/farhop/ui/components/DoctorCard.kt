package app.farhop.ui.components

import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.Healing
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.farhop.service.MeshService
import app.farhop.transport.NetworkDoctor
import app.farhop.transport.NetworkHealth
import app.farhop.transport.NetworkHealth.Fix
import app.farhop.transport.NetworkHealth.Severity
import app.farhop.ui.theme.farhop

/**
 * "Connection doctor": one card, shown only while something is wrong, with a
 * row per problem and the one tap that fixes it. What the app can cure by
 * itself shows as "fixing" rather than a button.
 */
@Composable
fun DoctorCard(doctor: NetworkDoctor, meshRunning: Boolean, modifier: Modifier = Modifier) {
    val problems by doctor.visible.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Permission grants and settings toggles happen outside the app: look again when we come back.
    LifecycleResumeEffect(Unit) {
        doctor.refresh()
        onPauseOrDispose { }
    }
    if (problems.isEmpty()) return
    val m = MaterialTheme.farhop
    val worst = problems.minOf { it.severity }
    val accent = when (worst) {
        Severity.BLOCKING -> m.danger
        Severity.DEGRADED -> m.queued
        Severity.INFO -> m.signal
    }

    var askedPermissions by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        doctor.refresh()
        if (result.values.all { it } && !meshRunning) MeshService.start(context)
    }

    GlassCard(modifier, padding = PaddingValues(14.dp), tone = accent.copy(alpha = if (m.isDark) 0.12f else 0.16f)) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Healing, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Connection doctor", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(
                    when (worst) {
                        Severity.BLOCKING -> "Needs you"
                        Severity.DEGRADED -> "Fixing"
                        Severity.INFO -> "Tip"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = accent,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (p in problems) {
                    ProblemRow(
                        p = p,
                        onFix = {
                            when (val fix = p.fix) {
                                is Fix.GrantPermissions -> {
                                    // Second refusal: Android stops asking, so go to the app's settings page.
                                    if (askedPermissions) openAppSettings(context) else permissionLauncher.launch(fix.permissions.toTypedArray())
                                    askedPermissions = true
                                }
                                Fix.RetryNow -> doctor.retryNow()
                                else -> runFix(context, fix)
                            }
                        },
                        onDismiss = { doctor.dismiss(p.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ProblemRow(p: NetworkHealth.Problem, onFix: () -> Unit, onDismiss: () -> Unit) {
    val m = MaterialTheme.farhop
    val color = when (p.severity) {
        Severity.BLOCKING -> m.danger
        Severity.DEGRADED -> m.queued
        Severity.INFO -> m.textMuted
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(36.dp).background(color.copy(alpha = 0.16f), CircleShape), contentAlignment = Alignment.Center) {
            if (p.selfHealing) LiveDot(active = true, color = color, size = 9.dp)
            else Icon(iconFor(p.fix), contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(p.title, style = MaterialTheme.typography.titleSmall)
            Text(p.detail, style = MaterialTheme.typography.bodySmall, color = m.textMuted)
        }
        Spacer(Modifier.width(6.dp))
        val label = buttonLabel(p.fix)
        Column(horizontalAlignment = Alignment.End) {
            if (label != null) {
                TextButton(onClick = onFix, contentPadding = PaddingValues(horizontal = 10.dp), modifier = Modifier.height(32.dp)) {
                    Text(label, color = m.signal, fontWeight = FontWeight.SemiBold)
                }
            }
            if (p.dismissible) {
                TextButton(onClick = onDismiss, contentPadding = PaddingValues(horizontal = 10.dp), modifier = Modifier.height(28.dp)) {
                    Text("Not now", style = MaterialTheme.typography.labelSmall, color = m.textFaint)
                }
            }
        }
    }
}

private fun iconFor(fix: Fix): ImageVector = when (fix) {
    Fix.TurnOnBluetooth -> Icons.Rounded.Bluetooth
    Fix.TurnOnWifi -> Icons.Rounded.Wifi
    Fix.TurnOnLocation -> Icons.Rounded.LocationOff
    is Fix.GrantPermissions -> Icons.Rounded.Lock
    Fix.AllowBackground, is Fix.OpenOemBattery -> Icons.Rounded.BatteryAlert
    Fix.Automatic, Fix.RetryNow -> Icons.Rounded.Healing
}

private fun buttonLabel(fix: Fix): String? = when (fix) {
    Fix.TurnOnBluetooth -> "Turn on"
    Fix.TurnOnWifi -> "Turn on"
    Fix.TurnOnLocation -> "Turn on"
    is Fix.GrantPermissions -> "Allow"
    Fix.AllowBackground -> "Allow"
    is Fix.OpenOemBattery -> "Open"
    Fix.RetryNow -> "Retry now"
    Fix.Automatic -> null
}

/** Deep-links to the one system page that fixes [fix]; falls back to the general settings list. */
private fun runFix(context: Context, fix: Fix) {
    val intents: List<Intent> = when (fix) {
        Fix.TurnOnBluetooth -> listOf(
            // A system dialog ("Farhop wants to turn on Bluetooth") - one tap, no hunting through Settings.
            Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE),
            Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
        )
        Fix.TurnOnWifi -> listOf(
            Intent(Settings.Panel.ACTION_WIFI),
            Intent(Settings.ACTION_WIFI_SETTINGS),
        )
        Fix.TurnOnLocation -> listOf(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        is Fix.OpenOemBattery -> fix.components.map { (pkg, cls) -> Intent().setClassName(pkg, cls) } + listOf(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.parse("package:" + context.packageName)),
        )
        Fix.AllowBackground -> listOf(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData(Uri.parse("package:" + context.packageName)),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        )
        else -> emptyList()
    }
    for (i in intents) {
        val ok = runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        if (ok) return
    }
    runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun openAppSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.parse("package:" + context.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/** One line for Settings > Advanced: "Network: healthy" or "Network: 2 issues". */
@Composable
fun NetworkStatusLine(doctor: NetworkDoctor) {
    val problems by doctor.problems.collectAsStateWithLifecycle()
    val m = MaterialTheme.farhop
    val blocking = problems.count { it.severity == Severity.BLOCKING }
    val (text, color) = when {
        problems.isEmpty() -> "Network: healthy" to m.signal
        blocking > 0 -> "Network: ${problems.size} ${if (problems.size == 1) "issue" else "issues"} · mesh blocked" to m.danger
        else -> "Network: ${problems.size} ${if (problems.size == 1) "issue" else "issues"}" to m.queued
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        LiveDot(active = problems.isEmpty(), color = color, size = 8.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.titleSmall, color = color)
            Text(
                if (problems.isEmpty()) "Bluetooth, permissions and the Nearby radio all look fine. The connection doctor restarts the radio by itself if it stalls."
                else problems.joinToString(" · ") { it.title } + ". See the Nearby screen to fix.",
                style = MaterialTheme.typography.bodySmall,
                color = m.textMuted,
            )
        }
    }
}
