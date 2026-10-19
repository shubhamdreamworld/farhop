package app.farhop.sideload

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket

/**
 * "Give Farhop to a phone nearby" with no internet: this phone opens a
 * local-only hotspot and serves its own installed APK from a tiny HTTP
 * server. The other phone joins the hotspot, opens the address, taps
 * Download, allows installs from the browser, and has Farhop.
 *
 * The server answers only two paths (/ and /Farhop.apk), reads at most one
 * request line and a few headers, and stops with the screen.
 */
class SideloadServer(private val context: Context, private val scope: CoroutineScope) {
    data class Hotspot(val ssid: String, val password: String, val url: String)

    private val _hotspot = MutableStateFlow<Hotspot?>(null)
    val hotspot: StateFlow<Hotspot?> = _hotspot
    private val _served = MutableStateFlow(0)
    /** How many times the APK was downloaded this session. */
    val served: StateFlow<Int> = _served
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var server: ServerSocket? = null
    private var job: Job? = null

    @Suppress("MissingPermission")
    fun start() {
        if (server != null) return
        _error.value = null
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: run { _error.value = "No Wi-Fi on this phone."; return }
        val ss = runCatching { ServerSocket(PORT) }.getOrElse { runCatching { ServerSocket(0) }.getOrNull() } ?: run { _error.value = "Could not open a port."; return }
        server = ss
        job = scope.launch(Dispatchers.IO) { serve(ss) }
        try {
            wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                    reservation = r
                    // Android 11+ reports the hotspot through SoftApConfiguration; the old field is null there.
                    var ssid = "Farhop"; var pass = ""
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        val c = r.softApConfiguration
                        @Suppress("DEPRECATION") run { ssid = c.ssid ?: ssid }
                        pass = c.passphrase ?: pass
                    } else {
                        @Suppress("DEPRECATION") val conf = r.wifiConfiguration
                        @Suppress("DEPRECATION") run { ssid = conf?.SSID ?: ssid; pass = conf?.preSharedKey ?: pass }
                    }
                    val ip = hotspotAddress() ?: "192.168.43.1"
                    _hotspot.value = Hotspot(ssid, pass, "http://$ip:${ss.localPort}/")
                }
                override fun onStopped() { _hotspot.value = null }
                override fun onFailed(reason: Int) { _error.value = "The phone refused to open a hotspot (code $reason). Turn Wi-Fi on and try again."; stop() }
            }, null)
        } catch (e: Exception) {
            _error.value = "Hotspot not allowed: ${e.message}"; stop()
        }
    }

    fun stop() {
        job?.cancel(); job = null
        runCatching { server?.close() }; server = null
        runCatching { reservation?.close() }; reservation = null
        _hotspot.value = null
    }

    private fun hotspotAddress(): String? {
        // The local-only hotspot interface is the one with a private IPv4 that is not Wi-Fi-client or cellular.
        return runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && (it.name.startsWith("ap") || it.name.startsWith("swlan") || it.name.startsWith("wlan")) }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .map { it.hostAddress ?: "" }
                .firstOrNull { it.startsWith("192.168.") || it.startsWith("10.") }
        }.getOrNull()
    }

    private suspend fun serve(ss: ServerSocket) {
        while (!ss.isClosed) {
            val sock = runCatching { ss.accept() }.getOrNull() ?: break
            scope.launch(Dispatchers.IO) { handle(sock) }
        }
    }

    private fun handle(sock: Socket) {
        sock.use { s ->
            s.soTimeout = 10_000
            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
            val line = runCatching { reader.readLine() }.getOrNull() ?: return
            // Drain headers (bounded).
            var n = 0
            while (n++ < 64) { val h = runCatching { reader.readLine() }.getOrNull() ?: break; if (h.isEmpty()) break }
            val path = line.split(" ").getOrNull(1) ?: "/"
            val out = s.getOutputStream()
            when {
                path.startsWith("/Farhop.apk") -> {
                    val apk = File(context.applicationInfo.sourceDir)
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.android.package-archive\r\nContent-Disposition: attachment; filename=\"Farhop.apk\"\r\nContent-Length: ${apk.length()}\r\nConnection: close\r\n\r\n").toByteArray())
                    apk.inputStream().use { it.copyTo(out, 64 * 1024) }
                    out.flush()
                    _served.value = _served.value + 1
                }
                else -> {
                    val body = PAGE.toByteArray()
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray())
                    out.write(body); out.flush()
                }
            }
        }
    }

    companion object {
        const val PORT = 8787
        private val PAGE = """<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Get Farhop</title>
<style>body{margin:0;background:#070c16;color:#e7f1ff;font-family:system-ui,sans-serif;padding:28px 20px}h1{font-size:2rem;margin:.2em 0}p{color:#9bb0cc;line-height:1.5}a.btn{display:block;text-align:center;background:#2ef2ff;color:#05080f;font-weight:700;font-size:1.2rem;padding:18px;border-radius:999px;text-decoration:none;margin:24px 0}ol{color:#c6d4e8;line-height:1.7}</style></head>
<body><h1>Farhop</h1><p>Talk and message with no internet, no SIM, no server. This copy comes straight from the phone next to you.</p>
<a class="btn" href="/Farhop.apk">Download Farhop.apk</a>
<ol><li>Tap the button. Keep this page open until the download finishes.</li><li>Open the downloaded file from the notification.</li><li>If Android asks, allow this browser to install apps, then tap Install.</li><li>Open Farhop, choose a passcode and your name. You are in.</li></ol>
<p>No account, no phone number, free.</p></body></html>"""
    }
}
