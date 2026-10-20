package app.farhop.transport

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.DiscoverySession
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.PublishConfig
import android.net.wifi.aware.PublishDiscoverySession
import android.net.wifi.aware.SubscribeConfig
import android.net.wifi.aware.SubscribeDiscoverySession
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareNetworkInfo
import android.net.wifi.aware.WifiAwareNetworkSpecifier
import android.net.wifi.aware.WifiAwareSession
import android.os.Handler
import android.os.Looper
import app.farhop.util.MeshLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet6Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Wi-Fi Aware (NAN) as a second radio: phones in a synchronised cluster find
 * each other with no access point, no prompt and no hotspot, then open an
 * encrypted data path and talk over a plain socket at Wi-Fi speed.
 *
 *   publish  "farhop"  (service info = our rotating name)      — everyone
 *   subscribe "farhop" → onServiceDiscovered(peer)              — everyone
 *   subscriber:  sendMessage(peer, "H:<name>")                   — says hello
 *   publisher:   on hello → ServerSocket(port) + requestNetwork(peer, port, psk)   (responder)
 *   subscriber:  requestNetwork(peer, psk) → onCapabilities → connect([ipv6]:port) (initiator)
 *   both:        length-prefixed frames (u32 ‖ bytes ≤ 32 KiB), the same Wire frames as Nearby
 *
 * Endpoint ids are "aw:" + a short hash, so they never collide with Nearby's.
 * The app layer still authenticates every link; the PSK only stops casual
 * sniffing of the data path.
 */
