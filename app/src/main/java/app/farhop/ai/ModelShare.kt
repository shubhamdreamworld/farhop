                val mine = filePayload?.id == update.payloadId
package app.farhop.ai

import android.content.Context
import app.farhop.mesh.MeshEngine
import app.farhop.mesh.ModelOfferEvent
import app.farhop.protocol.BundleKind
import app.farhop.protocol.ModelOffer
import app.farhop.transport.NearbyTransport
import app.farhop.util.MeshLog
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.BandwidthInfo
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionOptions
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionType
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * "Share model with a nearby friend": copies an installed model file to a mutual friend's phone
 * without the internet, so one download (or one USB import) serves a whole group.
 *
 * 1. The giver sends MODEL_OFFER (sealed, mutual friends only) with a fresh 16-byte token.
 * 2. The friend's phone asks its user; on yes it answers MODEL_ACCEPT with the token.
 * 3. Both phones lend their Nearby radio from the mesh ([NearbyTransport.pause]) and open a
 *    separate P2P_POINT_TO_POINT link with ConnectionType.DISRUPTIVE, which lets Nearby move to a
 *    phone-to-phone Wi-Fi hotspot or Wi-Fi Direct (tens of MB/s instead of Bluetooth's tenths).
 *    Both ends are named by hashes of the token, so only the friend who got the sealed offer can
 *    find and join the link; each side refuses any other caller.
 * 4. The file goes as one Nearby FILE payload. The receiver hashes it and installs it only if it
 *    is exactly one of the known files ([LocalModelSpec.identify]) — its own table, not the offer.
 * 5. Both phones give the radio back to the mesh, whatever happened.
 *
 * Messages pause on both phones while the copy runs (a few minutes for the 0.5B).
 */
class ModelShare(
    context: Context,
    private val scope: CoroutineScope,
    private val nearby: NearbyTransport,
    private val local: LocalModel,
    private val engine: () -> MeshEngine,
) {
    private val app = context.applicationContext
    private val client by lazy { Nearby.getConnectionsClient(app) }

    enum class Phase { OFFERED, ASKING, LINKING, COPYING, CHECKING, DONE, FAILED }

    /** What the screen shows. [done]/[total] in bytes; [ms] is the copy time once DONE; [wifi] once Nearby said "high bandwidth". */
    data class Share(
        val phase: Phase,
        val peerName: String,
        val spec: LocalModelSpec,
        val sending: Boolean,
        val done: Long = 0,
        val total: Long = spec.bytes,
        val ms: Long = 0,
        val error: String? = null,
        val wifi: Boolean = false,
    ) {
        val active get() = phase != Phase.DONE && phase != Phase.FAILED
        val mbPerSecond get() = if (ms > 0) total / 1_048_576.0 / (ms / 1000.0) else 0.0
    }

    private val _state = MutableStateFlow<Share?>(null)
    val state: StateFlow<Share?> = _state

    private class Pending(val friend: String, val friendName: String, val spec: LocalModelSpec, val token: ByteArray, val at: Long)
    @Volatile private var outgoing: Pending? = null
    @Volatile private var incoming: Pending? = null
    private var session: Job? = null

    private fun busy() = _state.value?.active == true

    /** Offers [spec] (installed here) to [friendId], a mutual friend linked right now. */
    fun offer(friendId: String, friendName: String, spec: LocalModelSpec) {
        if (busy() || !local.downloaded(spec)) return
        val token = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val p = Pending(friendId, friendName, spec, token, System.currentTimeMillis())
        outgoing = p
        _state.value = Share(Phase.OFFERED, friendName, spec, sending = true)
        scope.launch {
            val sent = engine().sendModelOffer(friendId, BundleKind.MODEL_OFFER, ModelOffer(spec.name, spec.bytes, spec.sha256.hexBytes(), token))
            if (!sent) { fail(p, "Could not reach $friendName."); return@launch }
            delay(ANSWER_TIMEOUT_MS)
            if (outgoing === p && _state.value?.phase == Phase.OFFERED) fail(p, "$friendName did not answer.")
        }
    }

    /** The user said yes to an incoming offer. */
    fun accept() {
        val p = incoming ?: return
        _state.value = Share(Phase.LINKING, p.friendName, p.spec, sending = false)
        session = scope.launch {
            engine().sendModelOffer(p.friend, BundleKind.MODEL_ACCEPT, ModelOffer(p.spec.name, p.spec.bytes, p.spec.sha256.hexBytes(), p.token))
            // Let the yes leave over the mesh before the mesh radio is lent out.
            delay(ACCEPT_HANDOFF_MS)
            receive(p)
        }
    }

    fun decline() {
        val p = incoming ?: return
        incoming = null
        _state.value = null
        scope.launch { engine().sendModelOffer(p.friend, BundleKind.MODEL_ACCEPT, ModelOffer(p.spec.name, p.spec.bytes, p.spec.sha256.hexBytes(), p.token, decline = true)) }
    }

    /** Clears a finished or failed share from the screen. */
    fun dismiss() { if (!busy() || _state.value?.phase == Phase.OFFERED) { _state.value = null; outgoing = null } }

    /** From the engine: an offer or an answer from a mutual friend (the engine already checked that). */
    fun onEvent(ev: ModelOfferEvent) {
        val o = ev.offer
        val spec = LocalModelSpec.byName(o.spec) ?: return
        when (ev.kind) {
            BundleKind.MODEL_OFFER -> {
                // Only the exact published file is ever accepted; an offer of another version is ignored.
                if (o.bytes != spec.bytes || !o.sha256.contentEquals(spec.sha256.hexBytes()) || o.token.size != 16) return
                val p = Pending(ev.from, ev.fromName, spec, o.token, System.currentTimeMillis())
                if (busy() || local.downloaded(spec)) {
                    scope.launch { engine().sendModelOffer(ev.from, BundleKind.MODEL_ACCEPT, ModelOffer(o.spec, o.bytes, o.sha256, o.token, decline = true)) }
                    return
                }
                incoming = p
                _state.value = Share(Phase.ASKING, ev.fromName, spec, sending = false)
            }
            BundleKind.MODEL_ACCEPT -> {
                val p = outgoing ?: return
                if (ev.from != p.friend || !o.token.contentEquals(p.token) || _state.value?.phase != Phase.OFFERED) return
                if (System.currentTimeMillis() - p.at > ANSWER_TIMEOUT_MS) return
                if (o.decline) { fail(p, "${p.friendName} said no, or already has it."); return }
                _state.value = Share(Phase.LINKING, p.friendName, p.spec, sending = true)
                session = scope.launch { send(p) }
            }
        }
    }

    private fun fail(p: Pending, why: String) {
        MeshLog.w("model share failed: $why")
        _state.value = Share(Phase.FAILED, p.friendName, p.spec, sending = p === outgoing, error = why)
        if (p === outgoing) outgoing = null
        if (p === incoming) incoming = null
    }

    // ---- the copy link ----------------------------------------------------------------------

    /** One side of the link: callbacks fill these, the coroutine waits on them. */
    private inner class Link(val p: Pending, val sending: Boolean) {
        val peerEndpoint = CompletableDeferred<String>()
        val finished = CompletableDeferred<String?>() // null = ok, else the reason
        @Volatile var lastProgressAt = System.currentTimeMillis()
        @Volatile var filePayload: Payload? = null
        @Volatile var startedAt = 0L
        val myName = tag(p.token, if (sending) "S" else "R")
        val theirName = tag(p.token, if (sending) "R" else "S")

        val lifecycle = object : ConnectionLifecycleCallback() {
            override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
                if (info.endpointName != theirName) { MeshLog.w("model link: a stranger called; refused"); client.rejectConnection(endpointId); return }
                client.acceptConnection(endpointId, payloads)
            }
            override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
                if (result.status.statusCode == ConnectionsStatusCodes.STATUS_OK) peerEndpoint.complete(endpointId)
                else MeshLog.w("model link failed: ${result.status.statusCode}")
            }
            override fun onDisconnected(endpointId: String) { finished.complete("The link to ${p.friendName} dropped.") }
            override fun onBandwidthChanged(endpointId: String, bandwidthInfo: BandwidthInfo) {
                val high = bandwidthInfo.quality == BandwidthInfo.Quality.HIGH
                MeshLog.d("model link bandwidth: ${bandwidthInfo.quality}")
                _state.value?.let { if (it.active) _state.value = it.copy(wifi = high) }
            }
        }

        val payloads = object : PayloadCallback() {
            override fun onPayloadReceived(endpointId: String, payload: Payload) {
                when (payload.type) {
                    Payload.Type.FILE -> if (!sending && filePayload == null) { filePayload = payload; startedAt = System.currentTimeMillis() }
                    Payload.Type.BYTES -> if (sending) {
                        val word = payload.asBytes()?.decodeToString()
                        finished.complete(if (word == OK) null else "${p.friendName}'s phone found the copy damaged.")
                    }
                    else -> Unit
                }
            }
            override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
                val mine = filePayload?.id == update.payloadId || sending && update.totalBytes > 1_000_000
                if (!mine) return
                lastProgressAt = System.currentTimeMillis()
                when (update.status) {
                    PayloadTransferUpdate.Status.IN_PROGRESS ->
                        _state.value?.let { if (it.active) _state.value = it.copy(phase = Phase.COPYING, done = update.bytesTransferred, total = update.totalBytes.takeIf { t -> t > 0 } ?: it.total) }
                    // The giver now waits for the friend's phone to hash the file (half a minute for the 1.5B).
                    PayloadTransferUpdate.Status.SUCCESS -> if (!sending) scope.launch { check(endpointId) }
                    PayloadTransferUpdate.Status.FAILURE, PayloadTransferUpdate.Status.CANCELED -> finished.complete("The copy stopped half way.")
                    else -> Unit
                }
            }
        }

        val discovery = object : EndpointDiscoveryCallback() {
            override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
                if (info.endpointName != theirName || peerEndpoint.isCompleted) return
                client.requestConnection(myName, endpointId, lifecycle, ConnectionOptions.Builder().setConnectionType(ConnectionType.DISRUPTIVE).build())
                    .addOnFailureListener { MeshLog.w("model link request failed: ${it.message}") }
            }
            override fun onEndpointLost(endpointId: String) {}
        }

        /** Receiver: the file is here; hash it, install it if it is the known file, tell the giver. */
        private suspend fun check(endpointId: String) {
            val ms = System.currentTimeMillis() - startedAt
            val payload = filePayload ?: return
            _state.value?.let { _state.value = it.copy(phase = Phase.CHECKING, done = it.total) }
            val uri = payload.asFile()?.asUri()
            val result = runCatching {
                val input = uri?.let { app.contentResolver.openInputStream(it) } ?: payload.asFile()?.asParcelFileDescriptor()?.let { android.os.ParcelFileDescriptor.AutoCloseInputStream(it) }
                    ?: throw LocalModel.Refused("The copy did not arrive.")
                local.install(input, total = p.spec.bytes, expected = p.spec) { lastProgressAt = System.currentTimeMillis() }
            }
            uri?.let { u -> runCatching { app.contentResolver.delete(u, null, null) } }
            val ok = result.isSuccess
            // Settle this side first: the giver hangs up as soon as it hears the answer.
            if (ok) {
                local.choose(p.spec)
                _state.value = Share(Phase.DONE, p.friendName, p.spec, sending = false, ms = ms, wifi = _state.value?.wifi == true)
                finished.complete(null)
            } else finished.complete(result.exceptionOrNull()?.message ?: "The copy was damaged.")
            runCatching { client.sendPayload(endpointId, Payload.fromBytes((if (ok) OK else BAD).encodeToByteArray())).await() }
        }
    }

    private suspend fun send(p: Pending) = runLink(Link(p, sending = true)) { link ->
        client.startAdvertising(link.myName, SERVICE_ID, link.lifecycle,
            AdvertisingOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).setConnectionType(ConnectionType.DISRUPTIVE).build()).await()
        val ep = withTimeoutOrNull(LINK_TIMEOUT_MS) { link.peerEndpoint.await() } ?: return@runLink "${p.friendName}'s phone did not join the Wi-Fi link."
        val file = local.fileOf(p.spec)
        if (!file.exists()) return@runLink "The model file is gone from this phone."
        val payload = Payload.fromFile(file)
        link.filePayload = payload
        link.startedAt = System.currentTimeMillis()
        client.sendPayload(ep, payload).await()
        null
    }

    private suspend fun receive(p: Pending) = runLink(Link(p, sending = false)) { link ->
        client.startDiscovery(SERVICE_ID, link.discovery, DiscoveryOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build()).await()
        withTimeoutOrNull(LINK_TIMEOUT_MS) { link.peerEndpoint.await() } ?: return@runLink "Could not find ${p.friendName}'s phone for the Wi-Fi link."
        null
    }

    /**
     * Lends the radio, runs [open] (null = the link is up and the copy started, else why not), waits
     * for the end with a stall watchdog, and always gives the radio back.
     */
    private suspend fun runLink(link: Link, open: suspend (Link) -> String?) {
        val p = link.p
        nearby.pause()
        var endpoint: String? = null
        try {
            delay(RADIO_SETTLE_MS)
            val why = runCatching { open(link) }.getOrElse { "Nearby refused: ${it.message}" }
            if (why != null) { fail(p, why); return }
            endpoint = link.peerEndpoint.await()
            link.lastProgressAt = System.currentTimeMillis()
            val outcome = withTimeoutOrNull(MAX_COPY_MS) {
                while (!link.finished.isCompleted) {
                    if (System.currentTimeMillis() - link.lastProgressAt > STALL_MS) link.finished.complete("The copy stalled.")
                    delay(1_000)
                }
                link.finished.await()
            } ?: "The copy took too long."
            if (outcome != null) fail(p, outcome)
            else if (link.sending) {
                val ms = System.currentTimeMillis() - link.startedAt
                _state.value = Share(Phase.DONE, p.friendName, p.spec, sending = true, ms = ms, wifi = _state.value?.wifi == true)
                MeshLog.d("model share: ${p.spec.label} sent in ${ms / 1000} s")
            } else MeshLog.d("model share: ${p.spec.label} received and checked")
        } finally {
            if (!link.sending) delay(ANSWER_FLUSH_MS) // let "ok" reach the giver
            runCatching { endpoint?.let { client.disconnectFromEndpoint(it) } }
            runCatching { if (link.sending) client.stopAdvertising() else client.stopDiscovery() }
            if (link.sending) outgoing = null else incoming = null
            delay(RADIO_SETTLE_MS)
            nearby.resume()
        }
    }

    companion object {
        /** A separate Nearby service: mesh phones never see it, and it is only on during a copy. */
        const val SERVICE_ID = "app.farhop.model.v1"
        private const val OK = "ok"
        private const val BAD = "bad"
        private const val ANSWER_TIMEOUT_MS = 2L * 60 * 1000
        private const val ACCEPT_HANDOFF_MS = 3_000L
        private const val RADIO_SETTLE_MS = 1_500L
        private const val LINK_TIMEOUT_MS = 60_000L
        private const val STALL_MS = 90_000L
        private const val ANSWER_FLUSH_MS = 2_000L
        private const val MAX_COPY_MS = 60L * 60 * 1000

        /** An endpoint name only the two friends can compute: 16 hex characters of SHA-256(token, side). */
        fun tag(token: ByteArray, side: String): String =
            MessageDigest.getInstance("SHA-256").apply { update(token); update(side.encodeToByteArray()) }.digest()
                .joinToString("") { "%02x".format(it) }.take(16)

        fun String.hexBytes(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
