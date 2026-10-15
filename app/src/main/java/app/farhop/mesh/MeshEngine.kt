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
import app.farhop.data.db.MetVia
import app.farhop.identity.IdentityStore
import app.farhop.identity.LocalIdentity
import app.farhop.identity.NodeId
import app.farhop.protocol.Auth
import app.farhop.protocol.Bloom
import app.farhop.protocol.Bundle
import app.farhop.protocol.BundleCodec
import app.farhop.protocol.BundleKind
import app.farhop.protocol.Frame
import app.farhop.protocol.FrameType
import app.farhop.protocol.HelloBody
import app.farhop.protocol.Payload
import app.farhop.protocol.Presence
import app.farhop.protocol.Probe
import app.farhop.protocol.RelayHello
import app.farhop.protocol.Summary
import app.farhop.protocol.VoiceCodec
import app.farhop.protocol.VoiceFrame
import app.farhop.protocol.Wire
import app.farhop.security.Crypto
import app.farhop.security.KeystoreWrap
import app.farhop.transport.Transport
import app.farhop.transport.TransportEvent
import app.farhop.util.MeshLog
import app.farhop.util.hexToBytes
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
    /** A relay-only link: neither side revealed who it is; bundles still flow. */
    val anonymous: Boolean,
    val peerRelays: Boolean,
    val connectedAt: Long,
    val bundlesSent: Int,
    val bundlesReceived: Int,
    /** Capabilities the peer announced in its Hello (see [VoiceCodec.CAP_OPUS]). */
    val peerCaps: List<String> = emptyList(),
    /** True when the peer was recognised through private presence tags (a known contact). */
    val matchedContact: Boolean = false,
)

class IncomingMessage(val contactId: String, val contactName: String, val messageId: String, val accepted: Boolean)

/** One decrypted PTT frame. [data] is PCM or an Opus packet depending on [codec]. */
class IncomingVoice(val endpointId: String, val talk: Int, val seq: Long, val flags: Int, val codec: Int, val data: ByteArray)

