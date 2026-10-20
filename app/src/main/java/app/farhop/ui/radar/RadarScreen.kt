package app.farhop.ui.radar

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.rounded.AddLocationAlt
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.farhop.AppContainer
import app.farhop.data.db.WaypointEntity
import app.farhop.protocol.Waypoint
import app.farhop.sos.Locator
import app.farhop.ui.MeshUiState
import app.farhop.ui.MeshViewModel
import app.farhop.ui.Permissions
import app.farhop.ui.components.formatRelative
import app.farhop.ui.theme.farhop
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Zero-data compass radar: where friends are, as a bearing and distance
 * from GPS and the magnetometer. "Alex · 340 m · ahead, to your right".
 * Friends who shared a position or dropped a pin appear at their bearing and distance
 * (round the rim while this phone has no fix); anyone linked by radio right now appears
 * close in, direction unknown, because radio range itself says they are near.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun RadarScreen(container: AppContainer, state: MeshUiState, vm: MeshViewModel, onBack: () -> Unit, onOpenMap: () -> Unit = {}) {
    val m = MaterialTheme.farhop
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val waypoints by remember() { container.messages.waypoints() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val contacts by remember() { container.messages.contacts() }.collectAsStateWithLifecycle(initialValue = emptyList())
    var here by remember { mutableStateOf<Locator.Fix?>(null) }
    var heading by remember { mutableFloatStateOf(0f) }
    var showPin by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val locLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.any { it }) scope.launch { here = container.sos.locator.current() }
    }

    // Own position: refresh every 30 s while the screen is open.
    LaunchedEffect(Unit) {
        while (true) {
            if (Permissions.granted(context, Permissions.location)) here = container.sos.locator.current(10_000) ?: here
            delay(30_000)
        }
    }
    // Compass heading from the rotation vector.
    DisposableEffect(Unit) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val listener = object : SensorEventListener {
            private val rot = FloatArray(9); private val ori = FloatArray(3)
            override fun onSensorChanged(e: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(rot, e.values)
                SensorManager.getOrientation(rot, ori)
                val deg = (Math.toDegrees(ori[0].toDouble()).toFloat() + 360f) % 360f
                // Light smoothing so the dial does not jitter.
                val diff = ((deg - heading + 540f) % 360f) - 180f
                heading = (heading + diff * 0.2f + 360f) % 360f
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        if (sensor != null) sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { sm?.unregisterListener(listener) }
    }

    val names = remember(contacts) { contacts.associate { it.nodeId to it.name } }
    val rows = remember(waypoints, here, heading) {
        waypoints.map { w ->
            val h = here
            val dist = if (h != null) Locator.distanceM(h.lat, h.lon, w.lat, w.lon) else null
            val brg = if (h != null) Locator.bearingDeg(h.lat, h.lon, w.lat, w.lon) else null
            RadarRow(w, names[w.contactId] ?: if (w.contactId.startsWith("ble:")) "Nearby phone" else "Unknown", dist, brg)
        }.sortedBy { it.distanceM ?: Double.MAX_VALUE }
    }
    // Linked by radio right now: close by (radio range) even if they never shared a position.
    val closeBy = remember(state.authenticatedLinks, rows, names) {
        val placed = rows.filter { it.w.slot == "live" }.map { it.w.contactId }.toSet()
        state.authenticatedLinks.mapNotNull { l -> l.nodeId?.takeIf { it !in placed }?.let { it to (names[it] ?: l.peerName ?: "Nearby phone") } }.distinctBy { it.first }
    }
    val hiddenInRange = state.anonymousLinks.size

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).windowInsetsPadding(WindowInsets.statusBars)) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
            Column(Modifier.weight(1f)) {
                Text("Radar", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    here?.let { "You: ±${it.accuracyM} m${if (it.stale) " (older fix)" else ""} · heading ${heading.toInt()}°" } ?: "No position yet",
                    style = MaterialTheme.typography.bodySmall, color = m.textMuted,
                )
            }
            IconButton(onClick = onOpenMap) { Icon(Icons.Rounded.Map, contentDescription = "Open the map", tint = m.signal) }
            IconButton(onClick = { showPin = true }) { Icon(Icons.Rounded.AddLocationAlt, contentDescription = "Drop a pin", tint = m.signal) }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(28.dp)).background(m.surface2).border(1.dp, m.lineBright, RoundedCornerShape(28.dp))) {
                    Dial(heading, rows, closeBy.map { it.second }, m.signal, m.queued, m.danger, m.line, MaterialTheme.colorScheme.onSurface)
                }
            }
            item {
                if (!Permissions.granted(context, Permissions.location)) {
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(m.queued.copy(alpha = 0.14f)).clickable { locLauncher.launch(Permissions.location.toTypedArray()) }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.MyLocation, contentDescription = null, tint = m.queued)
                        Spacer(Modifier.width(10.dp))
                        Text("Allow location to see distances and directions. Nothing is sent unless you choose to share.", style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(m.surface2).padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Share my position with friends", style = MaterialTheme.typography.titleSmall)
                            Text("A sealed ping every few minutes while Farhop runs. Friends only, never strangers.", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
                        }
                        Switch(checked = state.settings.shareLocation, onCheckedChange = { vm.setShareLocation(it); if (it) scope.launch { container.messages.shareLocationNow { container.sos.locator.current(10_000) } } })
                    }
                }
            }
            notice?.let { item { Text(it, style = MaterialTheme.typography.bodySmall, color = m.signal) } }
            if (rows.isEmpty() && closeBy.isEmpty()) item { Text("Nobody has shared a position or dropped a pin yet.", style = MaterialTheme.typography.bodyMedium, color = m.textMuted) }
            items(closeBy, key = { "near:" + it.first }) { (_, name) ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(m.surface2).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).clip(RoundedCornerShape(99.dp)).border(2.dp, m.signal, RoundedCornerShape(99.dp)))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(name, style = MaterialTheme.typography.titleSmall)
                        Text("In radio range now (roughly within 100 m) · direction unknown until they share their position", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
                    }
                }
            }
            if (hiddenInRange > 0) item {
                Text(
                    if (hiddenInRange == 1) "1 more Farhop phone in radio range that keeps its name hidden." else "$hiddenInRange more Farhop phones in radio range that keep their names hidden.",
                    style = MaterialTheme.typography.bodySmall, color = m.textMuted, modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            items(rows, key = { it.w.contactId + ":" + it.w.slot }) { r ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(m.surface2).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).clip(RoundedCornerShape(99.dp)).background(if (r.w.kind == 9) m.danger else if (r.w.slot == "live") m.signal else m.queued))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(buildString { append(r.name); r.w.label?.let { append(" · $it") } }, style = MaterialTheme.typography.titleSmall)
                        Text(
                            buildString {
                                if (r.distanceM != null && r.bearing != null) append("${Locator.describeDistance(r.distanceM)} · ${Locator.describeRelative(r.bearing - heading)} (${r.bearing.toInt()}°)")
                                else append("Distance unknown until you have a position")
                                append(" · ${formatRelative(r.w.at)}")
                                r.w.accuracyM?.let { append(" · ±$it m") }
                            },
                            style = MaterialTheme.typography.bodySmall, color = m.textMuted,
                        )
                    }
                }
            }
        }
    }

    if (showPin) {
        PinSheet(
            friends = contacts.filter { it.mutual && !it.blocked }.map { it.nodeId to it.name },
            onDismiss = { showPin = false },
            onDrop = { label, kind, to ->
                showPin = false
                scope.launch {
                    val fix = container.sos.locator.current(10_000)
                    if (fix == null) { notice = "No position yet; try again in a moment."; return@launch }
                    val ok = container.messages.dropPin(Waypoint(fix.lat, fix.lon, fix.accuracyM, label, kind, System.currentTimeMillis()), to)
                    notice = if (ok) "Pin sent." else "Could not send the pin."
                }
            },
        )
    }
}

