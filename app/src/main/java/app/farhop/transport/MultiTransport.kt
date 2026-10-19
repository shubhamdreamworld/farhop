package app.farhop.transport

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Several radios behind one [Transport]: events merge into one stream,
 * endpoints into one map, and each endpoint id routes back to the transport
 * that owns it (Wi-Fi Aware ids start with "aw:", Nearby's never do). The
 * engine sees one mesh; a phone reachable both ways simply has two links,
 * and the engine's dedup by bundle id keeps that harmless.
 */
class MultiTransport(scope: CoroutineScope, private val primary: Transport, private val extra: () -> Transport?) : Transport {
    private val inbox = Channel<TransportEvent>(Channel.UNLIMITED)
    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<TransportEvent> = _events

    private val _endpoints = MutableStateFlow<Map<String, Endpoint>>(emptyMap())
    override val endpoints: StateFlow<Map<String, Endpoint>> = _endpoints
    private val _state = MutableStateFlow(TransportState.STOPPED)
    override val state: StateFlow<TransportState> = _state
    private val _discovering = MutableStateFlow(false)
    override val discovering: StateFlow<Boolean> = _discovering

    private var secondary: Transport? = null
    private var localName = ""

    init {
        scope.launch {
            // A SharedFlow drops values while nobody listens; wait for the engine before pumping.
            _events.subscriptionCount.first { it > 0 }
            for (e in inbox) _events.emit(e)
        }
        scope.launch { primary.events.collect { inbox.send(it) } }
        scope.launch { primary.endpoints.collect { refreshEndpoints() } }
        scope.launch { primary.state.collect { refreshState() } }
        scope.launch { primary.discovering.collect { refreshState() } }
    }

    private fun ownerOf(endpointId: String): Transport = if (endpointId.startsWith(WifiAwareTransport.PREFIX)) secondary ?: primary else primary

    private fun refreshEndpoints() {
        _endpoints.value = primary.endpoints.value + (secondary?.endpoints?.value ?: emptyMap())
    }

    private fun refreshState() {
        val s = secondary
        _state.value = when {
            primary.state.value == TransportState.RUNNING || s?.state?.value == TransportState.RUNNING -> TransportState.RUNNING
            primary.state.value == TransportState.STARTING || s?.state?.value == TransportState.STARTING -> TransportState.STARTING
            primary.state.value == TransportState.ERROR -> TransportState.ERROR
            else -> TransportState.STOPPED
        }
        _discovering.value = primary.discovering.value || (s?.discovering?.value == true)
    }

    private val secondaryScope = scope
    private var secondaryJobs = ArrayList<kotlinx.coroutines.Job>()

    /** Starts the extra radio (if the factory gives one) alongside the primary; idempotent. */
    private fun attachSecondary() {
        if (secondary != null) return
        val t = extra() ?: return
        secondary = t
        secondaryJobs += secondaryScope.launch { t.events.collect { inbox.send(it) } }
        secondaryJobs += secondaryScope.launch { t.endpoints.collect { refreshEndpoints() } }
        secondaryJobs += secondaryScope.launch { t.state.collect { refreshState() } }
        secondaryJobs += secondaryScope.launch { t.discovering.collect { refreshState() } }
    }

    private fun detachSecondary() {
        val t = secondary ?: return
        runCatching { t.stop() }
        secondaryJobs.forEach { it.cancel() }; secondaryJobs.clear()
        secondary = null
        refreshEndpoints(); refreshState()
    }

    override fun start(localName: String) {
        this.localName = localName
        primary.start(localName)
        attachSecondary()
        secondary?.start(localName)
    }

    override fun stop() { primary.stop(); detachSecondary() }

    /** Turn the extra radio on or off while running (the "fast Wi-Fi links" setting). */
    fun setSecondaryEnabled(enabled: Boolean) {
        if (enabled) {
            attachSecondary()
            if (primary.state.value != TransportState.STOPPED) secondary?.start(localName)
        } else detachSecondary()
    }

    override fun setDiscovery(enabled: Boolean) { primary.setDiscovery(enabled); secondary?.setDiscovery(enabled) }
    override fun rotateName(localName: String) { this.localName = localName; primary.rotateName(localName); secondary?.rotateName(localName) }
    override fun setLowPower(enabled: Boolean) { primary.setLowPower(enabled); secondary?.setLowPower(enabled) }
    override fun restartRadio() { primary.restartRadio(); secondary?.restartRadio() }
    override fun connect(endpointId: String) = ownerOf(endpointId).connect(endpointId)
    override fun disconnect(endpointId: String) = ownerOf(endpointId).disconnect(endpointId)
    override fun send(endpointId: String, bytes: ByteArray): Long = ownerOf(endpointId).send(endpointId, bytes)
}
