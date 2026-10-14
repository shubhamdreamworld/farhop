package app.farhop.mesh

import app.farhop.data.SettingsRepository
import app.farhop.data.db.BundleEntity
import app.farhop.data.db.BundleOrigin
import app.farhop.data.db.BundleState
import app.farhop.data.db.ContactEntity
import app.farhop.data.db.EncounterEntity
import app.farhop.data.db.HandoffEntity
import app.farhop.data.db.MeshDatabase
import app.farhop.data.db.MessageEntity
import app.farhop.data.db.MessageState
import app.farhop.identity.IdentityStore
import app.farhop.identity.LocalIdentity
import app.farhop.identity.NodeId
import app.farhop.protocol.Auth
import app.farhop.protocol.Bundle
import app.farhop.protocol.BundleCodec
import app.farhop.protocol.BundleKind
import app.farhop.protocol.Frame
import app.farhop.protocol.FrameType
import app.farhop.protocol.Hello
import app.farhop.protocol.Payload
import app.farhop.protocol.VoiceCodec
import app.farhop.protocol.VoiceFrame
import app.farhop.protocol.Wire
import app.farhop.security.Crypto
import app.farhop.security.KeystoreWrap
import app.farhop.transport.Transport
import app.farhop.transport.TransportEvent
import app.farhop.util.MeshLog
import app.farhop.util.toBytesBE
import app.farhop.util.toHex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Public, immutable view of one live link for the UI. */
data class LinkInfo(
    val endpointId: String,
    val endpointName: String,
    val nodeId: String?,
    val peerName: String?,
    val authenticated: Boolean,
    val peerRelays: Boolean,
    val connectedAt: Long,
    val bundlesSent: Int,
    val bundlesReceived: Int,
    /** Capabilities the peer announced in its Hello (see [VoiceCodec.CAP_OPUS]). */
    val peerCaps: List<String> = emptyList(),
)

class IncomingMessage(val contactId: String, val contactName: String, val messageId: String)

/** One decrypted PTT frame. [data] is PCM or an Opus packet depending on [codec]. */
class IncomingVoice(val endpointId: String, val talk: Int, val seq: Long, val flags: Int, val codec: Int, val data: ByteArray)

/**
 * The heart of the app: owns links, authenticates peers, stores bundles,
 * forwards them (store-carry-forward), delivers the ones addressed to us and
 * moves voice frames. Everything runs on [scope]; transport events are handled
 * sequentially so link state needs no finer locking than [linksMutex].
 */
