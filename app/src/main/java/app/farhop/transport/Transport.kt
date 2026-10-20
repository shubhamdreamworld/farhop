package app.farhop.transport

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * A local wireless link layer. The mesh engine only talks to this interface so
 * Nearby Connections can later sit beside a raw Wi-Fi Direct or Bluetooth RFCOMM
 * implementation (or a loopback one for tests) without touching DTN logic.
 *
 * Transports are untrusted: anything they deliver is authenticated at the
 * application layer (see [app.farhop.mesh.LinkAuth]).
 */
interface Transport {
    val events: SharedFlow<TransportEvent>
    val endpoints: StateFlow<Map<String, Endpoint>>
    val state: StateFlow<TransportState>
    /** Whether discovery (the expensive radio scan) is currently on. */
    val discovering: StateFlow<Boolean>

    /** Advertise under [localName] and start discovering. Idempotent. */
    fun start(localName: String)
    fun stop()

    /**
     * Turn the scan side on or off without touching advertising or existing
     * links. This is the battery knob: advertising is nearly free, scanning
     * is not (see docs/architecture.md, "Power policy").
     */
    fun setDiscovery(enabled: Boolean)

    /** Re-advertise under a new random name so no stable identifier is broadcast. */
    fun rotateName(localName: String)

    /**
     * Low power = Bluetooth Low Energy only (no classic Bluetooth, no Wi-Fi) for
     * advertising, discovery and new links. Slow (fine for text bundles) but
     * cheap; the battery policy turns it on whenever the user is not actively
     * using the app or charging. Existing links are left as they are.
     */
    fun setLowPower(enabled: Boolean)

    /**
     * Stop and start advertising and discovery again, keeping existing links.
     * The connection doctor calls this after a radio error, when Bluetooth
     * comes back, or when a scan has gone quiet for too long. No-op while
     * stopped.
     */
    fun restartRadio()

    fun connect(endpointId: String)
    fun disconnect(endpointId: String)
    /**
     * Queues [bytes] for the endpoint and returns the payload id, or [NOT_SENT] when it is not
     * connected. Completion arrives later as [TransportEvent.Sent] or [TransportEvent.SendFailed].
     * Payload ids can be negative (Nearby's are random 64-bit values): test against [NOT_SENT],
     * never against zero — that mistake dropped every other frame.
     */
    fun send(endpointId: String, bytes: ByteArray): Long

    companion object {
        const val NOT_SENT = Long.MIN_VALUE
    }
}

enum class TransportState { STOPPED, STARTING, RUNNING, ERROR }

enum class LinkState { FOUND, CONNECTING, CONNECTED }

data class Endpoint(
    val id: String,
    val name: String,
    val state: LinkState,
    val foundAt: Long,
    val connectedAt: Long? = null,
)

sealed interface TransportEvent {
    data class Found(val endpointId: String, val name: String) : TransportEvent
    data class Lost(val endpointId: String) : TransportEvent
    data class Connected(val endpointId: String, val name: String) : TransportEvent
    data class ConnectFailed(val endpointId: String, val reason: String) : TransportEvent
    data class Disconnected(val endpointId: String) : TransportEvent
    class Data(val endpointId: String, val bytes: ByteArray) : TransportEvent
    /** The radio confirmed the payload reached the endpoint. */
    data class Sent(val endpointId: String, val payloadId: Long) : TransportEvent
    data class SendFailed(val endpointId: String, val payloadId: Long) : TransportEvent
    /** [status] is the Nearby status code (-1 when unknown); [stage] is "advertise" or "discover". */
    data class Error(val message: String, val status: Int = -1, val stage: String = "") : TransportEvent
}