class WifiAwareTransport(
    private val context: Context,
    private val scope: CoroutineScope,
) : Transport {

    private val inbox = Channel<TransportEvent>(Channel.UNLIMITED)
    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<TransportEvent> = _events
    private val _endpoints = MutableStateFlow<Map<String, Endpoint>>(emptyMap())
    override val endpoints: StateFlow<Map<String, Endpoint>> = _endpoints
    private val _state = MutableStateFlow(TransportState.STOPPED)
    override val state: StateFlow<TransportState> = _state
    private val _discovering = MutableStateFlow(false)
    override val discovering: StateFlow<Boolean> = _discovering

    init { scope.launch {
            // A SharedFlow drops values while nobody listens; wait for the engine before pumping.
            _events.subscriptionCount.first { it > 0 }
            for (e in inbox) _events.emit(e)
        } }

    private val handler = Handler(Looper.getMainLooper())
    private val manager: WifiAwareManager? get() = context.getSystemService(Context.WIFI_AWARE_SERVICE) as? WifiAwareManager
    private val cm: ConnectivityManager get() = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private var session: WifiAwareSession? = null
    private var publish: PublishDiscoverySession? = null
    private var subscribe: SubscribeDiscoverySession? = null
    private var localName = ""
    private var wantDiscovery = true
    private val payloadIds = AtomicLong(1_000_000L)

    private class Peer(val id: String, val handle: PeerHandle, val name: String, val viaSubscribe: Boolean) {
        var socket: Socket? = null
        var out: DataOutputStream? = null
        var server: ServerSocket? = null
        var callback: ConnectivityManager.NetworkCallback? = null
        var connecting = false
    }
    private val peers = ConcurrentHashMap<String, Peer>()

    companion object {
        const val SERVICE = "farhop"
        const val PREFIX = "aw:"
        private const val PSK = "farhop-aware-v1"
        private const val MAX_FRAME = 32 * 1024

        fun supported(context: Context): Boolean =
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE) &&
                (context.getSystemService(Context.WIFI_AWARE_SERVICE) as? WifiAwareManager)?.isAvailable == true

        private fun idFor(handle: PeerHandle, name: String) = PREFIX + Integer.toHexString((handle.hashCode() * 31 + name.hashCode()) and 0x7FFFFFFF)
    }

    // ---- lifecycle ----------------------------------------------------------

    override fun start(localName: String) {
        if (_state.value == TransportState.RUNNING || _state.value == TransportState.STARTING) return
        this.localName = localName
        val m = manager
        if (m == null || !m.isAvailable) { fail("attach", "Wi-Fi Aware is not available on this phone right now"); return }
        _state.value = TransportState.STARTING
        try {
            m.attach(object : AttachCallback() {
                override fun onAttached(s: WifiAwareSession) {
                    session = s
                    startPublish()
                    if (wantDiscovery) startSubscribe()
                    _state.value = TransportState.RUNNING
                }
                override fun onAttachFailed() { fail("attach", "could not join the Aware cluster") }
            }, handler)
        } catch (e: Exception) { fail("attach", e.message ?: "attach threw") }
    }

    @Suppress("MissingPermission")
    private fun startPublish() {
        val s = session ?: return
        try {
            s.publish(
                PublishConfig.Builder().setServiceName(SERVICE).setServiceSpecificInfo(localName.toByteArray()).build(),
                object : DiscoverySessionCallback() {
                    override fun onPublishStarted(p: PublishDiscoverySession) { publish = p }
                    override fun onMessageReceived(peerHandle: PeerHandle, message: ByteArray) {
                        val text = String(message)
                        if (!text.startsWith("H:")) return
                        val name = text.removePrefix("H:").take(16)
                        val id = idFor(peerHandle, name)
                        val peer = peers.getOrPut(id) { Peer(id, peerHandle, name, viaSubscribe = false) }
                        if (!_endpoints.value.containsKey(id)) {
                            _endpoints.update { it + (id to Endpoint(id, name, LinkState.FOUND, System.currentTimeMillis())) }
                            inbox.trySend(TransportEvent.Found(id, name))
                        }
                        respond(peer)
                    }
                    override fun onSessionTerminated() { publish = null }
                },
                handler,
            )
        } catch (e: Exception) { fail("publish", e.message ?: "publish threw") }
    }

    @Suppress("MissingPermission")
    private fun startSubscribe() {
        val s = session ?: return
        if (_discovering.value) return
        try {
            s.subscribe(
                SubscribeConfig.Builder().setServiceName(SERVICE).build(),
                object : DiscoverySessionCallback() {
                    override fun onSubscribeStarted(sub: SubscribeDiscoverySession) { subscribe = sub; _discovering.value = true }
                    override fun onServiceDiscovered(peerHandle: PeerHandle, serviceSpecificInfo: ByteArray?, matchFilter: MutableList<ByteArray>?) {
                        val name = serviceSpecificInfo?.let { String(it) }?.take(16) ?: "?"
                        val id = idFor(peerHandle, name)
                        if (peers.containsKey(id)) return
                        peers[id] = Peer(id, peerHandle, name, viaSubscribe = true)
                        _endpoints.update { it + (id to Endpoint(id, name, LinkState.FOUND, System.currentTimeMillis())) }
                        inbox.trySend(TransportEvent.Found(id, name))
                    }
                    override fun onServiceLost(peerHandle: PeerHandle, reason: Int) {
                        peers.values.filter { it.handle == peerHandle && it.socket == null }.forEach { dropPeer(it.id, lost = true) }
                    }
                    override fun onSessionTerminated() { subscribe = null; _discovering.value = false }
                },
                handler,
            )
        } catch (e: Exception) { fail("subscribe", e.message ?: "subscribe threw") }
    }

    override fun stop() {
        peers.keys.toList().forEach { dropPeer(it, lost = false) }
        runCatching { subscribe?.close() }; subscribe = null
        runCatching { publish?.close() }; publish = null
        runCatching { session?.close() }; session = null
        _discovering.value = false
        _endpoints.value = emptyMap()
        _state.value = TransportState.STOPPED
    }

    override fun setDiscovery(enabled: Boolean) {
        wantDiscovery = enabled
        if (_state.value != TransportState.RUNNING) return
        if (enabled) startSubscribe() else { runCatching { subscribe?.close() }; subscribe = null; _discovering.value = false }
    }

    override fun rotateName(localName: String) {
        if (localName == this.localName) return
        this.localName = localName
        if (_state.value != TransportState.RUNNING) return
        runCatching { publish?.updatePublish(PublishConfig.Builder().setServiceName(SERVICE).setServiceSpecificInfo(localName.toByteArray()).build()) }
    }

    /** Aware is already the low-power discovery radio; the data path is only opened on demand. Nothing to switch. */
    override fun setLowPower(enabled: Boolean) = Unit

    override fun restartRadio() {
        if (_state.value == TransportState.STOPPED) return
        val name = localName
        stop()
        start(name)
    }

    private fun fail(stage: String, message: String) {
        MeshLog.w("aware $stage: $message")
        _state.value = TransportState.ERROR
        inbox.trySend(TransportEvent.Error("Wi-Fi Aware $stage failed: $message", -1, "aware-$stage"))
    }

    // ---- data paths ---------------------------------------------------------

    /** Subscriber side: say hello so the publisher opens a path for us; the publisher answers with a network. */
    override fun connect(endpointId: String) {
        val peer = peers[endpointId] ?: return
        if (peer.socket != null || peer.connecting) return
        peer.connecting = true
        _endpoints.update { m -> m[endpointId]?.let { m + (endpointId to it.copy(state = LinkState.CONNECTING)) } ?: m }
        if (peer.viaSubscribe) {
            val sub = subscribe ?: run { peer.connecting = false; return }
            runCatching { sub.sendMessage(peer.handle, 1, "H:$localName".toByteArray()) }
            initiate(peer, sub)
        }
        // Publisher side: the path is opened in respond() when the hello arrives.
    }

    /** Publisher: open a listening socket and ask for a network to this peer, telling it our port. */
    private fun respond(peer: Peer) {
        if (peer.socket != null || peer.callback != null) return
        val pub = publish ?: return
        val server = runCatching { ServerSocket(0) }.getOrNull() ?: return
        peer.server = server
        val spec = WifiAwareNetworkSpecifier.Builder(pub, peer.handle).setPskPassphrase(PSK).setPort(server.localPort).build()
        val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI_AWARE).setNetworkSpecifier(spec).build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch(Dispatchers.IO) {
                    val sock = runCatching { server.accept() }.getOrNull() ?: return@launch
                    runCatching { network.bindSocket(sock) }
                    attach(peer, sock)
                }
            }
            override fun onLost(network: Network) { dropPeer(peer.id, lost = false) }
            override fun onUnavailable() { dropPeer(peer.id, lost = false) }
        }
        peer.callback = cb
        runCatching { cm.requestNetwork(req, cb, handler) }.onFailure { MeshLog.w("aware respond requestNetwork", it); dropPeer(peer.id, lost = false) }
    }

    /** Subscriber: ask for a network to the publisher; the capabilities tell us its address and port. */
    private fun initiate(peer: Peer, sub: DiscoverySession) {
        val spec = WifiAwareNetworkSpecifier.Builder(sub, peer.handle).setPskPassphrase(PSK).build()
        val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI_AWARE).setNetworkSpecifier(spec).build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (peer.socket != null) return
                val info = caps.transportInfo as? WifiAwareNetworkInfo ?: return
                val addr = info.peerIpv6Addr ?: return
                val port = info.port
                if (port <= 0) return
                scope.launch(Dispatchers.IO) {
                    val sock = runCatching {
                        network.socketFactory.createSocket().also { it.connect(InetSocketAddress(addr as Inet6Address, port), 8_000) }
                    }.getOrNull() ?: run { dropPeer(peer.id, lost = false); return@launch }
                    attach(peer, sock)
                }
            }
            override fun onLost(network: Network) { dropPeer(peer.id, lost = false) }
            override fun onUnavailable() { dropPeer(peer.id, lost = false) }
        }
        peer.callback = cb
        runCatching { cm.requestNetwork(req, cb, handler) }.onFailure { MeshLog.w("aware initiate requestNetwork", it); dropPeer(peer.id, lost = false) }
    }

    /** A socket is up: start the reader and announce the link. */
    private fun attach(peer: Peer, sock: Socket) {
        synchronized(peer) {
            if (peer.socket != null) { runCatching { sock.close() }; return }
            peer.socket = sock
            peer.out = DataOutputStream(sock.getOutputStream().buffered())
            peer.connecting = false
        }
        _endpoints.update { m -> m[peer.id]?.let { m + (peer.id to it.copy(state = LinkState.CONNECTED, connectedAt = System.currentTimeMillis())) } ?: m }
        inbox.trySend(TransportEvent.Connected(peer.id, peer.name))
        scope.launch(Dispatchers.IO) {
            val input = DataInputStream(sock.getInputStream().buffered())
            try {
                while (true) {
                    val len = input.readInt()
                    if (len <= 0 || len > MAX_FRAME) break
                    val bytes = ByteArray(len)
                    input.readFully(bytes)
                    inbox.trySend(TransportEvent.Data(peer.id, bytes))
                }
            } catch (_: Exception) {
            } finally {
                dropPeer(peer.id, lost = false)
            }
        }
    }

    override fun disconnect(endpointId: String) {
        dropPeer(endpointId, lost = false)
        inbox.trySend(TransportEvent.Disconnected(endpointId))
    }

    override fun send(endpointId: String, bytes: ByteArray): Long {
        val peer = peers[endpointId] ?: return Transport.NOT_SENT
        val out = peer.out ?: return Transport.NOT_SENT
        if (bytes.size > MAX_FRAME) return Transport.NOT_SENT
        val id = payloadIds.getAndIncrement()
        scope.launch(Dispatchers.IO) {
            val ok = runCatching { synchronized(out) { out.writeInt(bytes.size); out.write(bytes); out.flush() } }.isSuccess
            inbox.trySend(if (ok) TransportEvent.Sent(endpointId, id) else TransportEvent.SendFailed(endpointId, id))
            if (!ok) dropPeer(endpointId, lost = false)
        }
        return id
    }

    private fun dropPeer(id: String, lost: Boolean) {
        val peer = peers.remove(id) ?: return
        val hadSocket = peer.socket != null
        runCatching { peer.socket?.close() }
        runCatching { peer.server?.close() }
        peer.callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        _endpoints.update { it - id }
        if (hadSocket) inbox.trySend(TransportEvent.Disconnected(id)) else if (lost) inbox.trySend(TransportEvent.Lost(id))
    }
}
