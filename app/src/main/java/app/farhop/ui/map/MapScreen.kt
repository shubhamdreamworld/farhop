package app.farhop.ui.map

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.farhop.AppContainer
import app.farhop.data.db.WaypointEntity
import app.farhop.sos.Locator
import app.farhop.ui.Permissions
import app.farhop.ui.theme.farhop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import java.io.File
import kotlin.math.cos

/**
 * Offline map. With an imported .mbtiles vector pack (OpenMapTiles-style
 * layers) MapLibre draws roads, water and buildings from the phone's own
 * storage; without one, a plain grid with a scale bar still shows where
 * everyone is. The app never downloads a tile.
 */
@Composable
fun MapScreen(container: AppContainer, onBack: () -> Unit) {
    val m = MaterialTheme.farhop
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val waypoints by remember() { container.messages.waypoints() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val contacts by remember() { container.messages.contacts() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val names = remember(contacts) { contacts.associate { it.nodeId to it.name } }
    var here by remember { mutableStateOf<Locator.Fix?>(null) }
    var pack by remember { mutableStateOf(MapPacks.current(context)) }
    var notice by remember { mutableStateOf<String?>(null) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            notice = "Copying the map pack…"
            val ok = withContext(Dispatchers.IO) { MapPacks.import(context, uri) }
            pack = MapPacks.current(context)
            notice = if (ok) "Map pack installed." else "That file is not a usable .mbtiles pack."
        }
    }
    LaunchedEffect(Unit) { here = container.sos.locator.lastKnown(); if (Permissions.granted(context, Permissions.location)) here = container.sos.locator.current(10_000) ?: here }

    val points = remember(waypoints, here, names) {
        buildList {
            here?.let { add(Dot("You", it.lat, it.lon, 0)) }
            waypoints.forEach { w -> add(Dot(buildString { append(names[w.contactId] ?: if (w.contactId.startsWith("ble:")) "Nearby phone" else "Unknown"); w.label?.let { append(" · $it") } }, w.lat, w.lon, if (w.kind == 9) 2 else 1)) }
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).windowInsetsPadding(WindowInsets.statusBars)) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
            Column(Modifier.weight(1f)) {
                Text("Map", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(pack?.let { "Pack: ${it.name} (${it.length() / 1_048_576} MB)" } ?: "No map pack · grid view", style = MaterialTheme.typography.bodySmall, color = m.textMuted)
            }
            IconButton(onClick = { runCatching { importLauncher.launch(arrayOf("*/*")) }.onFailure { notice = "No file picker on this phone." } }) { Icon(Icons.Rounded.FolderOpen, contentDescription = "Import a map pack", tint = m.signal) }
        }
        notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = m.signal, modifier = Modifier.padding(horizontal = 16.dp)) }
        Box(Modifier.weight(1f).fillMaxWidth().padding(12.dp).clip(RoundedCornerShape(24.dp)).background(m.surface2)) {
            val p = pack
            if (p != null) PackMap(p, points, here) else GridMap(points, here, m.signal, m.queued, m.danger, m.line, MaterialTheme.colorScheme.onSurface)
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(
                if (pack == null) "Import a .mbtiles vector pack (OpenMapTiles style) for roads and terrain: folder icon above. Packs can be copied from a friend by file; Farhop never downloads tiles."
                else "Dots: you (teal), friends and pins (amber), SOS (red).",
                style = MaterialTheme.typography.labelSmall, color = m.textFaint,
            )
            if (pack != null) TextButton(onClick = { MapPacks.remove(context); pack = null }) { Text("Remove pack", color = m.danger) }
        }
    }
}

private class Dot(val label: String, val lat: Double, val lon: Double, val kind: Int)

