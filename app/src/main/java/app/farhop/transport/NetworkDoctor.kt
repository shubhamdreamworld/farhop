package app.farhop.transport

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import app.farhop.transport.NetworkHealth.Problem
import app.farhop.transport.NetworkHealth.Snapshot
import app.farhop.ui.Permissions
import app.farhop.util.MeshLog
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Watches everything the mesh depends on - Bluetooth, Wi-Fi, location
 * services, runtime permissions, battery optimisation and Nearby's own
 * failures - and cures what it can without asking: restarts the radio with
 * backoff after an error, immediately when Bluetooth comes back or a
 * permission is regained, and when a scan has gone quiet for too long. What
 * it cannot change itself (radios on Android 13+, permissions, system
 * settings) it turns into a plain-English [Problem] with a one-tap fix.
 *
 * All state changes run on one single-threaded dispatcher, so the planner and
 * the broadcast receivers never race.
 */
class NetworkDoctor(
    context: Context,
    private val scope: CoroutineScope,
    private val transport: Transport,
    /** Whether the user asked the mesh to keep running in the background (battery advice only matters then). */
    private val wantsBackground: suspend () -> Boolean,
) {
    private val app = context.applicationContext

    @OptIn(ExperimentalCoroutinesApi::class)
    private val single = Dispatchers.Default.limitedParallelism(1)

    private val _problems = MutableStateFlow<List<Problem>>(emptyList())
    /** Every current problem, most urgent first. */
    val problems: StateFlow<List<Problem>> = _problems

    private val dismissed = MutableStateFlow<Set<String>>(emptySet())
    /** [problems] minus the advice the user waved away this session; what the UI shows. */
    val visible: StateFlow<List<Problem>> = combine(_problems, dismissed) { p, d -> p.filter { it.id !in d } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val planner = NetworkHealth.RecoveryPlanner()
    private val flaps = NetworkHealth.FlapDetector()

    private var started = false
    private var jobs = ArrayList<Job>()
    private var retryJob: Job? = null
    private var retryDueAt = 0L
    private var lastFailure: String? = null
    private var errorsSinceRestart = 0
    private var lastMissing: List<String> = emptyList()
    private var triedEnableBluetooth = false

    private val bluetooth: BluetoothAdapter? by lazy { (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    if (state == BluetoothAdapter.STATE_ON) post { onBluetoothOn() }
                    else if (state == BluetoothAdapter.STATE_OFF) post { onBluetoothOff() }
                }
                LocationManager.MODE_CHANGED_ACTION, LocationManager.PROVIDERS_CHANGED_ACTION -> post { onLocationChanged() }
                WifiManager.WIFI_STATE_CHANGED_ACTION -> post { publish() }
            }
        }
    }

    /** Idempotent. Safe to call from the service and from the UI; stays on for the process lifetime. */
    fun start() {
        if (started) return
        started = true
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(LocationManager.MODE_CHANGED_ACTION)
            addAction(LocationManager.PROVIDERS_CHANGED_ACTION)
            addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        jobs += scope.launch(single) { transport.events.collect { onEvent(it) } }
        jobs += scope.launch(single) { transport.discovering.collect { planner.onDiscovering(it, now()) } }
        jobs += scope.launch(single) {
            while (isActive) {
                tick()
                delay(TICK_MS)
            }
        }
        post { publish() }
    }

    /** Re-check permissions, battery exemption and radios (the UI calls this on resume). */
    fun refresh() = post { onRefresh() }

    /** Hide an INFO problem for this session. */
    fun dismiss(id: String) = dismissed.update { it + id }

    /** The user tapped "Retry now": skip the backoff. */
    fun retryNow() = post { restart("user", resetBackoff = true) }

    // ---- inputs -------------------------------------------------------------

    private fun post(block: suspend () -> Unit) {
        scope.launch(single) { runCatching { block() }.onFailure { MeshLog.w("doctor step failed", it) } }
    }

    private suspend fun onEvent(e: TransportEvent) {
        when (e) {
            is TransportEvent.Error -> onRadioError(e)
            is TransportEvent.Found -> planner.onFound()
            is TransportEvent.Connected -> {
                planner.onHealthy(now())
                flaps.onConnected(now())
                if (lastFailure != null) { lastFailure = null; publish() }
            }
            is TransportEvent.ConnectFailed -> {
                flaps.onConnectFailed(now())
                if (flaps.flapping(now()) && retryJob == null) {
                    MeshLog.w("links flapping; restarting radio")
                    flaps.reset()
                    scheduleRestart("flapping")
                }
            }
            else -> Unit
        }
    }

    private suspend fun onRadioError(e: TransportEvent.Error) {
        errorsSinceRestart++
        lastFailure = words(e)
        if (blocked()) {
            // Bluetooth off, permission missing...: retrying is pointless until the user fixes it.
            publish()
            return
        }
        scheduleRestart("error ${e.status}")
    }

    private suspend fun onBluetoothOn() {
        MeshLog.d("bluetooth on")
        triedEnableBluetooth = false
        if (transportStarted()) restart("bluetooth on", resetBackoff = true) else publish()
    }

    private suspend fun onBluetoothOff() {
        retryJob?.cancel(); retryJob = null
        publish()
        tryEnableBluetooth()
    }

    private suspend fun onLocationChanged() {
        val s = snapshot()
        if (s.locationRequired && s.locationOn && transportStarted()) restart("location on", resetBackoff = true) else publish()
    }

    private suspend fun onRefresh() {
        val missing = missingPermissions()
        val regained = lastMissing.isNotEmpty() && missing.isEmpty()
        lastMissing = missing
        if (regained && transportStarted()) restart("permission regained", resetBackoff = true) else publish()
    }

    private suspend fun tick() {
        val anyLinks = transport.endpoints.value.values.any { it.state == LinkState.CONNECTED }
        if (transport.state.value == TransportState.RUNNING && planner.tick(now(), anyLinks) && retryJob == null && !blocked()) {
            MeshLog.w("scan looks stuck (${planner.emptyWindows} empty windows); restarting radio")
            scheduleRestart("stuck")
        } else {
            publish()
        }
    }

    // ---- recovery -----------------------------------------------------------

    private suspend fun scheduleRestart(reason: String) {
        if (!transportStarted()) { publish(); return }
        retryJob?.cancel()
        val wait = planner.nextDelayMs()
        retryDueAt = now() + wait
        MeshLog.d("radio restart ($reason) in ${wait}ms, attempt ${planner.attempts}")
        publish()
        retryJob = scope.launch(single) {
            var left = wait
            while (left > 0) {
                val step = left.coerceAtMost(1_000)
                delay(step)
                left -= step
                if (left > 0) publish() // keeps the "restarting in N s" line honest
            }
            retryJob = null
            restart(reason, resetBackoff = false)
        }
    }

    private suspend fun restart(reason: String, resetBackoff: Boolean) {
        retryJob?.cancel(); retryJob = null
        retryDueAt = 0
        if (!transportStarted()) { publish(); return }
        if (resetBackoff) planner.onHealthy(now())
        planner.onRestarted(now())
        errorsSinceRestart = 0
        MeshLog.d("restarting radio: $reason")
        transport.restartRadio()
        publish()
        // If nothing goes wrong for a while, the failure is history.
        scope.launch(single) {
            delay(SETTLE_MS)
            if (errorsSinceRestart == 0 && transport.state.value == TransportState.RUNNING && lastFailure != null) {
                lastFailure = null
                planner.onHealthy(now())
                publish()
            }
        }
    }

    /** Android 12 and older let an app switch Bluetooth on; from 13 the user must. */
    private suspend fun tryEnableBluetooth() {
        if (Build.VERSION.SDK_INT >= 33 || triedEnableBluetooth) return
        val adapter = bluetooth ?: return
        if (missingPermissions().isNotEmpty()) return
        // Android 12: BLUETOOTH_CONNECT is the permission enable() checks (lint wants it named here).
        if (Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(app, android.Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) return
        triedEnableBluetooth = true
        @Suppress("DEPRECATION")
        runCatching { adapter.enable() }
            .onSuccess { MeshLog.d("asked Bluetooth to turn on: $it") }
            .onFailure { MeshLog.w("could not enable Bluetooth", it) }
    }

    // ---- diagnosis ----------------------------------------------------------

    private suspend fun publish() {
        _problems.value = NetworkHealth.diagnose(snapshot())
    }

    private suspend fun blocked(): Boolean = NetworkHealth.diagnose(snapshot()).any { it.blocking }

    private fun transportStarted(): Boolean = transport.state.value != TransportState.STOPPED

    private suspend fun snapshot(): Snapshot {
        val adapter = bluetooth
        val wifi = runCatching { (app.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.isWifiEnabled }.getOrNull()
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
        return Snapshot(
            sdk = Build.VERSION.SDK_INT,
            bluetoothSupported = adapter != null && app.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH),
            bluetoothOn = adapter?.let { runCatching { it.isEnabled }.getOrDefault(true) } ?: false,
            wifiOn = wifi ?: true,
            locationOn = lm?.let { runCatching { it.isLocationEnabled }.getOrDefault(true) } ?: true,
            missingPermissions = missingPermissions(),
            batteryExempt = pm?.isIgnoringBatteryOptimizations(app.packageName) ?: true,
            wantsBackground = runCatching { wantsBackground() }.getOrDefault(true),
            transportStarted = transportStarted(),
            retryInMs = if (retryJob != null) (retryDueAt - now()).coerceAtLeast(0) else null,
            attempts = planner.attempts,
            lastFailure = lastFailure,
            linksFlapping = flaps.flapping(now()),
            manufacturer = Build.MANUFACTURER.lowercase(),
        )
    }

    private fun missingPermissions(): List<String> =
        Permissions.mesh().filter { ContextCompat.checkSelfPermission(app, it) != PackageManager.PERMISSION_GRANTED }

    /** The Nearby status code, for people who did not write the app. */
    private fun words(e: TransportEvent.Error): String = when (e.status) {
        ConnectionsStatusCodes.STATUS_RADIO_ERROR, ConnectionsStatusCodes.STATUS_BLUETOOTH_ERROR -> "Bluetooth stumbled."
        ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING, ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING -> "The radio was left half-running."
        ConnectionsStatusCodes.STATUS_ENDPOINT_IO_ERROR -> "A link broke mid-transfer."
        ConnectionsStatusCodes.STATUS_OUT_OF_ORDER_API_CALL -> "The radio got out of step."
        ConnectionsStatusCodes.STATUS_ERROR -> "Google's Nearby service returned an error."
        else -> "The radio reported a problem (${e.status})."
    }

    private fun now() = System.currentTimeMillis()

    companion object {
        private const val TICK_MS = 15_000L
        private const val SETTLE_MS = 30_000L
    }
}