class MeshEngine(
    private val scope: CoroutineScope,
    private val identityStore: IdentityStore,
    private val transport: Transport,
    private val db: MeshDatabase,
    private val settingsRepo: SettingsRepository,
    private val storageCipher: KeystoreWrap,
    /** What we announce in Hello.caps; PCM is always included. */
    private val localCaps: List<String> = listOf(VoiceCodec.CAP_PCM16),
) {
    private class Link(
        val endpointId: String,
        val endpointName: String,
        val connectedAt: Long,
        val myNonce: ByteArray = Crypto.randomBytes(32),
    ) {
        var hello: Hello? = null
        var authSent = false
        var authenticated = false
        var nodeId: String? = null
        var voiceKey: ByteArray? = null
        var talkBase: Int = 0
        var sent = 0
        var received = 0
        var pushed = 0
        val lastSeqByTalk = HashMap<Int, Long>()
    }

    private val linkMap = HashMap<String, Link>()
    private val linksMutex = Mutex()

    private val _links = MutableStateFlow<Map<String, LinkInfo>>(emptyMap())
    val links: StateFlow<Map<String, LinkInfo>> = _links

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val _incoming = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 64)
    val incoming: SharedFlow<IncomingMessage> = _incoming

    private val _voice = MutableSharedFlow<IncomingVoice>(extraBufferCapacity = 512)
    val voice: SharedFlow<IncomingVoice> = _voice

    private val _errors = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val errors: SharedFlow<String> = _errors

    val transportState get() = transport.state
    val endpoints get() = transport.endpoints

    private var eventJob: Job? = null
    private var maintenanceJob: Job? = null

    // ---- lifecycle ----------------------------------------------------------

    fun start() {
        val me = identityStore.current ?: return
        if (_running.value) return
        _running.value = true
        eventJob = scope.launch { transport.events.collect { handle(it) } }
        maintenanceJob = scope.launch { maintenanceLoop() }
        transport.start(me.nodeIdHex.take(ADVERTISED_ID_CHARS))
    }

    fun stop() {
        transport.stop()
        eventJob?.cancel(); eventJob = null
        maintenanceJob?.cancel(); maintenanceJob = null
        scope.launch {
            linksMutex.withLock {
                linkMap.values.forEach { recordEncounter(it) }
                linkMap.clear()
                publishLinks()
            }
        }
        _running.value = false
    }

    private suspend fun maintenanceLoop() {
        while (scope.isActive) {
            runCatching {
                val now = System.currentTimeMillis()
                db.bundles().expire(now)
                db.messages().expireOutgoing(now)
                db.bundles().purgeSettled(now - SETTLED_RETENTION_MS)
                db.encounters().purge(now - ENCOUNTER_RETENTION_MS)
            }.onFailure { MeshLog.w("maintenance failed", it) }
            delay(MAINTENANCE_INTERVAL_MS)
        }
    }

    // ---- transport events ---------------------------------------------------

    private suspend fun handle(event: TransportEvent) {
        val me = identityStore.current ?: return
        when (event) {
            is TransportEvent.Connected -> onConnected(me, event)
            is TransportEvent.Disconnected -> onDisconnected(event.endpointId)
            is TransportEvent.Data -> onData(me, event)
            is TransportEvent.Error -> _errors.tryEmit(event.message)
            is TransportEvent.Found, is TransportEvent.Lost, is TransportEvent.ConnectFailed -> Unit
        }
    }

    private suspend fun onConnected(me: LocalIdentity, e: TransportEvent.Connected) {
        val link = Link(e.endpointId, e.name, System.currentTimeMillis())
        linksMutex.withLock {
            linkMap[e.endpointId] = link
            publishLinks()
        }
        val settings = settingsRepo.current()
        send(
            link,
            Frame(
                t = FrameType.HELLO,
                hello = Hello(
                    signPub = me.signPub,
                    dhPub = me.dhPub,
                    name = me.name.take(MAX_NAME_CHARS),
                    nonce = link.myNonce,
                    relay = settings.relayEnabled,
                    caps = (localCaps + VoiceCodec.CAP_PCM16).distinct(),
                ),
            ),
        )
    }

    private suspend fun onDisconnected(endpointId: String) {
        linksMutex.withLock {
            linkMap.remove(endpointId)?.let { recordEncounter(it) }
            publishLinks()
        }
    }

    private suspend fun onData(me: LocalIdentity, e: TransportEvent.Data) {
        val link = linksMutex.withLock { linkMap[e.endpointId] } ?: return
        val frame = Wire.decode(e.bytes) ?: return
        if (frame.v != Wire.VERSION) return
        when (frame.t) {
            FrameType.HELLO -> frame.hello?.let { onHello(me, link, it) }
            FrameType.AUTH -> frame.auth?.let { onAuth(me, link, it) }
            FrameType.BUNDLE -> if (link.authenticated) frame.bundle?.let { onBundle(me, link, it) }
            FrameType.HAVE -> if (link.authenticated) frame.have?.let { onHave(link, it) }
            FrameType.VOICE -> if (link.authenticated) frame.voice?.let { onVoice(link, it) }
            FrameType.PING -> Unit
        }
    }

    // ---- link authentication -----------------------------------------------

    private suspend fun onHello(me: LocalIdentity, link: Link, hello: Hello) {
        if (link.hello != null) return // one Hello per link
        if (hello.signPub.size != Crypto.KEY_BYTES || hello.dhPub.size != Crypto.KEY_BYTES || hello.nonce.size != 32) {
            transport.disconnect(link.endpointId); return
        }
        if (hello.signPub.contentEquals(me.signPub)) {
            // Our own identity on another endpoint (cloned install). Refuse.
            transport.disconnect(link.endpointId); return
        }
        val nodeId = NodeId.of(hello.signPub).toHex()
        db.contacts().get(nodeId)?.let { if (it.blocked) { transport.disconnect(link.endpointId); return } }
        link.hello = hello
        link.nodeId = nodeId
        send(link, Frame(t = FrameType.AUTH, auth = Auth(LinkAuth.sign(me, link.myNonce, hello))))
        link.authSent = true
    }

    private suspend fun onAuth(me: LocalIdentity, link: Link, auth: Auth) {
        val hello = link.hello ?: return
        if (link.authenticated) return
        if (!LinkAuth.verify(me, link.myNonce, hello, auth.sig)) {
            MeshLog.w("auth failed on ${MeshLog.short(link.endpointId)}")
            transport.disconnect(link.endpointId)
            return
        }
        link.authenticated = true
        link.voiceKey = LinkAuth.voiceKey(me, link.myNonce, hello)
        link.talkBase = LinkAuth.talkIdBase(me, hello)
        upsertContactFromHello(hello)
        linksMutex.withLock { publishLinks() }
        MeshLog.d("link ${MeshLog.short(link.endpointId)} authenticated as ${MeshLog.short(link.nodeId!!)}")
        pushBundles(link)
    }

    private suspend fun upsertContactFromHello(hello: Hello) {
        val nodeId = NodeId.of(hello.signPub).toHex()
        val now = System.currentTimeMillis()
        val existing = db.contacts().get(nodeId)
        val name = hello.name.trim().take(MAX_NAME_CHARS).ifEmpty { "Unnamed" }
        if (existing == null) {
            db.contacts().upsert(ContactEntity(nodeId, name, hello.signPub, hello.dhPub, false, false, now, now, hueOf(nodeId)))
        } else {
            // Keep a user-edited name; refresh keys only if the DH key rotated under the same signing key.
            db.contacts().upsert(existing.copy(dhPub = hello.dhPub, lastSeenAt = now))
        }
    }

    // ---- DTN: outgoing ------------------------------------------------------

    /** Seals [text] for [contactId], stores it and pushes it to every useful link. */
    suspend fun sendText(contactId: String, text: String): String? {
        val me = identityStore.current ?: return null
        val contact = db.contacts().get(contactId) ?: return null
        val body = text.trim().take(Wire.MAX_TEXT_CHARS)
        if (body.isEmpty()) return null
        val settings = settingsRepo.current()
        val bundle = BundleCodec.seal(
            sender = me,
            dstSignPub = contact.signPub,
            dstDhPub = contact.dhPub,
            kind = BundleKind.TEXT,
            payload = Payload(senderSignPub = me.signPub, senderName = me.name, text = body),
            ttlMillis = settings.ttlMillis,
            maxHops = settings.maxHops,
        )
        val id = bundle.h.id.toHex()
        val now = System.currentTimeMillis()
        storeBundle(bundle, BundleOrigin.LOCAL, receivedFrom = null)
        db.messages().insert(
            MessageEntity(
                id = id,
                contactId = contactId,
                outgoing = true,
                bodyEnc = storageCipher.wrap(body.toByteArray()),
                createdAt = now,
                state = MessageState.QUEUED,
                kind = BundleKind.TEXT,
                expiresAt = bundle.h.expires,
            ),
        )
        pushToAllLinks()
        return id
    }

    private suspend fun storeBundle(bundle: Bundle, origin: Int, receivedFrom: String?) {
        val bytes = Wire.encode(Frame(t = FrameType.BUNDLE, bundle = bundle))
        db.bundles().insert(
            BundleEntity(
                id = bundle.h.id.toHex(),
                srcId = bundle.h.src.toHex(),
                dstId = bundle.h.dst.toHex(),
                createdAt = bundle.h.created,
                expiresAt = bundle.h.expires,
                hops = bundle.hops,
                maxHops = bundle.h.maxHops,
                kind = bundle.h.kind,
                bytes = bytes,
                sizeBytes = bytes.size,
                state = BundleState.HELD,
                origin = origin,
                receivedFrom = receivedFrom,
                receivedAt = System.currentTimeMillis(),
            ),
        )
    }

    private suspend fun pushToAllLinks() {
        val targets = linksMutex.withLock { linkMap.values.filter { it.authenticated }.toList() }
        targets.forEach { pushBundles(it) }
    }

    /** Direct delivery first, then hand eligible bundles to the peer if it relays. */
    private suspend fun pushBundles(link: Link) {
        val peerId = link.nodeId ?: return
        val now = System.currentTimeMillis()
        val direct = db.bundles().forDestination(peerId, now, PUSH_BATCH)
        direct.forEach { offer(link, it, toDestination = true) }
        val peerRelays = link.hello?.relay == true
        if (peerRelays && link.pushed < MAX_PUSH_PER_LINK) {
            val relayable = db.bundles().forRelay(peerId, now, (MAX_PUSH_PER_LINK - link.pushed).coerceAtMost(PUSH_BATCH))
            relayable.forEach { offer(link, it, toDestination = false) }
        }
    }

    private suspend fun offer(link: Link, b: BundleEntity, toDestination: Boolean) {
        if (!transport.send(link.endpointId, b.bytes)) return
        link.sent++
        link.pushed++
        db.handoffs().insert(HandoffEntity(b.id, link.nodeId!!, System.currentTimeMillis(), toDestination))
        if (b.origin == BundleOrigin.LOCAL) {
            db.messages().advanceState(b.id, if (toDestination) MessageState.SENT_TO_PEER else MessageState.RELAYED)
        }
        linksMutex.withLock { publishLinks() }
    }

    // ---- DTN: incoming ------------------------------------------------------

    private suspend fun onBundle(me: LocalIdentity, link: Link, bundle: Bundle) {
        val peerId = link.nodeId ?: return
        val now = System.currentTimeMillis()
        if (!BundleCodec.isWellFormed(bundle, now)) {
            MeshLog.w("malformed bundle from ${MeshLog.short(peerId)}"); return
        }
        val id = bundle.h.id.toHex()
        link.received++
        if (db.bundles().exists(id)) {
            sendHave(link, bundle.h.id); return
        }

        if (bundle.h.dst.contentEquals(me.nodeId)) {
            val payload = BundleCodec.open(me, bundle)
            if (payload == null) {
                MeshLog.w("bundle ${MeshLog.short(id)} addressed to us failed to open"); return
            }
            storeBundle(bundle, BundleOrigin.RELAY, receivedFrom = peerId)
            db.bundles().setState(id, BundleState.DELIVERED)
            sendHave(link, bundle.h.id)
            deliver(me, bundle, payload)
            return
        }

        // Not for us: carry it if allowed and within budget.
        val settings = settingsRepo.current()
        if (!settings.relayEnabled) return
        if (bundle.hops + 1 > bundle.h.maxHops) return
        val size = bundle.ct.size + 256
        if (db.bundles().heldBytesFrom(peerId) + size > settings.storageQuotaBytes / PER_PEER_QUOTA_DIVISOR) {
            MeshLog.w("per-peer quota hit for ${MeshLog.short(peerId)}"); return
        }
        if (!makeRoom(size, settings.storageQuotaBytes)) return
        val carried = Bundle(bundle.h, bundle.hops + 1, bundle.eph, bundle.ct, bundle.sig)
        storeBundle(carried, BundleOrigin.RELAY, receivedFrom = peerId)
        sendHave(link, bundle.h.id)
        linksMutex.withLock { publishLinks() }
        // Let other connected peers have it right away.
        val others = linksMutex.withLock { linkMap.values.filter { it.authenticated && it !== link }.toList() }
        others.forEach { pushBundles(it) }
    }

    private suspend fun makeRoom(size: Int, quota: Long): Boolean {
        var held = db.bundles().heldBytes()
        if (held + size <= quota) return true
        for (old in db.bundles().oldestCarried(50)) {
            db.bundles().delete(old.id)
            held -= old.sizeBytes
            if (held + size <= quota) return true
        }
        return false
    }

    private suspend fun deliver(me: LocalIdentity, bundle: Bundle, payload: Payload) {
        val senderId = NodeId.of(payload.senderSignPub).toHex()
        val now = System.currentTimeMillis()
        val senderName = payload.senderName.trim().take(MAX_NAME_CHARS).ifEmpty { "Unnamed" }
        val existing = db.contacts().get(senderId)
        if (existing == null) {
            db.contacts().upsert(ContactEntity(senderId, senderName, payload.senderSignPub, bundle.h.srcDh, false, false, now, now, hueOf(senderId)))
        } else {
            if (existing.blocked) return
            db.contacts().upsert(existing.copy(dhPub = bundle.h.srcDh, lastSeenAt = now))
        }
        when (bundle.h.kind) {
            BundleKind.TEXT -> {
                val text = payload.text ?: return
                val id = bundle.h.id.toHex()
                db.messages().insert(
                    MessageEntity(
                        id = id,
                        contactId = senderId,
                        outgoing = false,
                        bodyEnc = storageCipher.wrap(text.take(Wire.MAX_TEXT_CHARS).toByteArray()),
                        createdAt = bundle.h.created.coerceAtMost(now),
                        state = MessageState.RECEIVED,
                        kind = BundleKind.TEXT,
                        expiresAt = bundle.h.expires,
                    ),
                )
                _incoming.tryEmit(IncomingMessage(senderId, existing?.name ?: senderName, id))
                sendAck(me, payload, bundle)
            }
            BundleKind.ACK -> {
                val acked = payload.ackOf?.toHex() ?: return
                db.messages().setDelivered(acked, MessageState.DELIVERED, now)
                db.bundles().setState(acked, BundleState.DELIVERED)
            }
            else -> Unit
        }
    }

    /** Only the real recipient can produce this, so "Delivered" means delivered. */
    private suspend fun sendAck(me: LocalIdentity, payload: Payload, original: Bundle) {
        val settings = settingsRepo.current()
        val ack = BundleCodec.seal(
            sender = me,
            dstSignPub = payload.senderSignPub,
            dstDhPub = original.h.srcDh,
            kind = BundleKind.ACK,
            payload = Payload(senderSignPub = me.signPub, senderName = me.name, ackOf = original.h.id),
            ttlMillis = settings.ttlMillis,
            maxHops = settings.maxHops,
        )
        storeBundle(ack, BundleOrigin.LOCAL, receivedFrom = null)
        pushToAllLinks()
    }

    private suspend fun onHave(link: Link, id: ByteArray) {
        val peerId = link.nodeId ?: return
        val hex = id.toHex()
        val b = db.bundles().get(hex) ?: return
        val toDst = b.dstId == peerId
        db.handoffs().insert(HandoffEntity(hex, peerId, System.currentTimeMillis(), toDst))
        if (b.origin == BundleOrigin.LOCAL) {
            db.messages().advanceState(hex, if (toDst) MessageState.SENT_TO_PEER else MessageState.RELAYED)
        }
    }

    private fun sendHave(link: Link, id: ByteArray) {
        send(link, Frame(t = FrameType.HAVE, have = id))
    }

    // ---- voice --------------------------------------------------------------

    /**
     * Encrypts and sends one PTT frame on [endpointId]; returns false if the
     * link is gone. [data] is a PCM frame or an Opus packet as told by [codec];
     * the AEAD binds talk, seq and flags, the codec id travels in the clear.
     */
    suspend fun sendVoice(endpointId: String, talk: Int, seq: Long, flags: Int, codec: Int, data: ByteArray): Boolean {
        val link = linksMutex.withLock { linkMap[endpointId] } ?: return false
        val key = link.voiceKey ?: return false
        val talkId = link.talkBase or (talk and Int.MAX_VALUE)
        val ct = Crypto.seal(key, Crypto.counterNonce(talkId, seq), voiceAad(talkId, seq, flags), data)
        return send(link, Frame(t = FrameType.VOICE, voice = VoiceFrame(talkId, seq, flags, codec, ct)))
    }

    private fun onVoice(link: Link, v: VoiceFrame) {
        val key = link.voiceKey ?: return
        if (v.codec != VoiceCodec.PCM16_16K && v.codec != VoiceCodec.OPUS_16K) return
        // Replay / reorder protection: strictly increasing seq per talk burst.
        val last = link.lastSeqByTalk[v.talk]
        if (last != null && v.seq <= last) return
        val data = Crypto.open(key, Crypto.counterNonce(v.talk, v.seq), voiceAad(v.talk, v.seq, v.flags), v.ct) ?: return
        link.lastSeqByTalk[v.talk] = v.seq
        if (v.flags and VOICE_FLAG_END != 0) link.lastSeqByTalk.remove(v.talk)
        if (link.lastSeqByTalk.size > 32) link.lastSeqByTalk.clear()
        _voice.tryEmit(IncomingVoice(link.endpointId, v.talk, v.seq, v.flags, v.codec, data))
    }

    private fun voiceAad(talk: Int, seq: Long, flags: Int): ByteArray = talk.toBytesBE() + seq.toBytesBE() + flags.toBytesBE()

    // ---- helpers ------------------------------------------------------------

    private fun send(link: Link, frame: Frame): Boolean = transport.send(link.endpointId, Wire.encode(frame))

    private suspend fun recordEncounter(link: Link) {
        val id = link.nodeId ?: return
        if (!link.authenticated) return
        runCatching {
            db.encounters().insert(EncounterEntity(peerId = id, peerName = link.hello?.name ?: "", at = System.currentTimeMillis(), bundlesSent = link.sent, bundlesReceived = link.received))
            db.contacts().touch(id, System.currentTimeMillis())
        }
    }

    private suspend fun publishLinks() {
        val snapshot = HashMap<String, LinkInfo>()
        for (l in linkMap.values) {
            val contactName = l.nodeId?.let { db.contacts().get(it)?.name } ?: l.hello?.name
            snapshot[l.endpointId] = LinkInfo(
                endpointId = l.endpointId,
                endpointName = l.endpointName,
                nodeId = l.nodeId,
                peerName = contactName,
                authenticated = l.authenticated,
                peerRelays = l.hello?.relay == true,
                connectedAt = l.connectedAt,
                bundlesSent = l.sent,
                bundlesReceived = l.received,
                peerCaps = l.hello?.caps ?: emptyList(),
            )
        }
        _links.update { snapshot }
    }

    /** Endpoint id of an authenticated link to [nodeId], if any. */
    fun linkFor(nodeId: String): LinkInfo? = _links.value.values.firstOrNull { it.nodeId == nodeId && it.authenticated }

    suspend fun settings() = settingsRepo.settings.first()

    companion object {
        const val VOICE_FLAG_START = 1
        const val VOICE_FLAG_END = 2

        private const val ADVERTISED_ID_CHARS = 8
        private const val MAX_NAME_CHARS = 32
        private const val PUSH_BATCH = 40
        private const val MAX_PUSH_PER_LINK = 200
        private const val PER_PEER_QUOTA_DIVISOR = 4
        private const val MAINTENANCE_INTERVAL_MS = 60_000L
        private const val SETTLED_RETENTION_MS = 24L * 60 * 60 * 1000
        private const val ENCOUNTER_RETENTION_MS = 7L * 24 * 60 * 60 * 1000

        fun hueOf(nodeId: String): Float = (nodeId.take(4).toInt(16) % 360).toFloat()
    }
}