/** MapLibre over the imported pack, positions as a GeoJSON circle layer. */
@Composable
private fun PackMap(pack: File, dots: List<Dot>, here: Locator.Fix?) {
    val context = LocalContext.current
    remember { MapLibre.getInstance(context) }
    val mapView = remember { MapView(context) }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    DisposableEffect(Unit) {
        mapView.onCreate(null); mapView.onStart(); mapView.onResume()
        onDispose { mapView.onPause(); mapView.onStop(); mapView.onDestroy() }
    }
    AndroidView(factory = { mapView.also { mv -> mv.getMapAsync { mm -> map = mm; mm.setStyle(Style.Builder().fromJson(MapPacks.styleJson(pack))) { style ->
        style.addSource(GeoJsonSource("farhop-dots", FeatureCollection.fromFeatures(emptyList())))
        // Same colours as the caption and the grid view: you teal, SOS red, friends and pins amber.
        val byKind = org.maplibre.android.style.expressions.Expression.match(
            org.maplibre.android.style.expressions.Expression.toNumber(org.maplibre.android.style.expressions.Expression.get("kind")),
            org.maplibre.android.style.expressions.Expression.color(android.graphics.Color.parseColor("#ffb547")),
            org.maplibre.android.style.expressions.Expression.stop(0, org.maplibre.android.style.expressions.Expression.color(android.graphics.Color.parseColor("#2ef2ff"))),
            org.maplibre.android.style.expressions.Expression.stop(2, org.maplibre.android.style.expressions.Expression.color(android.graphics.Color.parseColor("#ff4d5e"))),
        )
        style.addLayer(CircleLayer("farhop-dots-halo", "farhop-dots").withProperties(PropertyFactory.circleRadius(14f), PropertyFactory.circleColor(byKind), PropertyFactory.circleOpacity(0.25f)))
        style.addLayer(CircleLayer("farhop-dots-core", "farhop-dots").withProperties(PropertyFactory.circleRadius(7f), PropertyFactory.circleColor(byKind), PropertyFactory.circleStrokeColor("#ffffff"), PropertyFactory.circleStrokeWidth(1.5f)))
        val centre = here?.let { LatLng(it.lat, it.lon) } ?: dots.firstOrNull()?.let { LatLng(it.lat, it.lon) }
        if (centre != null) mm.cameraPosition = CameraPosition.Builder().target(centre).zoom(13.0).build()
    } } } }, modifier = Modifier.fillMaxSize())
    LaunchedEffect(map, dots) {
        val mm = map ?: return@LaunchedEffect
        mm.style?.getSourceAs<GeoJsonSource>("farhop-dots")?.setGeoJson(FeatureCollection.fromFeatures(dots.map { d -> Feature.fromGeometry(Point.fromLngLat(d.lon, d.lat)).also { it.addStringProperty("name", d.label); it.addNumberProperty("kind", d.kind) } }))
    }
}

/** No pack: an equirectangular grid around you with a scale bar; always works. */
@Composable
private fun GridMap(dots: List<Dot>, here: Locator.Fix?, signal: Color, warm: Color, danger: Color, line: Color, ink: Color) {
    Canvas(Modifier.fillMaxSize()) {
        val c = Offset(size.width / 2, size.height / 2)
        val centre = here?.let { it.lat to it.lon } ?: dots.firstOrNull()?.let { it.lat to it.lon }
        // Fit everything with a floor of 500 m across.
        val maxDist = (dots.maxOfOrNull { d -> centre?.let { Locator.distanceM(it.first, it.second, d.lat, d.lon) } ?: 0.0 } ?: 0.0).coerceAtLeast(250.0)
        val metresPerPx = (maxDist * 2.2) / size.minDimension
        val step = niceStep(metresPerPx * 90)
        val stepPx = (step / metresPerPx).toFloat()
        var x = c.x % stepPx; while (x < size.width) { drawLine(line, Offset(x, 0f), Offset(x, size.height), 1f); x += stepPx }
        var y = c.y % stepPx; while (y < size.height) { drawLine(line, Offset(0f, y), Offset(size.width, y), 1f); y += stepPx }
        val paint = android.graphics.Paint().apply { color = ink.toArgb(); textSize = 11.sp.toPx(); isAntiAlias = true }
        // Scale bar
        drawLine(ink, Offset(16.dp.toPx(), size.height - 16.dp.toPx()), Offset(16.dp.toPx() + stepPx, size.height - 16.dp.toPx()), 3f)
        drawContext.canvas.nativeCanvas.drawText(Locator.describeDistance(step), 16.dp.toPx(), size.height - 22.dp.toPx(), paint)
        if (centre == null) { drawContext.canvas.nativeCanvas.drawText("No position yet", c.x - 40.dp.toPx(), c.y, paint); return@Canvas }
        val cosLat = cos(Math.toRadians(centre.first))
        dots.forEach { d ->
            val dx = (d.lon - centre.second) * 111_320.0 * cosLat / metresPerPx
            val dy = -(d.lat - centre.first) * 110_540.0 / metresPerPx
            val p = Offset((c.x + dx).toFloat(), (c.y + dy).toFloat())
            val col = when (d.kind) { 0 -> signal; 2 -> danger; else -> warm }
            drawCircle(col.copy(alpha = 0.25f), 12.dp.toPx(), p, style = Stroke(1f)); drawCircle(col.copy(alpha = 0.2f), 12.dp.toPx(), p)
            drawCircle(col, 6.dp.toPx(), p)
            drawContext.canvas.nativeCanvas.drawText(d.label.take(18), p.x + 10.dp.toPx(), p.y + 4.dp.toPx(), paint)
        }
    }
}

