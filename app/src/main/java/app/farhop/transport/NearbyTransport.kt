package app.farhop.transport

import android.content.Context
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionOptions
import com.google.android.gms.nearby.connection.ConnectionType
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import app.farhop.util.MeshLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Google Nearby Connections in P2P_CLUSTER mode: every phone both advertises
 * and discovers, and any phone can hold links to several others at once. Nearby
 * picks Bluetooth, BLE, Wi-Fi hotspot/Direct or LAN underneath; we treat all of
 * them as an untrusted byte pipe.
 *
 * Connections are accepted automatically — the Nearby "authentication digits"
 * are not used. Peer identity is proven at the app layer instead. Advertising
 * stays on while the mesh runs; discovery is toggled by the power policy.
 */
class NearbyTransport(
    context: Context,
    private val scope: CoroutineScope,
) : Transport {

    private val client: ConnectionsClient = Nearby.getConnectionsClient(context.applicationContext)

    // Callbacks drop into an unbounded inbox; one pump forwards them with suspending emit, so a burst
    // of payloads can never silently lose an AUTH, a slice or a Disconnected on a slow consumer.
    private val inbox = Channel<TransportEvent>(Channel.UNLIMITED)
    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<TransportEvent> = _events

    init {
        scope.launch {
            // A SharedFlow drops values while nobody listens; wait for the engine before pumping.
            _events.subscriptionCount.first { it > 0 }
            for (e in inbox) _events.emit(e)
        }
    }

    private val _endpoints = MutableStateFlow<Map<String, Endpoint>>(emptyMap())
    override val endpoints: StateFlow<Map<String, Endpoint>> = _endpoints

    private val _state = MutableStateFlow(TransportState.STOPPED)
    override val state: StateFlow<TransportState> = _state

    private val _discovering = MutableStateFlow(false)
    override val discovering: StateFlow<Boolean> = _discovering

    private var localName: String = ""
    private var wantDiscovery = true
    private var lowPower = false
    // Touched from Nearby's callback thread and from the engine's dispatcher.
    private val retryJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()
    private val attempts = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val strategy = Strategy.P2P_CLUSTER

    private fun advertisingOptions() = AdvertisingOptions.Builder()
        .setStrategy(strategy)
        .setLowPower(lowPower)
        // Never flip the phone's Wi-Fi onto a hotspot behind the user's back; Nearby still
        // upgrades to Wi-Fi LAN / Direct when both sides allow it.
        .setConnectionType(if (lowPower) ConnectionType.NON_DISRUPTIVE else ConnectionType.BALANCED)
        .build()

    private fun discoveryOptions() = DiscoveryOptions.Builder().setStrategy(strategy).setLowPower(lowPower).build()

    private fun connectionOptions() = ConnectionOptions.Builder()
        .setLowPower(lowPower)
        .setConnectionType(if (lowPower) ConnectionType.NON_DISRUPTIVE else ConnectionType.BALANCED)
        .build()

    override fun start(localName: String) {
        if (paused) { this.localName = localName; runAfterPause = true; return }
        if (_state.value == TransportState.RUNNING || _state.value == TransportState.STARTING) return
        this.localName = localName
        _state.value = TransportState.STARTING
        // Play services keeps Nearby state across our process: after Farhop was killed while
        // linked, every first connection failed with I/O errors (8012) until a radio restart —
        // about 40 s on every start in the field. Start from a clean slate instead.
        runCatching { client.stopAllEndpoints(); client.stopAdvertising(); client.stopDiscovery() }
        startAdvertising {
            _state.value = TransportState.RUNNING
            if (wantDiscovery) startDiscovery()
        }
    }

    private fun startAdvertising(onReady: () -> Unit) {
        client.startAdvertising(
            localName,
            SERVICE_ID,
            lifecycle,
            advertisingOptions(),
        ).addOnSuccessListener {
            MeshLog.d("advertising lowPower=$lowPower")
            onReady()
        }.addOnFailureListener { e ->
            if (statusOf(e) == ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING) onReady() else fail("advertise", e)
        }
    }

    private fun startDiscovery() {
        if (_discovering.value) return
        client.startDiscovery(
            SERVICE_ID,
            discovery,
            discoveryOptions(),
        ).addOnSuccessListener {
            MeshLog.d("discovering lowPower=$lowPower")
            _discovering.value = true
        }.addOnFailureListener { e ->
            if (statusOf(e) == ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING) _discovering.value = true else fail("discover", e)
        }
    }

    private fun stopDiscovery() {
        if (!_discovering.value) return
        client.stopDiscovery()
        _discovering.value = false
        // Endpoints that were only "found" are stale once we stop looking.
        _endpoints.update { m -> m.filterValues { it.state != LinkState.FOUND } }
    }

    override fun setDiscovery(enabled: Boolean) {
        wantDiscovery = enabled
        if (paused) return
        if (_state.value != TransportState.RUNNING) return
        if (enabled) startDiscovery() else stopDiscovery()
    }

    override fun rotateName(localName: String) {
        if (paused) { this.localName = localName; return }
        if (_state.value != TransportState.RUNNING || localName == this.localName) return
        this.localName = localName
        client.stopAdvertising()
        startAdvertising { }
    }

    override fun setLowPower(enabled: Boolean) {
        if (lowPower == enabled) return
        lowPower = enabled
        if (paused) return
        if (_state.value != TransportState.RUNNING) return
        // Options are fixed at start time, so restart the cheap parts; links stay up.
        client.stopAdvertising()
        startAdvertising { }
        if (_discovering.value) {
            client.stopDiscovery()
            _discovering.value = false
            startDiscovery()
        }
    }

    private fun fail(stage: String, e: Exception) {
        val code = statusOf(e)
        MeshLog.e("nearby $stage failed: $code ${e.message}")
        _state.value = TransportState.ERROR
        inbox.trySend(TransportEvent.Error("Nearby $stage failed: ${e.message ?: "unknown"}", code, stage))
    }

    override fun restartRadio() {
        if (paused) return
        if (_state.value == TransportState.STOPPED) return
        MeshLog.d("radio restart")
        client.stopAdvertising()
        client.stopDiscovery()
        _discovering.value = false
        _endpoints.update { m -> m.filterValues { it.state != LinkState.FOUND } }
        _state.value = TransportState.STARTING
        startAdvertising {
            _state.value = TransportState.RUNNING
            if (wantDiscovery) startDiscovery()
        }
    }

    override fun stop() {
        if (paused) { runAfterPause = false; return }
        retryJobs.values.forEach { it.cancel() }
        connectWatch.values.forEach { it.cancel() }; connectWatch.clear()
        retryJobs.clear()
        attempts.clear()
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
        _discovering.value = false
        _endpoints.value = emptyMap()
        _state.value = TransportState.STOPPED
    }

    override fun connect(endpointId: String) {
        if (paused) return
        val ep = _endpoints.value[endpointId] ?: return
        if (ep.state != LinkState.FOUND) return
        setState(endpointId, LinkState.CONNECTING)
        watchConnecting(endpointId)
        client.requestConnection(localName, endpointId, lifecycle, connectionOptions())
            .addOnFailureListener { e ->
                val code = statusOf(e)
                if (code == ConnectionsStatusCodes.STATUS_ALREADY_CONNECTED_TO_ENDPOINT) return@addOnFailureListener
                MeshLog.w("requestConnection(${MeshLog.short(endpointId)}) failed: $code")
                // Both sides call at once: our attempt can fail *after* theirs connected. That late
                // failure must not mark a live link as merely found (every send to it would be refused).
                if (_endpoints.value[endpointId]?.state == LinkState.CONNECTED) return@addOnFailureListener
                setState(endpointId, LinkState.FOUND)
                inbox.trySend(TransportEvent.ConnectFailed(endpointId, "status $code"))
                scheduleRetry(endpointId)
            }
    }

    /**
     * Nearby can leave an attempt hanging for about a minute before it gives up (seen in the
     * field: one stuck attempt, 60 s of silence, then error 8012). Cut it short and try again.
     */
    private val connectWatch = java.util.concurrent.ConcurrentHashMap<String, Job>()

    private fun watchConnecting(endpointId: String) {
        connectWatch.remove(endpointId)?.cancel()
        connectWatch[endpointId] = scope.launch {
            delay(CONNECT_TIMEOUT_MS)
            connectWatch.remove(endpointId)
            if (_endpoints.value[endpointId]?.state != LinkState.CONNECTING) return@launch
            MeshLog.w("connection to ${MeshLog.short(endpointId)} hung ${CONNECT_TIMEOUT_MS / 1000} s; retrying")
            client.disconnectFromEndpoint(endpointId) // cancels the pending attempt
            setState(endpointId, LinkState.FOUND)
            inbox.trySend(TransportEvent.ConnectFailed(endpointId, "timeout"))
            scheduleRetry(endpointId)
        }
    }

    /** The phone with the smaller advertised name places the call. Names are random per epoch. */
    private fun shouldCall(peerName: String): Boolean = localName < peerName

    /** Collisions fail fast, so back off a little and try again. */
    private fun scheduleRetry(endpointId: String) {
        val n = (attempts[endpointId] ?: 0) + 1
        attempts[endpointId] = n
        if (n > MAX_ATTEMPTS) return
        retryJobs[endpointId]?.cancel()
        retryJobs[endpointId] = scope.launch {
            delay(1500L * n + (0..700).random())
            if (_endpoints.value[endpointId]?.state == LinkState.FOUND) connect(endpointId)
        }
    }

    override fun disconnect(endpointId: String) {
        client.disconnectFromEndpoint(endpointId)
        removeEndpoint(endpointId)
        // Nearby does not call back for a disconnect we asked for; the engine still needs to forget the link.
        inbox.trySend(TransportEvent.Disconnected(endpointId))
    }

    override fun send(endpointId: String, bytes: ByteArray): Long {
        if (_endpoints.value[endpointId]?.state != LinkState.CONNECTED) return Transport.NOT_SENT
        val payload = Payload.fromBytes(bytes)
        client.sendPayload(endpointId, payload)
            .addOnFailureListener { e -> MeshLog.w("sendPayload failed: ${statusOf(e)}"); inbox.trySend(TransportEvent.SendFailed(endpointId, payload.id)) }
        return payload.id
    }

    @Volatile private var paused = false
    @Volatile private var runAfterPause = false

    /**
     * Lends the radio to a one-off session that needs another Nearby strategy (a model-file copy
     * over Wi-Fi, [app.farhop.ai.ModelShare]): Nearby runs one strategy per app at a time. Links drop
     * (the engine hears Disconnected), advertising and discovery stop, and every call is ignored
     * until [resume], which starts the mesh again if it was running.
     */
    fun pause() {
        if (paused) return
        runAfterPause = _state.value != TransportState.STOPPED
        val linked = _endpoints.value.values.filter { it.state != LinkState.FOUND }.map { it.id }
        retryJobs.values.forEach { it.cancel() }; retryJobs.clear()
        connectWatch.values.forEach { it.cancel() }; connectWatch.clear()
        attempts.clear()
        runCatching { client.stopAdvertising(); client.stopDiscovery(); client.stopAllEndpoints() }
        paused = true
        _discovering.value = false
        _endpoints.value = emptyMap()
        _state.value = TransportState.STOPPED
        linked.forEach { inbox.trySend(TransportEvent.Disconnected(it)) }
        MeshLog.d("mesh radio lent out (was running: $runAfterPause)")
    }

    fun resume() {
        if (!paused) return
        paused = false
        MeshLog.d("mesh radio back")
        if (runAfterPause && localName.isNotEmpty()) start(localName)
    }

    // ---- callbacks ----------------------------------------------------------

    private val discovery = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            if (info.serviceId != SERVICE_ID) return
            MeshLog.d("found ${MeshLog.short(endpointId)}")
            // Discovery re-reports phones we are already linked or linking with: keep that state.
            val known = _endpoints.value[endpointId]?.state
            if (known == LinkState.CONNECTED || known == LinkState.CONNECTING) return
            _endpoints.update { it + (endpointId to Endpoint(endpointId, info.endpointName, LinkState.FOUND, System.currentTimeMillis())) }
            inbox.trySend(TransportEvent.Found(endpointId, info.endpointName))
            attempts.remove(endpointId)
            // Both phones see each other within seconds; if both call, the calls collide (8012)
            // over and over — 40 s lost in the field. One caller, decided the same way on both
            // sides by the advertised names. The other waits, and calls anyway if nothing comes
            // (one-way visibility happens).
            if (shouldCall(info.endpointName)) connect(endpointId)
            else {
                retryJobs[endpointId]?.cancel()
                retryJobs[endpointId] = scope.launch {
                    delay(CALLEE_PATIENCE_MS + (0..1500).random())
                    if (_endpoints.value[endpointId]?.state == LinkState.FOUND) {
                        MeshLog.d("no call from ${MeshLog.short(endpointId)}; calling")
                        connect(endpointId)
                    }
                }
            }
        }

        override fun onEndpointLost(endpointId: String) {
            MeshLog.d("lost ${MeshLog.short(endpointId)}")
            // Only forget FOUND endpoints; a connected link outlives discovery.
            if (_endpoints.value[endpointId]?.state == LinkState.FOUND) {
                removeEndpoint(endpointId)
                inbox.trySend(TransportEvent.Lost(endpointId))
            }
        }
    }

    private val lifecycle = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            _endpoints.update {
                val existing = it[endpointId]
                it + (endpointId to Endpoint(endpointId, info.endpointName, LinkState.CONNECTING, existing?.foundAt ?: System.currentTimeMillis()))
            }
            watchConnecting(endpointId)
            client.acceptConnection(endpointId, payloads)
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            when (result.status.statusCode) {
                ConnectionsStatusCodes.STATUS_OK -> {
                    val name = _endpoints.value[endpointId]?.name ?: "?"
                    _endpoints.update {
                        val ep = it[endpointId] ?: Endpoint(endpointId, name, LinkState.FOUND, System.currentTimeMillis())
                        it + (endpointId to ep.copy(state = LinkState.CONNECTED, connectedAt = System.currentTimeMillis()))
                    }
                    attempts.remove(endpointId)
                    inbox.trySend(TransportEvent.Connected(endpointId, name))
                }
                else -> {
                    MeshLog.w("connection to ${MeshLog.short(endpointId)} failed: ${result.status.statusCode}")
                    if (_endpoints.value[endpointId]?.state == LinkState.CONNECTED) return // the other call won; keep it
                    setState(endpointId, LinkState.FOUND)
                    inbox.trySend(TransportEvent.ConnectFailed(endpointId, "status ${result.status.statusCode}"))
                    scheduleRetry(endpointId)
                }
            }
        }

        override fun onDisconnected(endpointId: String) {
            MeshLog.d("disconnected ${MeshLog.short(endpointId)}")
            removeEndpoint(endpointId)
            inbox.trySend(TransportEvent.Disconnected(endpointId))
        }
    }

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (payload.type != Payload.Type.BYTES) return
            val bytes = payload.asBytes() ?: return
            inbox.trySend(TransportEvent.Data(endpointId, bytes))
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            when (update.status) {
                PayloadTransferUpdate.Status.SUCCESS -> inbox.trySend(TransportEvent.Sent(endpointId, update.payloadId))
                PayloadTransferUpdate.Status.FAILURE, PayloadTransferUpdate.Status.CANCELED -> inbox.trySend(TransportEvent.SendFailed(endpointId, update.payloadId))
                else -> Unit
            }
        }
    }

    // ---- helpers ------------------------------------------------------------

    private fun setState(endpointId: String, state: LinkState) {
        _endpoints.update { m -> m[endpointId]?.let { m + (endpointId to it.copy(state = state)) } ?: m }
    }

    private fun removeEndpoint(endpointId: String) {
        _endpoints.update { it - endpointId }
        retryJobs.remove(endpointId)?.cancel()
        connectWatch.remove(endpointId)?.cancel()
    }

    private fun statusOf(e: Exception): Int =
        (e as? com.google.android.gms.common.api.ApiException)?.statusCode ?: -1

    companion object {
        const val SERVICE_ID = "app.farhop.mesh.v2"
        private const val MAX_ATTEMPTS = 6
        /** A healthy Nearby connection (Bluetooth, then a Wi-Fi upgrade) completes in a few seconds. */
        private const val CONNECT_TIMEOUT_MS = 20_000L
        /** How long the phone that should be called waits before calling itself. */
        private const val CALLEE_PATIENCE_MS = 6_000L
    }
}