/**
 * The heart of the app: owns links, recognises contacts privately, authenticates
 * peers, stores bundles, forwards them (binary spray-and-wait over
 * store-carry-forward), delivers the ones addressed to us, moves voice frames
 * and runs the battery policy. Transport events are handled sequentially so
 * link state needs no finer locking than [linksMutex].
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
    private val chains = SessionChains(db.chains(), storageCipher)

    private class Link(
        val endpointId: String,
        val endpointName: String,
        val connectedAt: Long,
    ) {
        val myNonce: ByteArray = Crypto.randomBytes(32)
        val myEph: Crypto.DhKeyPair = Crypto.generateDh()
        var theirProbe: Probe? = null
        var matched: ContactEntity? = null
        var pairKey: ByteArray? = null
        var helloSent = false
        var relayHelloSent = false
        var hello: HelloBody? = null
        var authenticated = false
        var anonymous = false
        var nodeId: String? = null
        var voiceKey: ByteArray? = null
        var talkBase: Int = 0
        var peerHave: Bloom? = null
        var summarySent = false
        var sent = 0
        var received = 0
        var pushed = 0
        val lastSeqByTalk = HashMap<Int, Long>()

        /** Identity used for handoff bookkeeping and quotas: node id, or a per-session token for anonymous links. */
        val peerKey: String get() = nodeId ?: "anon:$endpointId"
        val peerRelays: Boolean get() = hello?.relay ?: theirProbe?.relay ?: false
        val ready: Boolean get() = authenticated || anonymous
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

    private val _powerTier = MutableStateFlow(PowerPolicy.Tier.ACTIVE)
    val powerTier: StateFlow<PowerPolicy.Tier> = _powerTier

    private val _schedule = MutableStateFlow(PowerPolicy.schedule(PowerPolicy.Tier.ACTIVE, 0))
    val schedule: StateFlow<PowerPolicy.Schedule> = _schedule

    val transportState get() = transport.state
    val endpoints get() = transport.endpoints
    val discovering get() = transport.discovering

    private val powerInputs = MutableStateFlow(PowerPolicy.Inputs(batteryPercent = 100, charging = false, screenOn = true, foreground = true))
    @Volatile private var foundSinceWindowStart = 0
    @Volatile private var emptyCycles = 0
    @Volatile private var lastNameEpoch = -1L

    private var eventJob: Job? = null
    private var maintenanceJob: Job? = null
    private var powerJob: Job? = null

    // ---- lifecycle ----------------------------------------------------------

    fun start() {
        val me = identityStore.current ?: return
        if (_running.value) return
        _running.value = true
        eventJob = scope.launch { transport.events.collect { handle(it) } }
        maintenanceJob = scope.launch { maintenanceLoop() }
        powerJob = scope.launch { powerLoop() }
        lastNameEpoch = Presence.epoch()
        transport.start(randomName())
        MeshLog.d("engine started as ${MeshLog.short(me.nodeIdHex)}")
    }

    fun stop() {
        transport.stop()
        eventJob?.cancel(); eventJob = null
        maintenanceJob?.cancel(); maintenanceJob = null
        powerJob?.cancel(); powerJob = null
        scope.launch {
            linksMutex.withLock {
                linkMap.values.forEach { recordEncounter(it) }
                linkMap.clear()
                publishLinks()
            }
        }
        _running.value = false
    }

    /** Called by the service whenever battery, screen or foreground state changes. */
    fun updatePower(update: (PowerPolicy.Inputs) -> PowerPolicy.Inputs) {
        powerInputs.update(update)
    }

    /** "Reachable now" for ten minutes: continuous scanning regardless of tier. */
    fun boost() = updatePower { it.copy(boostUntil = System.currentTimeMillis() + PowerPolicy.BOOST_MS) }

    private suspend fun maintenanceLoop() {
        while (scope.isActive) {
            runCatching {
                val now = System.currentTimeMillis()
                val settings = settingsRepo.current()
                db.bundles().expire(now)
                db.messages().expireOutgoing(now)
                db.bundles().purgeSettled(now - SETTLED_RETENTION_MS)
                db.encounters().purge(now - ENCOUNTER_RETENTION_MS)
                db.handoffs().purge(now - HANDOFF_RETENTION_MS)
                chains.advance(now, settings.ttlMillis)
            }.onFailure { MeshLog.w("maintenance failed", it) }
            delay(MAINTENANCE_INTERVAL_MS)
        }
    }

    /**
     * The battery loop: picks a tier from the current inputs, scans for the
     * on-window, rests for the off-window (stretched while nobody is around),
     * and rotates the advertised name once per presence epoch so no stable
     * identifier is ever broadcast.
     */
    private suspend fun powerLoop() {
        while (scope.isActive) {
            val inputs = powerInputs.value.copy(now = System.currentTimeMillis(), mode = settingsRepo.current().powerMode)
            val tier = PowerPolicy.tier(inputs)
            val sched = PowerPolicy.schedule(tier, emptyCycles)
            _powerTier.value = tier
            _schedule.value = sched
            rotateNameIfNewEpoch()
            when {
                sched.advertiseOnly -> {
                    transport.setDiscovery(false)
                    delay(POWER_TICK_MS)
                }
                sched.continuous -> {
                    transport.setDiscovery(true)
                    delay(POWER_TICK_MS)
                }
                else -> {
                    foundSinceWindowStart = 0
                    transport.setDiscovery(true)
                    delay(PowerPolicy.jitter(sched.onMs, Math.random()))
                    val anyLinks = linksMutex.withLock { linkMap.values.any { it.ready } }
                    emptyCycles = if (foundSinceWindowStart > 0 || anyLinks) 0 else emptyCycles + 1
                    transport.setDiscovery(false)
                    val off = PowerPolicy.jitter(PowerPolicy.schedule(tier, emptyCycles).offMs, Math.random())
                    // Wake early if the inputs change (charger plugged in, screen on, boost).
                    val end = System.currentTimeMillis() + off
                    while (System.currentTimeMillis() < end && scope.isActive) {
                        delay(POWER_TICK_MS.coerceAtMost(end - System.currentTimeMillis()).coerceAtLeast(50))
                        if (PowerPolicy.tier(powerInputs.value.copy(now = System.currentTimeMillis(), mode = inputs.mode)) == PowerPolicy.Tier.ACTIVE) break
                    }
                }
            }
        }
    }

    private fun rotateNameIfNewEpoch() {
        val e = Presence.epoch()
        if (e != lastNameEpoch) {
            lastNameEpoch = e
            transport.rotateName(randomName())
        }
    }

    private fun randomName(): String = Crypto.randomBytes(4).toHex()

    // ---- transport events ---------------------------------------------------

    private suspend fun handle(event: TransportEvent) {
        val me = identityStore.current ?: return
        when (event) {
            is TransportEvent.Found -> { foundSinceWindowStart++; emptyCycles = 0 }
            is TransportEvent.Connected -> onConnected(me, event)
            is TransportEvent.Disconnected -> onDisconnected(event.endpointId)
            is TransportEvent.Data -> onData(me, event)
            is TransportEvent.Error -> _errors.tryEmit(event.message)
            is TransportEvent.Lost, is TransportEvent.ConnectFailed -> Unit
        }
    }

    private suspend fun onConnected(me: LocalIdentity, e: TransportEvent.Connected) {
        val link = Link(e.endpointId, e.name, System.currentTimeMillis())
        linksMutex.withLock {
            linkMap[e.endpointId] = link
            publishLinks()
        }
        val settings = settingsRepo.current()
        val epoch = Presence.epoch()
        val tags = ArrayList<ByteArray>()
        for (c in db.contacts().allUnblocked()) {
            tags += Presence.announceTags(Presence.pairKey(me.dhPriv, c.dhPub), epoch)
        }
        val probe = Probe(
            epoch = epoch,
            nonce = link.myNonce,
            tags = Probe.joinTags(Presence.pad(tags).take(Presence.MAX_TAGS)),
            open = settings.discoverable,
            relay = settings.relayEnabled,
        )
        send(link, Frame(t = FrameType.PROBE, probe = probe))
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
            FrameType.PROBE -> frame.probe?.let { onProbe(me, link, it) }
            FrameType.HELLO -> onHelloFrame(me, link, frame)
            FrameType.AUTH -> frame.auth?.let { onAuth(me, link, it) }
            FrameType.RELAY_HELLO -> frame.relayHello?.let { onRelayHello(link) }
            FrameType.SUMMARY -> if (link.ready) frame.summary?.let { onSummary(link, it) }
            FrameType.BUNDLE -> if (link.ready) frame.bundle?.let { onBundle(me, link, it) }
            FrameType.HAVE -> if (link.ready) frame.have?.let { onHave(link, it) }
            FrameType.VOICE -> if (link.authenticated) frame.voice?.let { onVoice(link, it) }
            FrameType.PING -> Unit
        }
    }

    // ---- link setup: probe → hello/auth or relay-only ----------------------

    private suspend fun onProbe(me: LocalIdentity, link: Link, probe: Probe) {
        if (link.theirProbe != null) return
        if (probe.nonce.size != 32 || probe.tags.size % Presence.TAG_BYTES != 0 || probe.tags.size > Presence.MAX_TAGS * Presence.TAG_BYTES) {
            transport.disconnect(link.endpointId); return
        }
        if (kotlin.math.abs(probe.epoch - Presence.epoch()) > 2) {
            MeshLog.w("probe epoch skew too large"); transport.disconnect(link.endpointId); return
        }
        link.theirProbe = probe
        val settings = settingsRepo.current()

        // Do any of the peer's tags belong to one of our contacts?
        val theirs = HashSet<Long>()
        probe.tagList().forEach { theirs += Presence.key(it) }
        var match: ContactEntity? = null
        var pairKey: ByteArray? = null
        val epoch = Presence.epoch()
        for (c in db.contacts().allUnblocked()) {
            val k = Presence.pairKey(me.dhPriv, c.dhPub)
            if (Presence.acceptTags(k, epoch).any { Presence.key(it) in theirs }) { match = c; pairKey = k; break }
        }

        when {
            match != null -> {
                link.matched = match
                link.pairKey = pairKey
                sendSealedHello(me, link, match, pairKey!!, settings.relayEnabled)
            }
            settings.discoverable && probe.open -> {
                sendClearHello(me, link, settings.relayEnabled)
            }
            settings.relayEnabled && probe.relay -> {
                sendRelayHello(link)
            }
            else -> {
                // Nothing to do together: a stranger who is not relaying and not open.
                transport.disconnect(link.endpointId)
            }
        }
    }

    private fun helloBody(me: LocalIdentity, link: Link, relay: Boolean) = HelloBody(
        signPub = me.signPub,
        dhPub = me.dhPub,
        kemPub = me.kemPub,
        ephPub = link.myEph.pub,
        name = me.name.take(MAX_NAME_CHARS),
        relay = relay,
        caps = (localCaps + VoiceCodec.CAP_PCM16).distinct(),
    )

    private fun sendSealedHello(me: LocalIdentity, link: Link, contact: ContactEntity, pairKey: ByteArray, relay: Boolean) {
        if (link.helloSent) return
        val theirNonce = link.theirProbe?.nonce ?: return
        val key = Presence.helloKey(pairKey, link.myNonce, theirNonce)
        val nonce = Crypto.counterNonce(LinkAuth.helloStream(me.signPub, contact.signPub), 0)
        val ct = Crypto.seal(key, nonce, link.myNonce + theirNonce, Wire.encodeHello(helloBody(me, link, relay)))
        link.helloSent = true
        send(link, Frame(t = FrameType.HELLO, helloEnc = ct))
    }

    private fun sendClearHello(me: LocalIdentity, link: Link, relay: Boolean) {
        if (link.helloSent) return
        link.helloSent = true
        send(link, Frame(t = FrameType.HELLO, hello = helloBody(me, link, relay)))
    }

    private fun sendRelayHello(link: Link) {
        if (link.relayHelloSent) return
        link.relayHelloSent = true
        send(link, Frame(t = FrameType.RELAY_HELLO, relayHello = RelayHello(Crypto.randomBytes(8))))
    }

    private suspend fun onHelloFrame(me: LocalIdentity, link: Link, frame: Frame) {
        if (link.hello != null || link.anonymous) return
        val theirNonce = link.theirProbe?.nonce ?: return
        val settings = settingsRepo.current()
        val body: HelloBody = when {
            frame.helloEnc != null -> {
                val contact = link.matched ?: return // can't read it; the peer knows us but we don't know them
                val key = Presence.helloKey(link.pairKey!!, link.myNonce, theirNonce)
                val nonce = Crypto.counterNonce(LinkAuth.helloStream(contact.signPub, me.signPub), 0)
                val plain = Crypto.open(key, nonce, theirNonce + link.myNonce, frame.helloEnc) ?: run {
                    MeshLog.w("sealed hello failed to open"); transport.disconnect(link.endpointId); return
                }
                val b = Wire.decodeHello(plain) ?: return
                if (!b.signPub.contentEquals(contact.signPub)) {
                    MeshLog.w("sealed hello identity mismatch"); transport.disconnect(link.endpointId); return
                }
                b
            }
            frame.hello != null -> {
                if (!settings.discoverable) {
                    // We are not meeting strangers; offer to relay instead.
                    if (settings.relayEnabled && link.theirProbe?.relay == true) sendRelayHello(link) else transport.disconnect(link.endpointId)
                    return
                }
                frame.hello
            }
            else -> return
        }
        if (body.signPub.size != Crypto.KEY_BYTES || body.dhPub.size != Crypto.KEY_BYTES || body.ephPub.size != Crypto.KEY_BYTES || body.kemPub.size != Crypto.Kem.PUB_BYTES) {
            transport.disconnect(link.endpointId); return
        }
        if (body.signPub.contentEquals(me.signPub)) {
            transport.disconnect(link.endpointId); return // cloned identity
        }
        val nodeId = NodeId.of(body.signPub).toHex()
        db.contacts().get(nodeId)?.let { if (it.blocked) { transport.disconnect(link.endpointId); return } }
        link.hello = body
        link.nodeId = nodeId
        if (!link.helloSent) {
            // The peer matched us but we had no tag for them (they scanned our code): answer in clear only if open.
            if (settings.discoverable) sendClearHello(me, link, settings.relayEnabled) else { sendRelayHello(link); link.hello = null; link.nodeId = null; return }
        }
        send(link, Frame(t = FrameType.AUTH, auth = Auth(LinkAuth.sign(me, link.myNonce, link.myEph.pub, theirNonce, body.signPub))))
    }

    private suspend fun onAuth(me: LocalIdentity, link: Link, auth: Auth) {
        val hello = link.hello ?: return
        val theirNonce = link.theirProbe?.nonce ?: return
        if (link.authenticated) return
        if (!LinkAuth.verify(me, link.myNonce, theirNonce, hello, auth.sig)) {
            MeshLog.w("auth failed on ${MeshLog.short(link.endpointId)}")
            transport.disconnect(link.endpointId)
            return
        }
        link.authenticated = true
        val secrets = LinkAuth.secrets(me, link.myNonce, link.myEph.priv, theirNonce, hello)
        link.voiceKey = secrets.voiceKey
        link.talkBase = LinkAuth.talkIdBase(me, hello.signPub)
        val contactId = link.nodeId!!
        upsertContactFromHello(hello, matched = link.matched != null)
        chains.establish(contactId, secrets.root)
        linksMutex.withLock { publishLinks() }
        MeshLog.d("link ${MeshLog.short(link.endpointId)} authenticated as ${MeshLog.short(contactId)}")
        sendSummary(link)
        pushBundles(link)
    }

    private suspend fun onRelayHello(link: Link) {
        if (link.authenticated) return
        val settings = settingsRepo.current()
        if (!settings.relayEnabled) { transport.disconnect(link.endpointId); return }
        if (!link.anonymous) {
            link.anonymous = true
            link.hello = null
            link.nodeId = null
            sendRelayHello(link)
            linksMutex.withLock { publishLinks() }
            MeshLog.d("link ${MeshLog.short(link.endpointId)} is relay-only")
            sendSummary(link)
            pushBundles(link)
        }
    }

    private suspend fun upsertContactFromHello(hello: HelloBody, matched: Boolean) {
        val nodeId = NodeId.of(hello.signPub).toHex()
        val now = System.currentTimeMillis()
        val existing = db.contacts().get(nodeId)
        val name = hello.name.trim().take(MAX_NAME_CHARS).ifEmpty { "Unnamed" }
        val kemHash = Crypto.sha256(hello.kemPub)
        if (existing == null) {
            db.contacts().upsert(
                ContactEntity(
                    nodeId, name, hello.signPub, hello.dhPub, verified = false, blocked = false,
                    firstSeenAt = now, lastSeenAt = now, hue = hueOf(nodeId),
                    kemPub = hello.kemPub, kemHash = kemHash, accepted = false, metVia = MetVia.LINK,
                ),
            )
        } else {
            // A QR-bound KEM hash must match the key the Hello delivers; otherwise keep the old key and flag it.
            val kemOk = existing.kemHash == null || existing.kemHash.contentEquals(kemHash)
            db.contacts().upsert(
                existing.copy(
                    dhPub = hello.dhPub,
                    lastSeenAt = now,
                    kemPub = if (kemOk) hello.kemPub else existing.kemPub,
                    kemHash = existing.kemHash ?: kemHash,
                    keyChangedAt = if (kemOk) existing.keyChangedAt else now,
                    accepted = existing.accepted || matched,
                ),
            )
            if (!kemOk) MeshLog.w("KEM key for ${MeshLog.short(nodeId)} does not match the scanned code")
        }
    }

    // ---- summaries ----------------------------------------------------------

    private suspend fun sendSummary(link: Link) {
        if (link.summarySent) return
        link.summarySent = true
        val held = db.bundles().heldIds().map { it.hexToBytes() }
        val delivered = db.bundles().deliveredIds().map { it.hexToBytes() }
        send(link, Frame(t = FrameType.SUMMARY, summary = Summary(Bloom.of(held).toWire(), Bloom.of(delivered).toWire(), held.size)))
    }

    private suspend fun onSummary(link: Link, s: Summary) {
        link.peerHave = Bloom.fromWire(s.have)
        // Gossip of delivered ids only ever purges bundles we *carry* for others;
        // our own messages are marked delivered solely by a signed ACK we opened.
        Bloom.fromWire(s.delivered)?.let { done ->
            for (b in db.bundles().carried()) {
                if (done.mightContain(b.id.hexToBytes())) db.bundles().setState(b.id, BundleState.DELIVERED)
            }
        }
        pushBundles(link)
    }

    // ---- DTN: outgoing ------------------------------------------------------

    /** Seals [text] for [contactId], stores it and pushes it to every useful link. */
    suspend fun sendText(contactId: String, text: String): String? {
        val me = identityStore.current ?: return null
        val contact = db.contacts().get(contactId) ?: return null
        val body = text.trim().take(Wire.MAX_TEXT_CHARS)
        if (body.isEmpty()) return null
        val settings = settingsRepo.current()
        val bundle = seal(me, contact, BundleKind.TEXT, Payload(senderSignPub = me.signPub, senderName = me.name, text = body), settings)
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

    /** Seals with every layer we can for this contact: static DH always, chain if we ever linked, ML-KEM if we hold their key. */
    private suspend fun seal(me: LocalIdentity, contact: ContactEntity, kind: Int, payload: Payload, settings: app.farhop.data.MeshSettings): Bundle {
        val chain = chains.sealing(contact.nodeId)
        return BundleCodec.seal(
            sender = me,
            dstSignPub = contact.signPub,
            dstDhPub = contact.dhPub,
            kind = kind,
            payload = payload,
            ttlMillis = settings.ttlMillis,
            maxHops = settings.maxHops,
            copies = settings.sprayCopies,
            extras = BundleCodec.Extras(
                chainId = chain?.chainId,
                chainKey = chain?.key,
                period = chain?.period ?: 0,
                kemPub = contact.kemPub,
            ),
        )
    }

    /** How the next message to [contactId] would be protected, for the UI. */
    suspend fun protectionFor(contactId: String): Int {
        val c = db.contacts().get(contactId) ?: return 0
        var mode = app.farhop.protocol.BundleMode.STATIC
        if (chains.sealing(contactId) != null) mode = mode or app.farhop.protocol.BundleMode.RATCHET
        if (c.kemPub != null) mode = mode or app.farhop.protocol.BundleMode.PQ
        return mode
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
                copies = bundle.copies,
                kind = bundle.h.kind,
                mode = bundle.h.mode,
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
        val targets = linksMutex.withLock { linkMap.values.filter { it.ready }.toList() }
        targets.forEach { pushBundles(it) }
    }

    /**
     * Direct delivery first (all copies), then binary spray to a relaying peer:
     * hand over half the remaining copies and keep the rest. A bundle down to
     * one copy only ever goes to its destination (the "wait" phase).
     */
    private suspend fun pushBundles(link: Link) {
        val now = System.currentTimeMillis()
        val peerKey = link.peerKey
        link.nodeId?.let { nodeId ->
            db.bundles().forDestination(nodeId, now, PUSH_BATCH).forEach { offer(link, it, toDestination = true) }
        }
        if (link.peerRelays && link.pushed < MAX_PUSH_PER_LINK) {
            val candidates = db.bundles().forRelay(peerKey, now, (MAX_PUSH_PER_LINK - link.pushed).coerceAtMost(PUSH_BATCH))
            for (b in candidates) {
                if (link.peerHave?.mightContain(b.id.hexToBytes()) == true) continue
                offer(link, b, toDestination = false)
            }
        }
    }

    private suspend fun offer(link: Link, b: BundleEntity, toDestination: Boolean) {
        val frame = Wire.decode(b.bytes) ?: return
        val bundle = frame.bundle ?: return
        val give = if (toDestination) bundle.copies else bundle.copies / 2
        val keep = if (toDestination) bundle.copies else bundle.copies - give
        if (!toDestination && give < 1) return
        val outgoing = Bundle(bundle.h, bundle.hops, give, bundle.eph, bundle.ct, bundle.sig)
        if (!transport.send(link.endpointId, Wire.encode(Frame(t = FrameType.BUNDLE, bundle = outgoing)))) return
        link.sent++
        link.pushed++
        db.handoffs().insert(HandoffEntity(b.id, link.peerKey, System.currentTimeMillis(), toDestination))
        if (toDestination) {
            db.bundles().bumpForward(b.id)
        } else {
            val kept = Bundle(bundle.h, bundle.hops, keep, bundle.eph, bundle.ct, bundle.sig)
            db.bundles().afterHandoff(b.id, keep, Wire.encode(Frame(t = FrameType.BUNDLE, bundle = kept)))
        }
        if (b.origin == BundleOrigin.LOCAL) {
            db.messages().advanceState(b.id, if (toDestination) MessageState.SENT_TO_PEER else MessageState.RELAYED)
        }
        linksMutex.withLock { publishLinks() }
    }

    // ---- DTN: incoming ------------------------------------------------------

    private suspend fun onBundle(me: LocalIdentity, link: Link, bundle: Bundle) {
        val peerKey = link.peerKey
        val now = System.currentTimeMillis()
        if (!BundleCodec.isWellFormed(bundle, now)) {
            MeshLog.w("malformed bundle from ${MeshLog.short(peerKey)}"); return
        }
        val id = bundle.h.id.toHex()
        link.received++
        if (db.bundles().exists(id)) {
            sendHave(link, bundle.h.id); return
        }

        if (bundle.h.dst.contentEquals(me.nodeId)) {
            // Resolve the ratchet key here (suspending), then hand the codec a pure lookup.
            val chainKey = bundle.h.chain?.let { chains.opening(it, bundle.h.period) }
            val payload = BundleCodec.open(me, bundle) { _, _ -> chainKey }
            if (payload == null) {
                MeshLog.w("bundle ${MeshLog.short(id)} addressed to us failed to open"); return
            }
            storeBundle(bundle, BundleOrigin.RELAY, receivedFrom = peerKey)
            db.bundles().setState(id, BundleState.DELIVERED)
            sendHave(link, bundle.h.id)
            deliver(me, bundle, payload)
            return
        }

        // Not for us: carry it if allowed and within budget.
        val settings = settingsRepo.current()
        if (!settings.relayEnabled) return
        if (bundle.hops + 1 > bundle.h.maxHops) return
        val size = bundle.ct.size + 384
        val srcId = bundle.h.src.toHex()
        val trusted = db.contacts().trustedIds()
        val srcTrusted = srcId in trusted
        val perSourceCap = if (srcTrusted) TRUSTED_SOURCE_BUNDLES else UNTRUSTED_SOURCE_BUNDLES
        if (db.bundles().carriedCountFromSource(srcId) >= perSourceCap) {
            MeshLog.w("source budget hit for ${MeshLog.short(srcId)}"); return
        }
        if (!srcTrusted && db.bundles().carriedBytesFromUntrusted(trusted.ifEmpty { listOf("-") }) + size > settings.storageQuotaBytes / UNTRUSTED_POOL_DIVISOR) {
            MeshLog.w("untrusted pool full"); return
        }
        if (db.bundles().heldBytesFrom(peerKey) + size > settings.storageQuotaBytes / PER_PEER_QUOTA_DIVISOR) {
            MeshLog.w("per-peer quota hit for ${MeshLog.short(peerKey)}"); return
        }
        if (!makeRoom(size, settings.storageQuotaBytes)) return
        val carried = Bundle(bundle.h, bundle.hops + 1, bundle.copies, bundle.eph, bundle.ct, bundle.sig)
        storeBundle(carried, BundleOrigin.RELAY, receivedFrom = peerKey)
        sendHave(link, bundle.h.id)
        linksMutex.withLock { publishLinks() }
        // Let other connected peers have it right away.
        val others = linksMutex.withLock { linkMap.values.filter { it.ready && it !== link }.toList() }
        others.forEach { pushBundles(it) }
    }

    private suspend fun makeRoom(size: Int, quota: Long): Boolean {
        var held = db.bundles().heldBytes()
        if (held + size <= quota) return true
        for (old in db.bundles().evictionCandidates(50)) {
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
        val contact = if (existing == null) {
            ContactEntity(
                senderId, senderName, payload.senderSignPub, bundle.h.srcDh, verified = false, blocked = false,
                firstSeenAt = now, lastSeenAt = now, hue = hueOf(senderId), accepted = false, metVia = MetVia.RELAY,
            ).also { db.contacts().upsert(it) }
        } else {
            if (existing.blocked) return
            existing.copy(dhPub = bundle.h.srcDh, lastSeenAt = now).also { db.contacts().upsert(it) }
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
                _incoming.tryEmit(IncomingMessage(senderId, contact.name, id, contact.accepted))
                sendAck(me, contact, bundle)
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
    private suspend fun sendAck(me: LocalIdentity, sender: ContactEntity, original: Bundle) {
        val settings = settingsRepo.current()
        val ack = seal(me, sender, BundleKind.ACK, Payload(senderSignPub = me.signPub, senderName = me.name, ackOf = original.h.id), settings)
        storeBundle(ack, BundleOrigin.LOCAL, receivedFrom = null)
        pushToAllLinks()
    }

    private suspend fun onHave(link: Link, id: ByteArray) {
        val hex = id.toHex()
        val b = db.bundles().get(hex) ?: return
        val toDst = link.nodeId != null && b.dstId == link.nodeId
        db.handoffs().insert(HandoffEntity(hex, link.peerKey, System.currentTimeMillis(), toDst))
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
                anonymous = l.anonymous,
                peerRelays = l.peerRelays,
                connectedAt = l.connectedAt,
                bundlesSent = l.sent,
                bundlesReceived = l.received,
                peerCaps = l.hello?.caps ?: emptyList(),
                matchedContact = l.matched != null,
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

        private const val MAX_NAME_CHARS = 32
        private const val PUSH_BATCH = 40
        private const val MAX_PUSH_PER_LINK = 200
        private const val PER_PEER_QUOTA_DIVISOR = 4
        private const val UNTRUSTED_POOL_DIVISOR = 4
        private const val TRUSTED_SOURCE_BUNDLES = 200
        private const val UNTRUSTED_SOURCE_BUNDLES = 20
        private const val MAINTENANCE_INTERVAL_MS = 60_000L
        private const val POWER_TICK_MS = 5_000L
        private const val SETTLED_RETENTION_MS = 24L * 60 * 60 * 1000
        private const val ENCOUNTER_RETENTION_MS = 7L * 24 * 60 * 60 * 1000
        private const val HANDOFF_RETENTION_MS = 7L * 24 * 60 * 60 * 1000

        fun hueOf(nodeId: String): Float = (nodeId.take(4).toInt(16) % 360).toFloat()
    }
}