private fun niceStep(m: Double): Double {
    val steps = doubleArrayOf(10.0, 25.0, 50.0, 100.0, 250.0, 500.0, 1000.0, 2500.0, 5000.0, 10_000.0, 25_000.0, 50_000.0)
    return steps.firstOrNull { it >= m } ?: steps.last()
}

/** Where map packs live and how they are drawn. */
object MapPacks {
    private fun dir(context: Context) = File(context.filesDir, "maps").apply { mkdirs() }
    fun current(context: Context): File? = dir(context).listFiles()?.firstOrNull { it.name.endsWith(".mbtiles") && it.length() > 0 }

    fun import(context: Context, uri: Uri): Boolean = runCatching {
        val target = File(dir(context), "pack.mbtiles")
        val tmp = File(dir(context), "pack.tmp")
        context.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } } ?: return false
        // SQLite header check: every mbtiles file is a SQLite database.
        val head = ByteArray(16).also { tmp.inputStream().use { s -> s.read(it) } }
        if (!String(head, Charsets.US_ASCII).startsWith("SQLite format 3")) { tmp.delete(); return false }
        dir(context).listFiles()?.filter { it.name.endsWith(".mbtiles") }?.forEach { it.delete() }
        tmp.renameTo(target)
    }.getOrDefault(false)

    fun remove(context: Context) { dir(context).listFiles()?.forEach { it.delete() } }

    /** A minimal dark style over OpenMapTiles layer names; anything the pack lacks is simply not drawn. */
    fun styleJson(pack: File): String = """
        {"version":8,"name":"farhop-offline",
         "sources":{"pack":{"type":"vector","url":"mbtiles://${pack.absolutePath}"}},
         "layers":[
          {"id":"bg","type":"background","paint":{"background-color":"#0b1120"}},
          {"id":"landuse","type":"fill","source":"pack","source-layer":"landuse","paint":{"fill-color":"#101a2c"}},
          {"id":"park","type":"fill","source":"pack","source-layer":"park","paint":{"fill-color":"#0f2a24"}},
          {"id":"water","type":"fill","source":"pack","source-layer":"water","paint":{"fill-color":"#0d2f45"}},
          {"id":"waterway","type":"line","source":"pack","source-layer":"waterway","paint":{"line-color":"#17506f","line-width":1}},
          {"id":"building","type":"fill","source":"pack","source-layer":"building","paint":{"fill-color":"#1a2540"}},
          {"id":"roads","type":"line","source":"pack","source-layer":"transportation","paint":{"line-color":"#4a5f84","line-width":["interpolate",["linear"],["zoom"],10,0.6,16,4]}},
          {"id":"paths","type":"line","source":"pack","source-layer":"transportation","filter":["==","class","path"],"paint":{"line-color":"#2ee6c5","line-width":1,"line-dasharray":[2,2]}},
          {"id":"boundary","type":"line","source":"pack","source-layer":"boundary","paint":{"line-color":"#3b4b6b","line-width":1,"line-dasharray":[3,2]}}
         ]}
    """.trimIndent()
}
