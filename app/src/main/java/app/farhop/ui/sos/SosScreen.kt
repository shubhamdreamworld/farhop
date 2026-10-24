package app.farhop.ui.sos

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Sos
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.farhop.AppContainer
import app.farhop.data.db.SosEventEntity
import app.farhop.sos.Locator
import app.farhop.ui.Permissions
import app.farhop.ui.components.formatRelative
import app.farhop.ui.theme.farhop

/**
 * Distress. Top: my own alarm (start, what it is sending, "I'm OK"). Below:
 * every SOS heard in the last day, nearest first when we know where we are.
 */
@Composable
fun SosScreen(container: AppContainer, onBack: () -> Unit, onOpenRadar: () -> Unit) {
    val m = MaterialTheme.farhop
    val context = LocalContext.current
    val active by container.sos.active.collectAsStateWithLifecycle()
    val events by remember() { container.messages.sosEvents() }.collectAsStateWithLifecycle(initialValue = emptyList())
    var note by remember { mutableStateOf("") }
    var here by remember { mutableStateOf<Locator.Fix?>(null) }
    var pendingNote by remember { mutableStateOf<String?>(null) }
    val locLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        pendingNote?.let { n -> pendingNote = null; container.sos.trigger(n) }
    }
    LaunchedEffect(Unit) { here = container.sos.locator.lastKnown() }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).windowInsetsPadding(WindowInsets.statusBars)) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
            Text("SOS", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                val a = active
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(if (a != null) m.danger else m.danger.copy(alpha = 0.12f)).border(2.dp, m.danger, RoundedCornerShape(24.dp)).padding(18.dp),
                ) {
                    if (a == null) {
                        Text("Send a distress call", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            "Every friend gets your position, battery level and note, sealed, through the mesh. Every Farhop phone in Bluetooth range, friend or not, hears a distress beacon and passes it on. It repeats every 10 minutes for an hour or until you tap I'm OK.",
                            style = MaterialTheme.typography.bodyMedium, color = m.textMuted,
                        )
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(value = note, onValueChange = { note = it.take(200) }, label = { Text("What happened (optional)") }, modifier = Modifier.fillMaxWidth(), singleLine = false, maxLines = 3)
                        Spacer(Modifier.height(12.dp))
                        if (!Permissions.granted(context, Permissions.location)) {
                            Text("Allow location so friends know where you are.", style = MaterialTheme.typography.bodySmall, color = m.queued, modifier = Modifier.clickable { locLauncher.launch(Permissions.location.toTypedArray()) }.padding(vertical = 4.dp))
                        } else if (!container.sos.locator.enabled()) {
                            // The phone's own Location switch is off: no GPS at all. Say so, and offer the switch.
                            Text(
                                "Location is off on this phone, so the call goes out without a position. Tap to turn it on.",
                                style = MaterialTheme.typography.bodySmall, color = m.queued,
                                modifier = Modifier.clickable { runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)) } }.padding(vertical = 4.dp),
                            )
                        }
                        Box(
                            Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(999.dp)).background(m.danger).clickable {
                                // Ask for location first so the very first shout carries a position; the alarm goes out either way.
                                if (!Permissions.granted(context, Permissions.location)) { pendingNote = note; locLauncher.launch(Permissions.location.toTypedArray()) }
                                else container.sos.trigger(note)
                            },
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Sos, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
                                Spacer(Modifier.width(10.dp))
                                Text("SEND SOS NOW", color = Color.White, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)
                            }
                        }
                    } else {
                        Text("SOS is on", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Color.White)
                        Text(
                            buildString {
                                append("Sent ${a.sends} time${if (a.sends == 1) "" else "s"}")
                                if (a.lastSentAt > 0) append(", last ${formatRelative(a.lastSentAt)}")
                                append(". ")
                                val f = a.lastFix
                                append(
                                    when {
                                        f != null -> "Position sent: ${app.farhop.sos.SosPosition.describe(f.lat, f.lon, f.accuracyM, f.at, System.currentTimeMillis())}."
                                        !container.sos.locator.permitted() -> "No position: location is not allowed for Farhop."
                                        !container.sos.locator.enabled() -> "No position: Location is off on this phone."
                                        else -> "Looking for a position; the call already went out without one."
                                    },
                                )
                                a.note?.let { append(" Note: $it") }
                            },
                            style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.9f),
                        )
                        Spacer(Modifier.height(14.dp))
                        Box(Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(RoundedCornerShape(999.dp)).background(Color.White).clickable { container.sos.cancel() }, contentAlignment = Alignment.Center) {
                            Text("I'M OK · stop the alarm", color = m.danger, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            }
            item {
                Text(if (events.isEmpty()) "No distress calls heard." else "Distress calls heard", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            items(events, key = { it.id }) { e -> SosRow(e, here, onOpenRadar) }
        }
    }
}

@Composable
private fun SosRow(e: SosEventEntity, here: Locator.Fix?, onOpenRadar: () -> Unit) {
    val m = MaterialTheme.farhop
    val context = LocalContext.current
    val pos = app.farhop.sos.SosPosition.sane(e.lat, e.lon, e.accuracyM)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(if (e.cancelled) m.surface2 else m.danger.copy(alpha = 0.14f)).border(1.dp, if (e.cancelled) m.line else m.danger.copy(alpha = 0.6f), RoundedCornerShape(18.dp))
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Sos, contentDescription = null, tint = if (e.cancelled) m.textFaint else m.danger, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (e.cancelled) "${e.senderName} · all clear" else e.senderName, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text(formatRelative(e.at), style = MaterialTheme.typography.labelSmall, color = m.textFaint)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            buildString {
                append(if (e.tier == 0) "From a friend, sealed" else "Heard on the air")
                if (e.hops > 0) append(" · ${e.hops} hop${if (e.hops == 1) "" else "s"}")
                e.battery?.let { append(" · battery $it%") }
                if (pos == null) append(" · no position sent")
            },
            style = MaterialTheme.typography.bodySmall, color = m.textMuted,
        )
        e.note?.let { Spacer(Modifier.height(4.dp)); Text(it, style = MaterialTheme.typography.bodyMedium) }
        if (pos != null) {
            Spacer(Modifier.height(6.dp))
            // Plain numbers first: they can be read out over a radio or typed into any map.
            Text(
                app.farhop.sos.SosPosition.describe(pos.lat, pos.lon, pos.accuracyM, e.fixAt, System.currentTimeMillis()),
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace), fontWeight = FontWeight.SemiBold,
            )
            if (here != null) Text(
                "${Locator.describeDistance(Locator.distanceM(here.lat, here.lon, pos.lat, pos.lon))} from you, bearing ${Locator.bearingDeg(here.lat, here.lon, pos.lat, pos.lon).toInt()}°",
                style = MaterialTheme.typography.bodySmall, color = m.textMuted,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.TextButton(onClick = {
                    val i = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(app.farhop.sos.SosPosition.geoUri(pos.lat, pos.lon, "SOS " + e.senderName)))
                    if (runCatching { context.startActivity(i) }.isFailure) android.widget.Toast.makeText(context, "No maps app on this phone; read out the numbers above.", android.widget.Toast.LENGTH_LONG).show()
                }) { Text("Open in maps", color = m.danger) }
                androidx.compose.material3.TextButton(onClick = onOpenRadar) { Text("Radar", color = m.danger) }
                androidx.compose.material3.TextButton(onClick = {
                    val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("SOS position", app.farhop.sos.SosPosition.coords(pos.lat, pos.lon)))
                }) { Text("Copy", color = m.danger) }
            }
        }
    }
}
