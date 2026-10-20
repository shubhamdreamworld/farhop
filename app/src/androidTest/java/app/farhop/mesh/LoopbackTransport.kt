package app.farhop.mesh

import app.farhop.transport.Endpoint
import app.farhop.transport.LinkState
import app.farhop.transport.Transport
import app.farhop.transport.TransportEvent
import app.farhop.transport.TransportState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * Two phones in one process: each side is a [Transport] whose frames go
 * straight into the other's inbox. [drop] can lose chosen frames to simulate
 * a flaky radio (used for the fountain-coding test).
 */
class LoopbackTransport private constructor(private val scope: CoroutineScope, private val myId: String, private val peerId: String) : Transport {
    private val inbox = Channel<TransportEvent>(Channel.UNLIMITED)
    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 256)
    override val events: SharedFlow<TransportEvent> = _events
    private val _endpoints = MutableStateFlow<Map<String, Endpoint>>(emptyMap())
    override val endpoints: StateFlow<Map<String, Endpoint>> = _endpoints
    private val _state = MutableStateFlow(TransportState.STOPPED)
    override val state: StateFlow<TransportState> = _state
    private val _discovering = MutableStateFlow(false)
    override val discovering: StateFlow<Boolean> = _discovering

    lateinit var peer: LoopbackTransport
    /** Negative and positive, like Nearby's random payload ids: a "< 0 means failed" check must never come back. */
    private val ids = AtomicLong(-50)
    @Volatile var connected = false
    /** Return true to drop a frame on the way to the peer. */
    @Volatile var drop: (ByteArray) -> Boolean = { false }
    @Volatile var sentFrames = 0
    @Volatile var droppedFrames = 0

    init { scope.launch {
            // A SharedFlow drops values while nobody listens; wait for the engine before pumping.
            _events.subscriptionCount.first { it > 0 }
            for (e in inbox) _events.emit(e)
        } }

    override fun start(localName: String) { _state.value = TransportState.RUNNING; _discovering.value = true; tryConnect() }
    override fun stop() { _state.value = TransportState.STOPPED; _discovering.value = false; connected = false; _endpoints.value = emptyMap() }
    override fun setDiscovery(enabled: Boolean) { _discovering.value = enabled }
    override fun rotateName(localName: String) = Unit
    override fun setLowPower(enabled: Boolean) = Unit
    override fun restartRadio() = Unit
    override fun connect(endpointId: String) = Unit

    private fun tryConnect() {
        if (connected || _state.value != TransportState.RUNNING || peer._state.value != TransportState.RUNNING) return
        connected = true; peer.connected = true
        val now = System.currentTimeMillis()
        _endpoints.value = mapOf(peerId to Endpoint(peerId, "peer", LinkState.CONNECTED, now, now))
        peer._endpoints.value = mapOf(myId to Endpoint(myId, "peer", LinkState.CONNECTED, now, now))
        inbox.trySend(TransportEvent.Connected(peerId, "peer"))
        peer.inbox.trySend(TransportEvent.Connected(myId, "peer"))
    }

    /** Simulates the radio dropping: both sides see Disconnected, then reconnect on [reconnect]. */
    fun breakLink() {
        if (!connected) return
        connected = false; peer.connected = false
        _endpoints.value = emptyMap(); peer._endpoints.value = emptyMap()
        inbox.trySend(TransportEvent.Disconnected(peerId)); peer.inbox.trySend(TransportEvent.Disconnected(myId))
    }
    fun reconnect() = tryConnect()

    /** When set, a disconnect the engine asks for is followed by a reconnect, as two phones still in range would. */
    @Volatile var reconnectAfterDisconnectMs: Long? = null

    override fun disconnect(endpointId: String) {
        breakLink()
        reconnectAfterDisconnectMs?.let { ms -> scope.launch { kotlinx.coroutines.delay(ms); tryConnect() } }
    }

    override fun send(endpointId: String, bytes: ByteArray): Long {
        if (!connected || endpointId != peerId) return Transport.NOT_SENT
        val id = ids.getAndIncrement()
        sentFrames++
        if (drop(bytes)) { droppedFrames++; inbox.trySend(TransportEvent.Sent(peerId, id)); return id } // the radio thinks it went
        peer.inbox.trySend(TransportEvent.Data(myId, bytes))
        inbox.trySend(TransportEvent.Sent(peerId, id))
        return id
    }

    companion object {
        fun pair(scope: CoroutineScope): Pair<LoopbackTransport, LoopbackTransport> {
            val a = LoopbackTransport(scope, "A", "B")
            val b = LoopbackTransport(scope, "B", "A")
            a.peer = b; b.peer = a
            return a to b
        }
    }
}