private class RadarRow(val w: WaypointEntity, val name: String, val distanceM: Double?, val bearing: Double?)

@Composable
private fun Dial(heading: Float, rows: List<RadarRow>, closeBy: List<String>, signal: Color, warm: Color, danger: Color, line: Color, ink: Color) {
    Canvas(Modifier.fillMaxSize().padding(14.dp)) {
        val c = Offset(size.width / 2, size.height / 2)
        val r = min(size.width, size.height) / 2
        for (k in 1..3) drawCircle(line, r * k / 3, c, style = Stroke(1.dp.toPx()))
        // Cardinal marks rotate with the phone so north stays north. (toArgb: a Compose Color's hashCode is not a colour.)
        val paint = android.graphics.Paint().apply { color = ink.toArgb(); textAlign = android.graphics.Paint.Align.CENTER; textSize = 12.sp.toPx(); isAntiAlias = true }
        listOf("N" to 0f, "E" to 90f, "S" to 180f, "W" to 270f).forEach { (t, deg) ->
            val a = Math.toRadians((deg - heading).toDouble() - 90)
            val p = Offset(c.x + (r - 10.dp.toPx()) * cos(a).toFloat(), c.y + (r - 10.dp.toPx()) * sin(a).toFloat())
            drawContext.canvas.nativeCanvas.drawText(t, p.x, p.y + 4.dp.toPx(), paint.apply { color = if (t == "N") signal.toArgb() else ink.toArgb() })
        }
        // Up on the dial is where the phone points.
        drawLine(signal.copy(alpha = 0.5f), Offset(c.x, c.y), Offset(c.x, c.y - r), 2.dp.toPx())
        drawCircle(signal, 7.dp.toPx(), c)

        fun label(text: String, p: Offset) = drawContext.canvas.nativeCanvas.drawText(text.take(12), p.x, p.y - 10.dp.toPx(), paint.apply { color = ink.toArgb() })
        fun spread(i: Int, n: Int, offsetDeg: Double) = Math.toRadians(offsetDeg + 360.0 * i / n.coerceAtLeast(1) - 90.0)

        // In radio range, no position: hollow dots on a dashed ring close in (radio reaches ~100 m).
        if (closeBy.isNotEmpty()) {
            val rr = 0.27f * r
            drawCircle(signal.copy(alpha = 0.35f), rr, c, style = Stroke(1.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(6f, 8f))))
            closeBy.forEachIndexed { i, name ->
                val a = spread(i, closeBy.size, 20.0)
                val p = Offset(c.x + (rr * cos(a)).toFloat(), c.y + (rr * sin(a)).toFloat())
                drawCircle(signal, 6.dp.toPx(), p, style = Stroke(2.dp.toPx()))
                label(name, p)
            }
        }
        // Log scale: 50 m at the inner ring, 5 km at the edge. Without our own fix the distance is
        // unknown: those go round the rim instead of vanishing.
        val unplaced = rows.filter { it.distanceM == null || it.bearing == null }
        rows.forEach { row ->
            val col = if (row.w.kind == 9) danger else if (row.w.slot == "live") signal else warm
            val p = if (row.distanceM != null && row.bearing != null) {
                val t = ((Math.log10(row.distanceM.coerceAtLeast(50.0)) - Math.log10(50.0)) / (Math.log10(5000.0) - Math.log10(50.0))).coerceIn(0.0, 1.0)
                val rr = (0.18 + 0.78 * t) * r
                val a = Math.toRadians(row.bearing - heading - 90.0)
                Offset(c.x + (rr * cos(a)).toFloat(), c.y + (rr * sin(a)).toFloat())
            } else {
                val a = spread(unplaced.indexOf(row), unplaced.size, 0.0)
                val rr = 0.9f * r
                Offset(c.x + (rr * cos(a)).toFloat(), c.y + (rr * sin(a)).toFloat())
            }
            drawCircle(col.copy(alpha = 0.25f), 12.dp.toPx(), p)
            drawCircle(col, 6.dp.toPx(), p)
            label(if (row.distanceM == null) row.name.take(10) + " ?" else row.name, p)
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun PinSheet(friends: List<Pair<String, String>>, onDismiss: () -> Unit, onDrop: (label: String?, kind: Int, to: String?) -> Unit) {
    val m = MaterialTheme.farhop
    var label by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(1) }
    var to by remember { mutableStateOf<String?>(null) }
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss, containerColor = m.surface2) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
            Text("Drop a pin here", style = MaterialTheme.typography.headlineSmall)
            Text("Your current position, sealed to friends. Useful for a meeting point, a camp, or a hazard on the trail.", style = MaterialTheme.typography.bodyMedium, color = m.textMuted)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1 to "Meet here", 3 to "Camp", 2 to "Hazard").forEach { (k, t) ->
                    val sel = kind == k
                    Text(t, color = if (sel) m.onSignal else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(if (sel) m.signal else m.surface3).clickable { kind = k }.padding(horizontal = 12.dp, vertical = 8.dp))
                }
            }
            Spacer(Modifier.height(10.dp))
            androidx.compose.material3.OutlinedTextField(value = label, onValueChange = { label = it.take(60) }, label = { Text("Label (optional)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Spacer(Modifier.height(10.dp))
            Text("Send to", style = MaterialTheme.typography.labelLarge, color = m.textMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                val all = to == null
                Text("All friends", color = if (all) m.onSignal else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(if (all) m.signal else m.surface3).clickable { to = null }.padding(horizontal = 12.dp, vertical = 8.dp))
            }
            androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                items(friends, key = { it.first }) { (id, name) ->
                    val sel = to == id
                    Text(name, color = if (sel) m.onSignal else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(if (sel) m.signal else m.surface3).clickable { to = id }.padding(horizontal = 12.dp, vertical = 8.dp))
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                TextButton(onClick = { onDrop(label.trim().ifEmpty { null }, kind, to) }) { Text("Drop pin", color = m.signal, fontWeight = FontWeight.SemiBold) }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
