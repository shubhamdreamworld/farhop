package app.farhop.mesh

import app.farhop.data.MeshSettings
import app.farhop.data.SettingsRepository
import app.farhop.data.db.BundleEntity
import app.farhop.data.db.BundleOrigin
import app.farhop.data.db.BundleState
import app.farhop.data.db.ChannelEntity
import app.farhop.data.db.SosEventEntity
import app.farhop.data.db.WaypointEntity
import app.farhop.data.db.ContactEntity
import app.farhop.data.db.EncounterEntity
import app.farhop.data.db.GroupDeliveryEntity
import app.farhop.data.db.GroupEntity
import app.farhop.data.db.GroupMemberEntity
import app.farhop.data.db.HandoffEntity
import app.farhop.data.db.MediaChunkEntity
import app.farhop.data.db.MediaEntity
import app.farhop.data.db.MediaState
import app.farhop.data.db.MeshDatabase
import app.farhop.data.db.MessageEntity
import app.farhop.media.MediaFiles
import app.farhop.media.PreparedMedia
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
import app.farhop.protocol.BundleMode
import app.farhop.protocol.ChannelCodec
import app.farhop.protocol.SosBody
import app.farhop.protocol.Waypoint
import app.farhop.protocol.Frame
import app.farhop.protocol.FrameType
import app.farhop.protocol.GroupCard
import app.farhop.protocol.HelloBody
import app.farhop.protocol.Media
import app.farhop.protocol.MediaChunk
import app.farhop.protocol.MediaMeta
import app.farhop.protocol.MemberCard
import app.farhop.protocol.Payload
import app.farhop.protocol.Presence
import app.farhop.protocol.Probe
import app.farhop.protocol.Sketch
import app.farhop.sos.SosPosition
import app.farhop.protocol.TripPack
import app.farhop.protocol.Fountain
import app.farhop.protocol.RelayHello
import app.farhop.protocol.Summary
import app.farhop.protocol.VoiceCodec
import app.farhop.protocol.VoiceFrame
import app.farhop.protocol.Wire
import app.farhop.security.Crypto
import app.farhop.security.SecretBox
import app.farhop.transport.Transport
import app.farhop.transport.TransportEvent
import app.farhop.util.MeshLog
import app.farhop.util.hexToBytes
import app.farhop.util.toBytesBE
import app.farhop.util.toHex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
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
    /** Consent is mutual: chat and voice are allowed. */
    val friend: Boolean = false,
)

/** A model-file offer ([BundleKind.MODEL_OFFER]) or its answer ([BundleKind.MODEL_ACCEPT]) from a mutual friend. */
data class ModelOfferEvent(val from: String, val fromName: String, val kind: Int, val offer: app.farhop.protocol.ModelOffer)

object IncomingKind {
    const val MESSAGE = 0
    const val REQUEST = 1
    const val ACCEPTED = 2
    const val GROUP_INVITE = 3
    const val GROUP_MESSAGE = 4
    const val CHANNEL_MESSAGE = 5
    const val WAYPOINT = 6
}

class IncomingMessage(
    val contactId: String,
    val contactName: String,
    val messageId: String?,
    val kind: Int,
    val groupId: String? = null,
    val groupName: String? = null,
)

/** One decrypted PTT frame. [data] is PCM or an Opus packet depending on [codec]. */
class IncomingVoice(val endpointId: String, val talk: Int, val seq: Long, val flags: Int, val codec: Int, val data: ByteArray)

/**
 * The heart of the app: owns links, recognises contacts privately, authenticates
 * peers, enforces mutual consent, stores bundles, forwards them (binary
 * spray-and-wait over store-carry-forward), delivers the ones addressed to us,
 * fans out group messages and status, moves voice frames and runs the battery
 * policy.
 *
 * Concurrency model: *everything* that touches link state runs on one
 * coroutine — transport events and UI-originated commands are merged into one
 * stream (see [commands]) — and every step is wrapped so a bad frame can never
 * kill the loop. Database work is suspend-based via Room.
 */
class MeshEngine(
    private val scope: CoroutineScope,
    private val identityStore: IdentityStore,
    private val transport: Transport,
    private val db: MeshDatabase,
    private val settingsRepo: SettingsRepository,
    private val storageCipher: SecretBox,
    /** Encrypted photo / clip storage. */
    val files: MediaFiles,
    /** What we announce in Hello.caps; PCM is always included. */
    /** Read at every Hello, so capabilities that change (on-device AI) are announced fresh. */
    private val localCaps: () -> List<String> = { listOf(VoiceCodec.CAP_PCM16) },
    /** Opt-in research log (Settings → Research mode); every call is a no-op while it is off. */
    private val research: app.farhop.research.ResearchLog? = null,
    /** Smart scanning (Settings → Battery); used only while the setting is on. */
    private val scanLearner: ScanLearner? = null,
    /** Persists [scanLearner]'s state every few windows. */
    private val saveScanLearner: (String) -> Unit = {},
    /**
     * Hands a mutual friend's AI job (with their node id) to this phone's model; the callback
     * sends the answer back. Null = this phone never helps.
     */
    private val aiServer: ((app.farhop.protocol.AiJob, String, suspend (app.farhop.protocol.AiJob) -> Unit) -> Unit)? = null,
) {
    private val chains = SessionChains(db.chains(), storageCipher)

    private class Link(
        val endpointId: String,
        val endpointName: String,
        val connectedAt: Long,
        /** Which engine session created it; a stale stop() must not clear a newer session's links. */
        val gen: Int,
    ) {
        /** Who the (not yet verified) Hello claims to be; becomes [nodeId] only after AUTH. */
        var pendingNodeId: String? = null
        /** Bundle ids handed to the radio on this link and not yet confirmed or acknowledged. */
        val offered = HashSet<String>()
        /** Fresh for every handshake attempt, so a re-probe never reuses a sealed-Hello nonce. */
        var myNonce: ByteArray = Crypto.randomBytes(32)
        var myEph: Crypto.DhKeyPair = Crypto.generateDh()
        var myHelloBytes: ByteArray? = null
        var theirProbe: Probe? = null
        var matched: ContactEntity? = null
        var pairKey: ByteArray? = null
        var helloSent = false
        var relayHelloSent = false
        /** The peer called us by our own card (they scanned it), so we answer even when hidden. */
        var introduced = false
        var hello: HelloBody? = null
        /** Capabilities the peer announced after its Hello (PING); replace [HelloBody.caps]. */
        var capsNow: List<String>? = null
        var theirHelloBytes: ByteArray? = null
        var authenticated = false
        var anonymous = false
        var nodeId: String? = null
        var friend = false
        var voiceKey: ByteArray? = null
        var talkBase: Int = 0
        var peerTalkBase: Int = 0
        var peerHave: Bloom? = null
        /** From the peer's sketch: the ids we hold that it lacks. Null = unknown, use the Bloom filter. */
        var peerLacks: MutableSet<String>? = null
        var summarySent = false
        var sent = 0
        var received = 0
        var pushed = 0
        var probesSeen = 0
        var lastProbeSentAt = 0L
        val lastSeqByTalk = LinkedHashMap<Int, Long>()

        /** Forget everything after the probes, so the Hello/AUTH exchange can run again. */
        fun clearHelloState() {
            myHelloBytes = null
            matched = null; pairKey = null; introduced = false
            helloSent = false; relayHelloSent = false; hello = null; theirHelloBytes = null; pendingNodeId = null
        }

        /** New nonce and ephemeral key: only when a new PROBE actually goes out, so the peer's view of us stays consistent. */
        fun rollMine() {
            myNonce = Crypto.randomBytes(32)
            myEph = Crypto.generateDh()
        }

        /** Identity used for handoff bookkeeping and quotas: node id, or a per-session token for anonymous links. */
        val peerKey: String get() = nodeId ?: "anon:$endpointId"
        val peerRelays: Boolean get() = hello?.relay ?: theirProbe?.relay ?: false
        val ready: Boolean get() = authenticated || anonymous
    }

    /** Who a bundle is sealed for. Contacts and group members both reduce to this. */
    private class Target(val nodeId: String, val signPub: ByteArray, val dhPub: ByteArray, val kemPub: ByteArray?)

    private val linkMap = HashMap<String, Link>()
    private val linksMutex = Mutex()
    private var generation = 0

    /** A payload handed to the radio whose fate (Sent / SendFailed) decides the handoff record. */
    private class PendingSend(val bundleId: String, val endpointId: String, val peerKey: String, val toDestination: Boolean, val local: Boolean, val copies: Int = 0, val hops: Int = 0)
    private val pendingSends = HashMap<Long, PendingSend>()

    /** UI-originated work that must not race the event loop runs through here. */
    private val commands = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    private val _links = MutableStateFlow<Map<String, LinkInfo>>(emptyMap())
    val links: StateFlow<Map<String, LinkInfo>> = _links

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val _incoming = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 64)
    val incoming: SharedFlow<IncomingMessage> = _incoming

    private val _voice = MutableSharedFlow<IncomingVoice>(extraBufferCapacity = 512)
    val voice: SharedFlow<IncomingVoice> = _voice

    /** Answers from friends' on-device AI: (their node id, the job with its result or error). */
    private val _aiResponses = MutableSharedFlow<Pair<String, app.farhop.protocol.AiJob>>(extraBufferCapacity = 32)
    val aiResponses: SharedFlow<Pair<String, app.farhop.protocol.AiJob>> = _aiResponses

    /** Model-file offers and acceptances from mutual friends: (their node id, their name, kind, offer). */
    private val _modelOffers = MutableSharedFlow<ModelOfferEvent>(extraBufferCapacity = 8)
    val modelOffers: SharedFlow<ModelOfferEvent> = _modelOffers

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
    // Research mode bookkeeping.
    @Volatile private var batteryKnown = false
    private var lastLoggedSchedule: PowerPolicy.Schedule? = null
    private var lastLoggedTier: PowerPolicy.Tier? = null
    // Smart scanning bookkeeping.
    private var restBeforeScanMs: Long? = null
    private var learnerUpdates = 0
    /** The last duty-cycle rest, for research logging of both policies. */
    private var lastRestMs: Long? = null

    private var eventJob: Job? = null
    private var maintenanceJob: Job? = null
    private var powerJob: Job? = null
    private var settingsJob: Job? = null

    // ---- lifecycle ----------------------------------------------------------

    fun start() {
        val me = identityStore.current ?: return
        if (_running.value) return
        _running.value = true
        generation++
        eventJob = scope.launch {
            // One stream, one coroutine: transport events and commands never interleave mid-step,
            // and a failure in one step is logged, not fatal.
            merge(
                transport.events.map<TransportEvent, suspend () -> Unit> { ev -> { handle(ev) } },
                commands.receiveAsFlow(),
            ).collect { step ->
                try { step() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { MeshLog.w("engine step failed", e) }
            }
        }
        maintenanceJob = scope.launch { maintenanceLoop() }
        powerJob = scope.launch { powerLoop() }
        settingsJob = scope.launch {
            settingsRepo.settings.map { it.discoverable }.distinctUntilChanged().drop(1).collect { reprobe() }
        }
        lastNameEpoch = Presence.epoch()
        transport.start(randomName())
        research?.self(me.nodeIdHex)
        MeshLog.d("engine started as ${MeshLog.short(me.nodeIdHex)}")
    }

    fun stop() {
        transport.stop()
        eventJob?.cancel(); eventJob = null
        maintenanceJob?.cancel(); maintenanceJob = null
        powerJob?.cancel(); powerJob = null
        settingsJob?.cancel(); settingsJob = null
        val stopped = generation
        scope.launch {
            linksMutex.withLock {
                // Only this session's links: a start() that already ran must keep its own.
                val mine = linkMap.values.filter { it.gen == stopped }
                mine.forEach { recordEncounter(it); linkMap.remove(it.endpointId) }
                publishLinks()
            }
            pendingSends.clear()
        }
        _running.value = false
    }

    /** Runs [block] on the engine loop. Used for everything the UI asks that touches links. */
    private fun post(block: suspend () -> Unit) { commands.trySend(block) }

    /** Called by the service whenever battery, screen or foreground state changes. */
    fun updatePower(update: (PowerPolicy.Inputs) -> PowerPolicy.Inputs) {
        val before = powerInputs.value
        powerInputs.update(update)
        val now = powerInputs.value
        // The inputs start with a placeholder battery level; research samples wait for a real reading.
        if (now.batteryPercent != before.batteryPercent || now.charging != before.charging) batteryKnown = true
        if (batteryKnown) research?.power(now.batteryPercent, now.charging, now.screenOn, now.foreground)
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
                db.media().purgeOrphans(now - ORPHAN_CHUNK_RETENTION_MS)
                db.waypoints().purge(now - WAYPOINT_RETENTION_MS)
                db.sos().purge(now - SOS_RETENTION_MS)
                db.messages().expireChannelMessages(now)
                for (id in db.channels().expiredIds(now)) { db.messages().deleteChannelMessages(id); db.channels().delete(id); channelKeys.remove(id) }
                for (id in db.media().stalePending(now - SETTLED_RETENTION_MS)) {
                    db.media().deleteChunks(id); db.media().delete(id); files.delete(id)
                }
            }.onFailure { MeshLog.w("maintenance failed", it) }
            delay(MAINTENANCE_INTERVAL_MS)
        }
    }

    private suspend fun powerLoop() {
        while (scope.isActive) {
            // A Nearby or DataStore hiccup must not end the duty cycle for good.
            try { powerTick() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { MeshLog.w("power tick failed", e); delay(POWER_TICK_MS) }
        }
    }

    private suspend fun powerTick() {
        run {
            val settings = settingsRepo.current()
            val inputs = powerInputs.value.copy(now = System.currentTimeMillis(), mode = settings.powerMode)
            val tier = PowerPolicy.tier(inputs)
            // Smart scanning (beta): in BACKGROUND / SAVER a learned rest period replaces the fixed one.
            val learner = scanLearner?.takeIf { settings.smartScan && it.handles(tier) }
            val choice = learner?.choose(tier, inputs.now)
            if (choice == null) restBeforeScanMs = null // the last rest was not a learned one: no evidence from the next scan
            val sched = choice?.schedule ?: PowerPolicy.schedule(tier, emptyCycles)
            // Research: each duty-cycle window, and continuous / advertise-only only when they start.
            if (research != null && (!sched.continuous && !sched.advertiseOnly || sched != lastLoggedSchedule || tier != lastLoggedTier)) {
                research.scanWindow(tier.name, sched.onMs, sched.offMs, sched.continuous, sched.advertiseOnly, emptyCycles, learnedArm = choice?.arm)
                lastLoggedSchedule = sched; lastLoggedTier = tier
            }
            _powerTier.value = tier
            _schedule.value = sched
            transport.setLowPower(tier != PowerPolicy.Tier.ACTIVE)
            rotateNameIfNewEpoch()
            when {
                sched.advertiseOnly -> { transport.setDiscovery(false); lastRestMs = null; delay(POWER_TICK_MS) }
                sched.continuous -> { transport.setDiscovery(true); lastRestMs = null; delay(POWER_TICK_MS) }
                else -> {
                    foundSinceWindowStart = 0
                    transport.setDiscovery(true)
                    delay(PowerPolicy.jitter(sched.onMs, Math.random()))
                    val anyLinks = linksMutex.withLock { linkMap.values.any { it.ready } }
                    val found = foundSinceWindowStart > 0
                    research?.scanResult(found, lastRestMs?.plus(sched.onMs), learned = choice != null)
                    emptyCycles = if (found || anyLinks) 0 else emptyCycles + 1
                    transport.setDiscovery(false)
                    if (learner != null && choice != null) {
                        // Evidence: phones had the previous rest plus this scan to show up.
                        restBeforeScanMs?.let { learner.observe(tier, choice.slot, it + sched.onMs, found) }
                        if (++learnerUpdates % LEARNER_SAVE_EVERY == 0) saveScanLearner(learner.save())
                    }
                    val planned = choice?.schedule?.offMs ?: PowerPolicy.schedule(tier, emptyCycles).offMs
                    val off = PowerPolicy.jitter(planned, Math.random())
                    val restStart = System.currentTimeMillis()
                    val end = restStart + off
                    while (System.currentTimeMillis() < end && scope.isActive) {
                        delay(POWER_TICK_MS.coerceAtMost(end - System.currentTimeMillis()).coerceAtLeast(50))
                        if (PowerPolicy.tier(powerInputs.value.copy(now = System.currentTimeMillis(), mode = inputs.mode)) == PowerPolicy.Tier.ACTIVE) break
                    }
                    // What actually elapsed (a rest cut short by the user opening the app counts as what it was).
                    restBeforeScanMs = if (choice != null) System.currentTimeMillis() - restStart else null
                    lastRestMs = System.currentTimeMillis() - restStart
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
            is TransportEvent.Found -> { foundSinceWindowStart++; emptyCycles = 0; research?.found() }
            is TransportEvent.Connected -> onConnected(me, event)
            is TransportEvent.Disconnected -> onDisconnected(event.endpointId)
            is TransportEvent.Data -> onData(me, event)
            is TransportEvent.Error -> _errors.tryEmit(event.message)
            is TransportEvent.Sent -> onSent(event.payloadId)
            is TransportEvent.SendFailed -> onSendFailed(event.payloadId)
            is TransportEvent.Lost, is TransportEvent.ConnectFailed -> Unit
        }
    }

    private suspend fun onConnected(me: LocalIdentity, e: TransportEvent.Connected) {
        val link = Link(e.endpointId, e.name, System.currentTimeMillis(), gen = generation)
        research?.linkUp(e.endpointId)
        linksMutex.withLock {
            linkMap[e.endpointId] = link
            publishLinks()
        }
        sendProbe(me, link)
        handshakeWatchdog(link)
    }

    /**
     * Presence tags only for people *we* chose (consentMine): someone who merely
     * sent us a request must not be able to follow this phone around.
     */
    private suspend fun sendProbe(me: LocalIdentity, link: Link) {
        val settings = settingsRepo.current()
        val epoch = Presence.epoch()
        val tags = ArrayList<ByteArray>()
        val announced = db.contacts().allUnblocked().filter { it.consentMine }.sortedByDescending { it.lastSeenAt }.take(Presence.MAX_ANNOUNCED_CONTACTS)
        for (c in announced) {
            val k = Presence.pairKey(me.dhPriv, c.dhPub) ?: continue
            tags += Presence.announceTags(k, epoch, Presence.role(me.signPub, c.signPub), link.myNonce)
            // Still waiting for their answer: they may not hold my keys yet, so also call them by their own card.
            if (!c.consentTheirs) tags += Presence.announceIntroTags(Presence.introKey(c.dhPub), epoch, link.myNonce)
        }
        val probe = Probe(
            epoch = epoch,
            nonce = link.myNonce,
            tags = Probe.joinTags(Presence.pad(tags.take(Presence.MAX_TAGS - Presence.TAG_BUCKET))),
            open = settings.discoverable,
            relay = settings.relayEnabled,
        )
        link.lastProbeSentAt = System.currentTimeMillis()
        send(link, Frame(t = FrameType.PROBE, probe = probe))
    }

    /** Re-runs the handshake on every link that is not yet identified (on the engine loop). */
    fun reprobe() = post {
        val me = identityStore.current ?: return@post
        val targets = linksMutex.withLock { linkMap.values.filter { !it.authenticated }.toList() }
        for (l in targets) {
            // Keep the peer's probe: it may not send another one, and its nonce is still what it will use.
            l.clearHelloState()
            l.rollMine()
            sendProbe(me, l)
            if (!l.anonymous) graceDisconnect(l)
        }
    }

    private suspend fun onDisconnected(endpointId: String) {
        val gone = linksMutex.withLock {
            linkMap.remove(endpointId)?.also { recordEncounter(it) }.also { publishLinks() }
        }
        gone?.let { research?.linkDown(it.endpointId, it.nodeId, System.currentTimeMillis() - it.connectedAt, it.sent, it.received, it.authenticated) }
        // Whatever was still on the radio for that link is unconfirmed: it will be offered again.
        pendingSends.values.removeAll { it.endpointId == endpointId }
        // So is what the radio delivered but the peer never acknowledged: next link, it goes again.
        gone?.nodeId?.let { id ->
            val n = db.handoffs().forgetUnconfirmed(id, gone.connectedAt)
            if (n > 0) MeshLog.d("$n unacknowledged bundle(s) for ${MeshLog.short(id)} will be offered again")
        }
    }

    /**
     * A handshake that never finishes leaves a half-open link: the peer may believe it is
     * authenticated and send into a pipe this side ignores. Drop it so both sides start over.
     */
    private fun handshakeWatchdog(link: Link) {
        scope.launch {
            delay(HANDSHAKE_TIMEOUT_MS)
            post {
                val still = linksMutex.withLock { linkMap[link.endpointId] === link }
                if (still && !link.ready) {
                    MeshLog.w("handshake on ${MeshLog.short(link.endpointId)} never finished; relinking")
                    transport.disconnect(link.endpointId)
                }
            }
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
            FrameType.VOICE -> if (link.authenticated && link.friend) frame.voice?.let { onVoice(link, it) }
            FrameType.PING -> if (link.authenticated) frame.caps?.let { onCaps(link, it) }
        }
    }

    // ---- link setup: probe → hello/auth or relay-only ----------------------

    private suspend fun onProbe(me: LocalIdentity, link: Link, probe: Probe) {
        if (++link.probesSeen > MAX_PROBES_PER_LINK) { transport.disconnect(link.endpointId); return }
        if (link.theirProbe != null) {
            if (link.authenticated) {
                // We finished, they started over: our last AUTH never reached them, so they discard
                // everything we send. Relink rather than talk into a half-open pipe.
                MeshLog.w("peer restarted a finished handshake on ${MeshLog.short(link.endpointId)}; relinking")
                transport.disconnect(link.endpointId)
                return
            }
            // The peer started over. Our nonce only changes if we answer with a new PROBE; otherwise it
            // keeps the one the peer already has, so its Hello still lines up with ours.
            link.clearHelloState()
            if (System.currentTimeMillis() - link.lastProbeSentAt > REPROBE_REPLY_GAP_MS) { link.rollMine(); sendProbe(me, link) }
        }
        if (probe.nonce.size != 32 || probe.tags.size % Presence.TAG_BYTES != 0 || probe.tags.size > Presence.MAX_TAGS * Presence.TAG_BYTES) {
            transport.disconnect(link.endpointId); return
        }
        if (kotlin.math.abs(probe.epoch - Presence.epoch()) > 2) {
            MeshLog.w("probe epoch skew too large"); transport.disconnect(link.endpointId); return
        }
        link.theirProbe = probe
        val settings = settingsRepo.current()

        val theirs = HashSet<Long>()
        probe.tagList().forEach { theirs += Presence.key(it) }
        var match: ContactEntity? = null
        var pairKey: ByteArray? = null
        val epoch = Presence.epoch()
        for (c in db.contacts().allUnblocked()) {
            val k = Presence.pairKey(me.dhPriv, c.dhPub) ?: continue
            val theirRole = Presence.role(c.signPub, me.signPub)
            if (Presence.acceptTags(k, epoch, theirRole, probe.nonce).any { Presence.key(it) in theirs }) { match = c; pairKey = k; break }
        }

        // Someone holding my card (they scanned it) is calling me by it.
        val introduced = match == null && Presence.acceptIntroTags(Presence.introKey(me.dhPub), epoch, probe.nonce).any { Presence.key(it) in theirs }

        when {
            match != null && pairKey != null -> {
                link.matched = match
                link.pairKey = pairKey
                sendSealedHello(me, link, match, pairKey, settings)
            }
            settings.discoverable && probe.open -> sendClearHello(me, link, settings)
            introduced -> { link.introduced = true; sendClearHello(me, link, settings) }
            else -> {
                // Not a stranger we want to meet — but the peer may still recognise *us* and send a
                // Hello we can open. Keep the link briefly; relay in the meantime if both allow it.
                if (settings.relayEnabled && probe.relay) sendRelayHello(link)
                graceDisconnect(link)
            }
        }
    }

    /** Drops a link that has neither identified nor become a relay link within the grace period. */
    private fun graceDisconnect(link: Link) {
        scope.launch {
            delay(HANDSHAKE_GRACE_MS)
            post {
                val still = linksMutex.withLock { linkMap[link.endpointId] === link }
                if (still && !link.ready && link.hello == null) transport.disconnect(link.endpointId)
            }
        }
    }

    /**
     * Opens a sealed Hello. Normally the probe already told us who this is;
     * if not (we had not announced for them, but they had for us), every
     * unblocked contact's pair key is tried — one AEAD open each, cheap.
     */
    private suspend fun openSealedHello(me: LocalIdentity, link: Link, enc: ByteArray, theirNonce: ByteArray): ByteArray? {
        fun tryWith(c: ContactEntity, pairKey: ByteArray): ByteArray? {
            val key = Presence.helloKey(pairKey, link.myNonce, theirNonce)
            val nonce = Crypto.counterNonce(LinkAuth.helloStream(c.signPub, me.signPub), 0)
            return Crypto.open(key, nonce, theirNonce + link.myNonce, enc)
        }
        link.matched?.let { c -> link.pairKey?.let { k -> tryWith(c, k)?.let { return it } } }
        for (c in db.contacts().allUnblocked()) {
            if (c.nodeId == link.matched?.nodeId) continue
            val k = Presence.pairKey(me.dhPriv, c.dhPub) ?: continue
            tryWith(c, k)?.let { link.matched = c; link.pairKey = k; return it }
        }
        return null
    }

    private fun helloBody(me: LocalIdentity, link: Link, settings: MeshSettings, withStatus: Boolean) = HelloBody(
        signPub = me.signPub,
        dhPub = me.dhPub,
        kemPub = me.kemPub,
        ephPub = link.myEph.pub,
        name = me.name.take(MAX_NAME_CHARS),
        relay = settings.relayEnabled,
        caps = announcedCaps(),
        status = if (withStatus) settings.statusText.take(SettingsRepository.MAX_STATUS_CHARS) else "",
    )

    private fun sendSealedHello(me: LocalIdentity, link: Link, contact: ContactEntity, pairKey: ByteArray, settings: MeshSettings) =
        sendSealedHello(me, link, contact.signPub, pairKey, withStatus = contact.mutual, settings)

    /** Sealed under [pairKey]: only the holder of the matching private key can read who we are. */
    private fun sendSealedHello(me: LocalIdentity, link: Link, peerSignPub: ByteArray, pairKey: ByteArray, withStatus: Boolean, settings: MeshSettings) {
        if (link.helloSent) return
        val theirNonce = link.theirProbe?.nonce ?: return
        val key = Presence.helloKey(pairKey, link.myNonce, theirNonce)
        val nonce = Crypto.counterNonce(LinkAuth.helloStream(me.signPub, peerSignPub), 0)
        // Status only for friends; a mere matched contact gets the keys and name.
        val bytes = Wire.encodeHello(helloBody(me, link, settings, withStatus = withStatus))
        link.myHelloBytes = bytes
        val ct = Crypto.seal(key, nonce, link.myNonce + theirNonce, bytes)
        link.helloSent = true
        send(link, Frame(t = FrameType.HELLO, helloEnc = ct))
    }

    private fun sendClearHello(me: LocalIdentity, link: Link, settings: MeshSettings) {
        if (link.helloSent) return
        val body = helloBody(me, link, settings, withStatus = false)
        link.myHelloBytes = Wire.encodeHello(body)
        link.helloSent = true
        send(link, Frame(t = FrameType.HELLO, hello = body))
    }

    private fun sendRelayHello(link: Link) {
        if (link.relayHelloSent) return
        link.relayHelloSent = true
        send(link, Frame(t = FrameType.RELAY_HELLO, relayHello = RelayHello(Crypto.randomBytes(8))))
    }

    private suspend fun onHelloFrame(me: LocalIdentity, link: Link, frame: Frame) {
        if (link.hello != null) return
        val theirNonce = link.theirProbe?.nonce ?: return
        val settings = settingsRepo.current()
        val bodyBytes: ByteArray = when {
            frame.helloEnc != null -> openSealedHello(me, link, frame.helloEnc, theirNonce) ?: run {
                MeshLog.w("sealed hello from nobody we know"); if (!link.ready) graceDisconnect(link); return
            }
            frame.hello != null -> {
                // Hidden phones still answer people who already know them: a contact, or someone
                // who scanned our card. Only true strangers are turned away.
                val known = link.introduced || db.contacts().get(NodeId.of(frame.hello.signPub).toHex())?.let { !it.blocked } == true
                if (!settings.discoverable && !known) {
                    if (settings.relayEnabled && link.theirProbe?.relay == true) sendRelayHello(link) else transport.disconnect(link.endpointId)
                    return
                }
                Wire.encodeHello(frame.hello)
            }
            else -> return
        }
        val body = Wire.decodeHello(bodyBytes) ?: return
        if (frame.helloEnc != null && !body.signPub.contentEquals(link.matched!!.signPub)) {
            MeshLog.w("sealed hello identity mismatch"); transport.disconnect(link.endpointId); return
        }
        if (body.signPub.size != Crypto.KEY_BYTES || body.ephPub.size != Crypto.KEY_BYTES || body.kemPub.size != Crypto.Kem.PUB_BYTES ||
            !Crypto.isUsableX25519(body.dhPub) || !Crypto.isUsableX25519(body.ephPub)
        ) {
            transport.disconnect(link.endpointId); return
        }
        if (body.signPub.contentEquals(me.signPub)) {
            transport.disconnect(link.endpointId); return // cloned identity
        }
        val nodeId = NodeId.of(body.signPub).toHex()
        db.contacts().get(nodeId)?.let { if (it.blocked) { transport.disconnect(link.endpointId); return } }
        link.hello = body
        link.theirHelloBytes = bodyBytes
        link.pendingNodeId = nodeId // trusted only once AUTH verifies it
        if (!link.helloSent) {
            val matched = link.matched
            val pairKey = link.pairKey
            when {
                matched != null && pairKey != null -> sendSealedHello(me, link, matched, pairKey, settings) // they know us: answer in kind
                settings.discoverable -> sendClearHello(me, link, settings)
                else -> {
                    // Hidden, answering only because they claim to know us: seal the answer to the key they
                    // presented, so someone merely *quoting* a contact's public key learns nothing.
                    val k = Presence.pairKey(me.dhPriv, body.dhPub) ?: run { transport.disconnect(link.endpointId); return }
                    val known = db.contacts().get(nodeId)
                    sendSealedHello(me, link, body.signPub, k, withStatus = known?.mutual == true, settings)
                }
            }
        }
        val mine = link.myHelloBytes ?: return
        send(link, Frame(t = FrameType.AUTH, auth = Auth(LinkAuth.sign(me, link.myNonce, mine, theirNonce, body.signPub))))
    }

    private suspend fun onAuth(me: LocalIdentity, link: Link, auth: Auth) {
        val hello = link.hello ?: return
        val helloBytes = link.theirHelloBytes ?: return
        val theirNonce = link.theirProbe?.nonce ?: return
        if (link.authenticated) return
        if (!LinkAuth.verify(me, link.myNonce, theirNonce, hello, helloBytes, auth.sig)) {
            MeshLog.w("auth failed on ${MeshLog.short(link.endpointId)}")
            transport.disconnect(link.endpointId)
            return
        }
        val secrets = LinkAuth.secrets(me, link.myNonce, link.myEph.priv, theirNonce, hello) ?: run {
            transport.disconnect(link.endpointId); return
        }
        val contact = upsertContactFromHello(hello) ?: run {
            MeshLog.w("hello carries keys that contradict a verified contact; refusing link")
            transport.disconnect(link.endpointId); return
        }
        link.authenticated = true
        link.anonymous = false
        link.nodeId = contact.nodeId
        link.pendingNodeId = null
        link.voiceKey = secrets.voiceKey
        link.talkBase = LinkAuth.talkIdBase(me, hello.signPub)
        link.peerTalkBase = link.talkBase xor Int.MIN_VALUE
        link.friend = contact.mutual
        research?.linkAuth(link.endpointId, contact.nodeId, link.friend, System.currentTimeMillis() - link.connectedAt)
        chains.establish(contact.nodeId, secrets.root)
        linksMutex.withLock { publishLinks() }
        MeshLog.d("link ${MeshLog.short(link.endpointId)} authenticated as ${MeshLog.short(contact.nodeId)}")
        sendChainPing(me, contact)
        sendSummary(link)
        pushBundles(link)
    }

    /**
     * A chain is only sealed with once the other side has proven it holds
     * it. Right after a handshake each side sends a tiny bundle sealed with
     * the new chain; opening it is the proof, and the reply closes the loop.
     * A handshake that completed on one side only therefore never produces
     * unopenable mail: until confirmed, messages go without the chain.
     */
    private suspend fun sendChainPing(me: LocalIdentity, contact: ContactEntity) {
        val chain = chains.unconfirmedLatest(contact.nodeId) ?: return
        val settings = settingsRepo.current()
        val b = seal(me, contact.target(), BundleKind.CHAIN_PING, Payload(senderSignPub = me.signPub, senderName = me.name), settings, copies = 1, ttlMillis = CHAIN_PING_TTL_MS, maxHops = 0, chainOverride = chain) ?: return
        storeBundle(b, BundleOrigin.LOCAL, receivedFrom = null)
    }

    private suspend fun onRelayHello(link: Link) {
        if (link.authenticated) return
        val settings = settingsRepo.current()
        if (!settings.relayEnabled) { transport.disconnect(link.endpointId); return }
        if (link.anonymous) {
            if (!link.relayHelloSent) sendRelayHello(link)
            return
        }
        // Bundles may flow anonymously from now on; an identified handshake already under way
        // (their Hello arrived, our AUTH is out) keeps going and upgrades the link when it completes.
        link.anonymous = true
        research?.linkAnonymous(link.endpointId)
        sendRelayHello(link)
        linksMutex.withLock { publishLinks() }
        MeshLog.d("link ${MeshLog.short(link.endpointId)} is relay-only")
        sendSummary(link)
        pushBundles(link)
    }

    /**
     * Records what an authenticated Hello told us. A verified contact's keys are
     * never replaced: a different DH or KEM key under the same signing key is
     * treated as an attack (or a broken phone) and the link is refused.
     * Unverified contacts follow trust-on-first-use, with the change flagged.
     */
    private suspend fun upsertContactFromHello(hello: HelloBody): ContactEntity? {
        val nodeId = NodeId.of(hello.signPub).toHex()
        val now = System.currentTimeMillis()
        val existing = db.contacts().get(nodeId)
        val name = hello.name.trim().take(MAX_NAME_CHARS).ifEmpty { "Unnamed" }
        val kemHash = Crypto.sha256(hello.kemPub)
        val updated = if (existing == null) {
            ContactEntity(
                nodeId, name, hello.signPub, hello.dhPub, verified = false, blocked = false,
                firstSeenAt = now, lastSeenAt = now, hue = hueOf(nodeId),
                kemPub = hello.kemPub, kemHash = kemHash, metVia = MetVia.LINK,
            )
        } else {
            val dhChanged = !existing.dhPub.contentEquals(hello.dhPub)
            val kemChanged = existing.kemHash != null && !existing.kemHash.contentEquals(kemHash)
            if (existing.verified && (dhChanged || kemChanged)) return null
            existing.copy(
                dhPub = hello.dhPub,
                lastSeenAt = now,
                kemPub = if (kemChanged) existing.kemPub else hello.kemPub,
                kemHash = existing.kemHash ?: kemHash,
                keyChangedAt = if (dhChanged || kemChanged) now else existing.keyChangedAt,
                status = if (existing.mutual && hello.status.isNotBlank()) hello.status.take(SettingsRepository.MAX_STATUS_CHARS) else existing.status,
                statusAt = if (existing.mutual && hello.status.isNotBlank()) now else existing.statusAt,
            )
        }
        db.contacts().upsert(updated)
        return updated
    }

    // ---- summaries ----------------------------------------------------------

    private suspend fun sendSummary(link: Link) {
        if (link.summarySent) return
        link.summarySent = true
        val live = app.farhop.protocol.Reconcile.live(db.bundles().reconcileRows(), System.currentTimeMillis())
        val held = live.held.map { it.hexToBytes() }
        val delivered = live.delivered.map { it.hexToBytes() }
        // Bloom filters for old versions and as the fallback; the sketch gives the exact difference.
        val sketch = Sketch.of(held + delivered).toBytes()
        send(link, Frame(t = FrameType.SUMMARY, summary = Summary(Bloom.of(held).toWire(), Bloom.of(delivered).toWire(), held.size, sketch)))
    }

    /**
     * Subtracts the peer's sketch from ours: the ids only we hold are exactly
     * what to offer. Null when the difference is too large to decode (then
     * the Bloom path takes over) or the peer is on an older version.
     */
    private suspend fun exactOffers(s: Summary): HashSet<String>? {
        val theirs = Sketch.fromBytes(s.sketch) ?: return null
        val live = app.farhop.protocol.Reconcile.live(db.bundles().reconcileRows(), System.currentTimeMillis())
        val mine = Sketch.of(live.all.map { it.hexToBytes() })
        val diff = mine.subtract(theirs).decode() ?: run {
            MeshLog.d("sketch undecodable (${live.held.size} held + ${live.delivered.size} delivered here, ${s.held} held there); falling back to Bloom"); return null
        }
        return diff.onlyInThis.mapTo(HashSet()) { it.toHex() }
    }

    /**
     * The peer's "have" filter only prunes our offers. Its "delivered" filter may
     * retire bundles we carry for others — but only from a friend, and only when
     * the filter looks honest (a saturated filter would match everything).
     */
    private suspend fun onSummary(link: Link, s: Summary) {
        link.peerHave = Bloom.fromWire(s.have)
        // Concurrent: storeBundle adds to it while a push may be draining it. A bundle stored while
        // the sketch was being decoded lands in neither the snapshot nor the new set: add it back.
        // A few seconds of margin: a bundle is stamped just before it is written. Offering one the
        // peer already has costs a HAVE, nothing more.
        val snapshotAt = System.currentTimeMillis() - 5_000
        link.peerLacks = exactOffers(s)?.let { java.util.concurrent.ConcurrentHashMap.newKeySet<String>().apply { addAll(it) } }
        link.peerLacks?.addAll(db.bundles().heldIdsSince(snapshotAt))
        if (link.friend) {
            Bloom.fromWire(s.delivered)?.takeIf { it.fillRatio() <= MAX_BLOOM_FILL }?.let { done ->
                for (b in db.bundles().carried()) {
                    if (done.mightContain(b.id.hexToBytes())) db.bundles().setState(b.id, BundleState.DELIVERED)
                }
            }
        }
        pushBundles(link)
    }

    // ---- consent ------------------------------------------------------------

    /** "I want to be friends with [contactId]": records my consent and tells them (REQUEST or ACCEPT). */
    suspend fun consent(contactId: String): Boolean {
        val me = identityStore.current ?: return false
        val c = db.contacts().get(contactId) ?: return false
        if (c.blocked) return false
        db.contacts().setConsentMine(contactId)
        val settings = settingsRepo.current()
        val kind = if (c.consentTheirs) BundleKind.ACCEPT else BundleKind.REQUEST
        val bundle = seal(me, c.target(), kind, Payload(senderSignPub = me.signPub, senderName = me.name, status = settings.statusText.ifBlank { null }), settings, copies = CONTROL_COPIES, useChain = false) ?: return false
        storeBundle(bundle, BundleOrigin.LOCAL, receivedFrom = null)
        post { refreshFriendFlags(); pushToAllLinks() }
        reprobe()
        return true
    }

    /** Blocking drops any live link to them at once; unblocking lets them link again. */
    suspend fun setBlocked(contactId: String, blocked: Boolean) {
        db.contacts().setBlocked(contactId, blocked)
        post { if (blocked) dropLinksTo(contactId); refreshFriendFlags() }
    }

    /** Removes the contact and everything tied to them on this phone. */
    suspend fun removeContact(contactId: String) {
        post { dropLinksTo(contactId) }
        deleteConversationMedia(contactId)
        db.messages().deleteConversation(contactId)
        chains.forget(contactId)
        db.contacts().delete(contactId)
        post { refreshFriendFlags() }
    }

    private suspend fun dropLinksTo(contactId: String) {
        val eps = linksMutex.withLock { linkMap.values.filter { it.nodeId == contactId }.map { it.endpointId } }
        eps.forEach { transport.disconnect(it) }
        linksMutex.withLock {
            eps.forEach { linkMap.remove(it) }
            publishLinks()
        }
    }

    private suspend fun refreshFriendFlags() {
        linksMutex.withLock {
            for (l in linkMap.values) {
                if (!l.authenticated) continue
                val id = l.nodeId ?: continue
                l.friend = db.contacts().get(id)?.mutual == true
            }
            publishLinks()
        }
    }

    // ---- status -------------------------------------------------------------

    /** Saves my status line and sends it to every friend (small bundles, 2 copies, 24 h). */
    suspend fun setStatus(text: String) {
        val me = identityStore.current ?: return
        val clean = text.trim().take(SettingsRepository.MAX_STATUS_CHARS)
        settingsRepo.setStatusText(clean)
        val settings = settingsRepo.current()
        for (f in db.contacts().friends()) {
            val bundle = seal(me, f.target(), BundleKind.STATUS, Payload(senderSignPub = me.signPub, senderName = me.name, status = clean), settings, copies = CONTROL_COPIES, ttlMillis = STATUS_TTL_MS, useChain = false) ?: continue
            storeBundle(bundle, BundleOrigin.LOCAL, receivedFrom = null)
        }
        post { pushToAllLinks() }
    }

    // ---- DTN: outgoing ------------------------------------------------------

    /** Seals [text] for a friend, stores it and pushes it to every useful link. Non-friends: refused. */
    suspend fun sendText(contactId: String, text: String): String? {
        val me = identityStore.current ?: return null
        val contact = db.contacts().get(contactId) ?: return null
        if (!contact.mutual || contact.blocked) return null
        val body = Wire.clip(text.trim())
        if (body.isEmpty()) return null
        val settings = settingsRepo.current()
        val bundle = seal(me, contact.target(), BundleKind.TEXT, Payload(senderSignPub = me.signPub, senderName = me.name, text = body), settings) ?: return null
        val id = bundle.h.id.toHex()
        val now = System.currentTimeMillis()
        storeBundle(bundle, BundleOrigin.LOCAL, receivedFrom = null)
        db.messages().insert(
            MessageEntity(
                id = id, contactId = contactId, outgoing = true,
                bodyEnc = storageCipher.wrap(body.toByteArray()),
                createdAt = now, state = MessageState.QUEUED, kind = BundleKind.TEXT, expiresAt = bundle.h.expires,
            ),
        )
        post { pushToAllLinks() }
        return id
    }

    private fun ContactEntity.target() = Target(nodeId, signPub, dhPub, kemPub)

    private suspend fun GroupMemberEntity.target(): Target {
        val c = db.contacts().get(nodeId)
        val kem = c?.kemPub?.takeIf { kemHash == null || Crypto.sha256(it).contentEquals(kemHash) }
        return Target(nodeId, signPub, dhPub, kem)
    }

    /** Seals with every layer we can for this recipient; null if their DH key is unusable. */
    private suspend fun seal(
        me: LocalIdentity,
        to: Target,
        kind: Int,
        payload: Payload,
        settings: MeshSettings,
        copies: Int = settings.sprayCopies,
        ttlMillis: Long = settings.ttlMillis,
        maxHops: Int = settings.maxHops,
        /** Off for first-contact traffic (REQUEST/ACCEPT/STATUS): it must open even when one side forgot the chain. */
        useChain: Boolean = true,
        /** The chain ping seals with a not-yet-confirmed chain on purpose. */
        chainOverride: SessionChains.Sealing? = null,
    ): Bundle? {
        val chain = chainOverride ?: if (useChain) chains.sealing(to.nodeId) else null
        return BundleCodec.seal(
            sender = me,
            dstSignPub = to.signPub,
            dstDhPub = to.dhPub,
            kind = kind,
            payload = payload,
            ttlMillis = ttlMillis,
            maxHops = maxHops,
            copies = copies,
            extras = BundleCodec.Extras(chainId = chain?.chainId, chainKey = chain?.key, period = chain?.period ?: 0, kemPub = to.kemPub),
        )
    }

    /** How the next message to [contactId] would be protected, for the UI. */
    suspend fun protectionFor(contactId: String): Int {
        val c = db.contacts().get(contactId) ?: return 0
        var mode = BundleMode.STATIC
        if (chains.sealing(contactId) != null) mode = mode or BundleMode.RATCHET
        if (c.kemPub != null) mode = mode or BundleMode.PQ
        return mode
    }

    private suspend fun storeBundle(bundle: Bundle, origin: Int, receivedFrom: String?) {
        val bytes = Wire.encode(Frame(t = FrameType.BUNDLE, bundle = bundle))
        db.bundles().insert(
            BundleEntity(
                id = bundle.h.id.toHex(), srcId = bundle.h.src.toHex(), dstId = bundle.h.dst.toHex(),
                createdAt = bundle.h.created, expiresAt = bundle.h.expires, hops = bundle.hops, maxHops = bundle.h.maxHops,
                copies = bundle.copies, kind = bundle.h.kind, mode = bundle.h.mode, bytes = bytes, sizeBytes = bytes.size,
                state = BundleState.HELD, origin = origin, receivedFrom = receivedFrom, receivedAt = System.currentTimeMillis(),
                priority = BundleKind.priority(bundle.h.kind),
            ),
        )
        if (origin == BundleOrigin.LOCAL) research?.bundleCreated(
            bundle.h.id.toHex(), bundle.h.dst.toHex(), bundle.h.kind, bytes.size, bundle.copies, bundle.h.expires - bundle.h.created, bundle.h.maxHops,
        )
        // A peer's sketch only covers what we held when it arrived: anything stored since is new
        // to every open link. Without this a room message or a carried bundle written while two
        // phones stay linked would wait for the next reconnect. The relay query still skips the
        // peer it came from and anyone it was already given to.
        val id = bundle.h.id.toHex()
        linksMutex.withLock { linkMap.values.forEach { it.peerLacks?.add(id) } }
    }

    private suspend fun pushToAllLinks() {
        val targets = linksMutex.withLock { linkMap.values.filter { it.ready }.toList() }
        targets.forEach { pushBundles(it) }
    }

    /**
     * Direct delivery first (all copies), then spray to relaying peers: an
     * identified peer gets half the remaining copies; an anonymous peer gets
     * one copy and at most two anonymous peers ever get one, so reconnecting
     * strangers cannot drain a bundle's budget.
     */
    private suspend fun pushBundles(link: Link) {
        val now = System.currentTimeMillis()
        val peerKey = link.peerKey
        link.nodeId?.let { nodeId ->
            // Everything addressed to them, in batches (a video clip is a few hundred slices).
            while (true) {
                val inFlight = link.offered.toList()
                if (inFlight.size > MAX_IN_FLIGHT) break // wait for the radio to confirm some before queuing more
                val batch = if (inFlight.isEmpty()) db.bundles().forDestination(nodeId, now, PUSH_BATCH)
                else db.bundles().forDestinationExcluding(nodeId, now, inFlight, PUSH_BATCH)
                if (batch.isEmpty()) break
                var any = false
                for (b in batch) if (offer(link, b, toDestination = true)) any = true
                if (!any || batch.size < PUSH_BATCH) break
            }
        }
        if (link.peerRelays && link.pushed < MAX_PUSH_PER_LINK) {
            val budget = (MAX_PUSH_PER_LINK - link.pushed).coerceAtMost(PUSH_BATCH)
            val lacks = link.peerLacks
            val candidates = if (lacks != null) {
                // Exact: only what the sketch proved the peer does not have, in relay priority order.
                if (lacks.isEmpty()) emptyList() else lacks.take(MAX_SKETCH_QUERY).chunked(400).flatMap { db.bundles().forRelayIn(peerKey, now, it, budget) }.take(budget)
            } else db.bundles().forRelay(peerKey, now, budget)
            for (b in candidates) {
                if (b.id in link.offered) continue // already on the radio to this peer
                if (lacks == null && link.peerHave?.mightContain(b.id.hexToBytes()) == true) continue
                if (link.anonymous) {
                    val inFlight = pendingSends.values.count { it.bundleId == b.id && it.peerKey.startsWith("anon:") }
                    if (db.handoffs().anonymousCountFor(b.id) + inFlight >= MAX_ANON_HANDOFFS) continue
                }
                if (offer(link, b, toDestination = false)) lacks?.remove(b.id)
            }
        }
    }

    private suspend fun offer(link: Link, b: BundleEntity, toDestination: Boolean): Boolean {
        val frame = Wire.decode(b.bytes) ?: return false
        val bundle = frame.bundle ?: return false
        val give = when {
            toDestination -> bundle.copies
            link.anonymous -> 1
            else -> bundle.copies / 2
        }
        if (!toDestination && give < 1) return false
        val outgoing = Bundle(bundle.h, bundle.hops, give, bundle.eph, bundle.ct, bundle.sig)
        val payloadId = transport.send(link.endpointId, Wire.encode(Frame(t = FrameType.BUNDLE, bundle = outgoing)))
        if (payloadId == Transport.NOT_SENT) return false
        link.sent++
        link.pushed++
        if (toDestination) {
            // To the recipient itself: the handoff is recorded only once the radio confirms delivery
            // (or the peer says HAVE). A link that drops mid-burst must re-offer, not forget.
            link.offered += b.id
            pendingSends[payloadId] = PendingSend(b.id, link.endpointId, link.peerKey, toDestination = true, local = b.origin == BundleOrigin.LOCAL, copies = give, hops = bundle.hops)
            db.bundles().bumpForward(b.id)
        } else {
            // Spray copies too are only handed over once the radio confirms (see [onSent]). A copy
            // sent into a link that drops before delivery used to count as given and was never
            // offered to that peer again; for room messages (always sprayed) that meant loss.
            link.offered += b.id
            pendingSends[payloadId] = PendingSend(b.id, link.endpointId, link.peerKey, toDestination = false, local = b.origin == BundleOrigin.LOCAL, copies = give, hops = bundle.hops)
        }
        linksMutex.withLock { publishLinks() }
        return true
    }

    /** The radio delivered a payload: now the handoff is real (and a spray copy's split is final). */
    private suspend fun onSent(payloadId: Long) {
        val p = pendingSends.remove(payloadId) ?: return
        val link = linksMutex.withLock { linkMap[p.endpointId] }
        link?.offered?.remove(p.bundleId)
        db.handoffs().insert(HandoffEntity(p.bundleId, p.peerKey, System.currentTimeMillis(), p.toDestination))
        research?.handoff(p.bundleId, p.peerKey, p.toDestination, p.copies, p.hops, confirmed = true)
        if (p.toDestination) {
            if (p.local) advanceMessageFor(p.bundleId, MessageState.SENT_TO_PEER)
            return
        }
        // Spray: keep the other half of the copies (re-read: another link may have split it meanwhile).
        val held = db.bundles().get(p.bundleId) ?: return
        val bundle = Wire.decode(held.bytes)?.bundle ?: return
        val keep = (bundle.copies - p.copies).coerceAtLeast(1)
        val kept = Bundle(bundle.h, bundle.hops, keep, bundle.eph, bundle.ct, bundle.sig)
        db.bundles().afterHandoff(p.bundleId, keep, Wire.encode(Frame(t = FrameType.BUNDLE, bundle = kept)))
        if (p.local) advanceMessageFor(p.bundleId, MessageState.RELAYED)
    }

    /** The radio gave up on a payload: forget we offered it so the next push tries again. */
    private suspend fun onSendFailed(payloadId: Long) {
        val p = pendingSends.remove(payloadId) ?: return
        val link = linksMutex.withLock { linkMap[p.endpointId] }
        link?.offered?.remove(p.bundleId)
        MeshLog.w("payload for ${MeshLog.short(p.bundleId)} not delivered; will re-offer")
    }

    private suspend fun advanceMessageFor(bundleId: String, state: Int) {
        if (db.messages().get(bundleId) != null) {
            db.messages().advanceState(bundleId, state)
        } else {
            db.groups().delivery(bundleId)?.let { db.messages().advanceState(it.messageId, state) }
        }
    }

    // ---- DTN: incoming ------------------------------------------------------

    private suspend fun onBundle(me: LocalIdentity, link: Link, bundle: Bundle) {
        val peerKey = link.peerKey
        val now = System.currentTimeMillis()
        // Signature and source are checked before anything else — before dedup, before storage.
        if (!BundleCodec.verifyForRelay(bundle, now)) {
            MeshLog.w("bundle from ${MeshLog.short(peerKey)} failed relay verification"); return
        }
        val id = bundle.h.id.toHex()
        link.received++
        if (db.bundles().exists(id)) {
            research?.received(id, peerKey, bundle.hops, bundle.h.kind, bundle.ct.size, forMe = false, duplicate = true, carried = false)
            sendHave(link, bundle.h.id); return
        }

        if (bundle.h.dst.contentEquals(me.nodeId)) {
            research?.received(id, peerKey, bundle.hops, bundle.h.kind, bundle.ct.size, forMe = true, duplicate = false, carried = false)
            research?.delivered(id, bundle.h.src.toHex(), bundle.hops, bundle.h.created)
            val chainKey = bundle.h.chain?.let { chains.opening(it, bundle.h.period) }
            val payload = BundleCodec.open(me, bundle) { _, _ -> chainKey }
            if (payload == null) {
                MeshLog.w("bundle ${MeshLog.short(id)} addressed to us failed to open (chain ${bundle.h.chain?.toHex()?.let { MeshLog.short(it) } ?: "none"}, known=${chainKey != null})"); return
            }
            // The sender sealed with this chain, so it holds it: safe for us to seal with too.
            bundle.h.chain?.let { chains.confirm(it) }
            storeBundle(bundle, BundleOrigin.RELAY, receivedFrom = peerKey)
            db.bundles().setState(id, BundleState.DELIVERED)
            sendHave(link, bundle.h.id)
            deliver(me, bundle, payload)
            return
        }

        // A channel broadcast we can read is delivered *and* carried on: every member needs it.
        if (ChannelCodec.isChannel(bundle)) {
            val dstHex = bundle.h.dst.toHex()
            val key = channelKey(dstHex)
            if (key != null) {
                ChannelCodec.open(bundle, key)?.let { payload -> deliverChannel(me, bundle, payload, dstHex) }
            }
        }

        val settings = settingsRepo.current()
        // Research: arrivals this phone will not carry (relay off, hop limit, quotas) are still contacts that happened.
        val logNotCarried = { research?.received(id, peerKey, bundle.hops, bundle.h.kind, bundle.ct.size, forMe = false, duplicate = false, carried = false) }
        if (!settings.relayEnabled) { logNotCarried(); return }
        if (bundle.hops + 1 > bundle.h.maxHops) { logNotCarried(); return }
        val size = bundle.ct.size + 448
        val srcId = bundle.h.src.toHex()
        val trusted = db.contacts().trustedIds()
        val srcTrusted = srcId in trusted
        val perSourceCap = if (srcTrusted) TRUSTED_SOURCE_BUNDLES else UNTRUSTED_SOURCE_BUNDLES
        if (db.bundles().carriedCountFromSource(srcId) >= perSourceCap) {
            MeshLog.w("source budget hit for ${MeshLog.short(srcId)}"); return
        }
        val trustedOrPlaceholder = trusted.ifEmpty { listOf("-") }
        if (!srcTrusted && db.bundles().carriedBytesFromUntrusted(trustedOrPlaceholder) + size > settings.storageQuotaBytes / UNTRUSTED_POOL_DIVISOR) {
            MeshLog.w("untrusted pool full"); return
        }
        if (db.bundles().heldBytesFrom(peerKey) + size > settings.storageQuotaBytes / PER_PEER_QUOTA_DIVISOR) {
            MeshLog.w("per-peer quota hit for ${MeshLog.short(peerKey)}"); return
        }
        if (!makeRoom(size, settings.storageQuotaBytes, trustedOrPlaceholder)) return
        val carried = Bundle(bundle.h, bundle.hops + 1, bundle.copies, bundle.eph, bundle.ct, bundle.sig)
        storeBundle(carried, BundleOrigin.RELAY, receivedFrom = peerKey)
        research?.received(id, peerKey, bundle.hops, bundle.h.kind, bundle.ct.size, forMe = false, duplicate = false, carried = true)
        sendHave(link, bundle.h.id)
        linksMutex.withLock { publishLinks() }
        val others = linksMutex.withLock { linkMap.values.filter { it.ready && it !== link }.toList() }
        others.forEach { pushBundles(it) }
    }

    private suspend fun makeRoom(size: Int, quota: Long, trusted: List<String>): Boolean {
        var held = db.bundles().heldBytes()
        if (held + size <= quota) return true
        for (old in db.bundles().evictionCandidates(trusted, 50)) {
            db.bundles().delete(old.id)
            research?.dropped(old.id, "evicted")
            held -= old.sizeBytes
            if (held + size <= quota) return true
        }
        return false
    }

    /**
     * Everything addressed to us, after decryption and signature check. The
     * consent rule lives here: a non-friend can only ever get a REQUEST in.
     */
    private suspend fun deliver(me: LocalIdentity, bundle: Bundle, payload: Payload) {
        val senderId = bundle.h.src.toHex()
        val now = System.currentTimeMillis()
        val senderName = payload.senderName.trim().take(MAX_NAME_CHARS).ifEmpty { "Unnamed" }
        val existing = db.contacts().get(senderId)
        if (existing?.blocked == true) return
        if (!Crypto.isUsableX25519(bundle.h.srcDh)) return

        when (bundle.h.kind) {
            BundleKind.REQUEST -> {
                if (existing?.verified == true && !existing.dhPub.contentEquals(bundle.h.srcDh)) return
                val c = (existing ?: ContactEntity(
                    senderId, senderName, bundle.h.srcSign, bundle.h.srcDh, verified = false, blocked = false,
                    firstSeenAt = now, lastSeenAt = now, hue = hueOf(senderId), metVia = MetVia.RELAY,
                )).copy(
                    dhPub = bundle.h.srcDh, lastSeenAt = now, consentTheirs = true, archivedAt = null,
                    status = payload.status?.take(SettingsRepository.MAX_STATUS_CHARS) ?: existing?.status, statusAt = if (payload.status != null) now else existing?.statusAt ?: 0,
                )
                db.contacts().upsert(c)
                if (c.consentMine) {
                    val settings = settingsRepo.current()
                    seal(me, c.target(), BundleKind.ACCEPT, Payload(senderSignPub = me.signPub, senderName = me.name, status = settings.statusText.ifBlank { null }), settings, copies = CONTROL_COPIES, useChain = false)
                        ?.let { storeBundle(it, BundleOrigin.LOCAL, receivedFrom = null) }
                    refreshFriendFlags()
                    _incoming.tryEmit(IncomingMessage(senderId, c.name, null, IncomingKind.ACCEPTED))
                    pushToAllLinks()
                } else {
                    _incoming.tryEmit(IncomingMessage(senderId, c.name, null, IncomingKind.REQUEST))
                }
            }
            BundleKind.ACCEPT -> {
                val c = existing ?: return
                if (!c.consentMine) return // we never asked; an unsolicited "accept" means nothing
                db.contacts().upsert(c.copy(consentTheirs = true, lastSeenAt = now,
                    status = payload.status?.take(SettingsRepository.MAX_STATUS_CHARS) ?: c.status, statusAt = if (payload.status != null) now else c.statusAt))
                refreshFriendFlags()
                _incoming.tryEmit(IncomingMessage(senderId, c.name, null, IncomingKind.ACCEPTED))
            }
            BundleKind.STATUS -> {
                val c = existing ?: return
                if (!c.mutual) return
                db.contacts().setStatus(senderId, payload.status?.take(SettingsRepository.MAX_STATUS_CHARS), bundle.h.created.coerceAtMost(now))
            }
            BundleKind.TEXT -> {
                val c = existing ?: return
                if (!c.mutual) { MeshLog.w("text from non-friend ${MeshLog.short(senderId)} dropped"); return }
                val text = payload.text ?: return
                val id = bundle.h.id.toHex()
                db.contacts().touch(senderId, now)
                db.messages().insert(
                    MessageEntity(
                        id = id, contactId = senderId, outgoing = false,
                        bodyEnc = storageCipher.wrap(Wire.clip(text).toByteArray()),
                        createdAt = bundle.h.created.coerceAtMost(now), state = MessageState.RECEIVED, kind = BundleKind.TEXT, expiresAt = bundle.h.expires,
                    ),
                )
                _incoming.tryEmit(IncomingMessage(senderId, c.name, id, IncomingKind.MESSAGE))
                sendAck(me, c.target(), bundle)
            }
            BundleKind.AI_REQUEST -> {
                // Mutual friends only: a stranger can never put work on this phone's model.
                if (!aiAllowed(existing)) { MeshLog.w("AI job from non-friend ${MeshLog.short(senderId)} dropped"); return }
                val c = existing!!
                val job = payload.ai ?: return
                val server = aiServer.takeIf { settingsRepo.current().aiHelp }
                when {
                    !job.isServable() -> sendAi(c.nodeId, BundleKind.AI_RESPONSE, app.farhop.protocol.AiJob.answer(job, error = "not a job this phone does"))
                    server == null -> sendAi(c.nodeId, BundleKind.AI_RESPONSE, app.farhop.protocol.AiJob.answer(job, error = app.farhop.ai.MeshAi.ERR_NOT_SHARING))
                    else -> server(job, c.nodeId) { answer -> sendAi(c.nodeId, BundleKind.AI_RESPONSE, answer) }
                }
            }
            BundleKind.AI_RESPONSE -> {
                if (!aiAllowed(existing)) return
                payload.ai?.let { _aiResponses.tryEmit(senderId to it) }
            }
            BundleKind.MODEL_OFFER, BundleKind.MODEL_ACCEPT -> {
                // Mutual friends only, like AI jobs: nobody else can start a copy link with this phone.
                if (!aiAllowed(existing)) { MeshLog.w("model offer from non-friend ${MeshLog.short(senderId)} dropped"); return }
                payload.model?.let { _modelOffers.tryEmit(ModelOfferEvent(senderId, existing!!.name, bundle.h.kind, it)) }
            }
            BundleKind.ACK -> {
                // Only the bundle's destination can mark it delivered.
                val acked = payload.ackOf?.toHex() ?: return
                val own = db.messages().get(acked)
                // Any acknowledged bundle we sealed with a chain proves the recipient holds that chain.
                db.bundles().get(acked)?.let { e -> Wire.decode(e.bytes)?.bundle?.h?.chain?.let { chains.confirm(it) } }
                if (own != null) {
                    if (own.contactId != senderId || !own.outgoing) return
                    research?.acked(acked, payload.hops, db.bundles().get(acked)?.createdAt)
                    db.bundles().setState(acked, BundleState.DELIVERED)
                    db.messages().setDelivered(acked, MessageState.DELIVERED, now)
                    payload.hops?.let { if (it in 0..BundleCodec.MAX_HOPS_CAP) db.messages().setDeliveredHops(acked, it) }
                } else {
                    val d = db.groups().delivery(acked) ?: return
                    if (d.memberId != senderId) return
                    research?.acked(acked, payload.hops, db.bundles().get(acked)?.createdAt)
                    db.bundles().setState(acked, BundleState.DELIVERED)
                    if (db.groups().markDelivered(acked) > 0) {
                        db.messages().bumpDelivered(d.messageId)
                        if (db.groups().deliveredCount(d.messageId) >= db.groups().deliveryTargets(d.messageId)) {
                            db.messages().setDelivered(d.messageId, MessageState.DELIVERED, now)
                        }
                    }
                }
            }
            BundleKind.GROUP_INVITE -> {
                val c = existing ?: return
                if (!c.mutual) return
                val card = payload.group ?: return
                onGroupInvite(me, c, card, now)
            }
            BundleKind.GROUP_TEXT -> {
                val gid = payload.groupId?.toHex() ?: return
                val g = db.groups().get(gid) ?: return
                if (!g.joined || !db.groups().isMember(gid, senderId)) return
                val text = payload.text ?: return
                val id = bundle.h.id.toHex()
                db.messages().insert(
                    MessageEntity(
                        id = id, contactId = senderId, outgoing = false,
                        bodyEnc = storageCipher.wrap(Wire.clip(text).toByteArray()),
                        createdAt = bundle.h.created.coerceAtMost(now), state = MessageState.RECEIVED, kind = BundleKind.GROUP_TEXT,
                        expiresAt = bundle.h.expires, groupId = gid,
                    ),
                )
                db.groups().touch(gid, now)
                _incoming.tryEmit(IncomingMessage(senderId, senderName, id, IncomingKind.GROUP_MESSAGE, gid, g.name))
                sendAck(me, Target(senderId, bundle.h.srcSign, bundle.h.srcDh, existing?.kemPub), bundle)
            }
            BundleKind.GROUP_LEAVE -> {
                val gid = payload.groupId?.toHex() ?: return
                db.groups().removeMember(gid, senderId)
            }
            BundleKind.MEDIA_META -> {
                val c = existing ?: return
                if (!c.mutual) return
                val meta = payload.media ?: return
                if (!Media.isSane(meta)) { MeshLog.w("insane media meta from ${MeshLog.short(senderId)}"); return }
                val mediaId = meta.id.toHex()
                if (db.media().get(mediaId) != null) return
                val id = bundle.h.id.toHex()
                db.contacts().touch(senderId, now)
                db.messages().insert(
                    MessageEntity(
                        id = id, contactId = senderId, outgoing = false,
                        bodyEnc = storageCipher.wrap(mediaLabel(meta.mime).toByteArray()),
                        createdAt = bundle.h.created.coerceAtMost(now), state = MessageState.RECEIVED, kind = BundleKind.MEDIA_META,
                        expiresAt = bundle.h.expires, mediaId = mediaId,
                    ),
                )
                db.media().upsert(
                    MediaEntity(
                        id = mediaId, messageId = id, contactId = senderId, outgoing = false, mime = meta.mime,
                        width = meta.width, height = meta.height, durationMs = meta.durationMs, totalBytes = meta.totalBytes,
                        chunkBytes = meta.chunkBytes, chunks = meta.chunks, sha256 = meta.sha256,
                        thumbEnc = meta.thumb?.takeIf { it.isNotEmpty() }?.let { storageCipher.wrap(it) },
                        direct = meta.direct, state = MediaState.PENDING, createdAt = now,
                    ),
                )
                db.media().refreshReceived(mediaId)
                _incoming.tryEmit(IncomingMessage(senderId, c.name, id, IncomingKind.MESSAGE))
                tryAssemble(me, c, mediaId)
            }
            BundleKind.MEDIA_CHUNK -> {
                val c = existing ?: return
                if (!c.mutual) return
                val chunk = payload.chunk ?: return
                if (chunk.id.size != 16 || chunk.index < 0 || chunk.index >= Media.MAX_CHUNKS * 2 || chunk.data.isEmpty() || chunk.data.size > Media.CHUNK_BYTES) return
                val mediaId = chunk.id.toHex()
                val media = db.media().get(mediaId)
                if (media != null) {
                    if (media.state == MediaState.COMPLETE || media.outgoing || media.contactId != senderId) return
                    val repair = chunk.seed != null
                    if (repair) {
                        // A repair symbol is always a full-size combination; its index only has to be unique.
                        if (chunk.index < media.chunks || chunk.index >= media.chunks + Fountain.repairCount(media.chunks) * 2 + 2 || chunk.data.size != media.chunkBytes) return
                    } else if (chunk.index >= media.chunks || chunk.data.size != Media.sliceSize(chunk.index, media.totalBytes, media.chunkBytes)) return
                } else if (db.media().orphanCountFrom(senderId) >= MAX_ORPHAN_CHUNKS_PER_CONTACT) {
                    return
                }
                db.media().insertChunk(MediaChunkEntity(mediaId, chunk.index, senderId, chunk.data, now, chunk.seed))
                if (media != null) {
                    db.media().refreshReceived(mediaId)
                    tryAssemble(me, c, mediaId)
                }
            }
            BundleKind.CHAIN_PING -> {
                // Opening it already confirmed their chain (see onBundle). Answer once so they confirm ours.
                val c = existing ?: return
                val chain = bundle.h.chain ?: return
                if (chains.unconfirmedLatest(senderId)?.chainId?.contentEquals(chain) == true) {
                    chains.confirm(chain)
                }
                val settings = settingsRepo.current()
                val reply = seal(me, c.target(), BundleKind.ACK, Payload(senderSignPub = me.signPub, senderName = me.name, ackOf = bundle.h.id, hops = bundle.hops), settings, copies = 1, ttlMillis = CHAIN_PING_TTL_MS, maxHops = 0) ?: return
                storeBundle(reply, BundleOrigin.LOCAL, receivedFrom = null)
                pushToAllLinks()
            }
            BundleKind.SOS -> {
                val c = existing ?: return
                if (!c.mutual) return
                val body = payload.sos ?: return
                recordSos(senderId, c.name, body, tier = 0, bundle = bundle)
            }
            BundleKind.WAYPOINT -> {
                val c = existing ?: return
                if (!c.mutual) return
                val w = payload.waypoint ?: return
                if (w.lat !in -90.0..90.0 || w.lon !in -180.0..180.0) return
                val slot = if (w.kind == 0 && w.label == null) "live" else bundle.h.id.toHex()
                val at = w.at.coerceAtMost(now)
                db.waypoints().upsert(WaypointEntity(senderId, slot, w.lat, w.lon, w.accuracyM, w.label?.take(60), w.kind, at, w.groupId?.toHex()))
                if (slot != "live") _incoming.tryEmit(IncomingMessage(senderId, c.name, null, IncomingKind.WAYPOINT, groupName = w.label))
            }
            BundleKind.DELETE -> {
                // Either side of a 1:1 chat may remove a message from both phones.
                val target = payload.ackOf?.toHex() ?: return
                val msg = db.messages().get(target) ?: return
                if (msg.contactId != senderId || msg.groupId != null) return
                removeMessageLocally(msg)
            }
            else -> Unit
        }
    }

    /** Joins the slices once they are all here, checks the hash, stores the file and acknowledges the META. */
    private suspend fun tryAssemble(me: LocalIdentity, from: ContactEntity, mediaId: String) {
        val media = db.media().get(mediaId) ?: return
        if (media.state == MediaState.COMPLETE) return
        if (db.media().chunkCount(mediaId) < media.chunks) return
        // Plain slices (padded to the slice size) and repair symbols together: any K independent ones will do.
        val parts = db.media().chunks(mediaId).filter { it.contactId == from.nodeId }
        val k = media.chunks
        val symbols = parts.mapNotNull { p ->
            when {
                p.seed != null -> if (p.data.size == media.chunkBytes) Fountain.Symbol(p.idx, p.seed, p.data) else null
                p.idx < k && p.data.size == Media.sliceSize(p.idx, media.totalBytes, media.chunkBytes) -> Fountain.Symbol(p.idx, null, p.data.copyOf(media.chunkBytes))
                else -> null // a stray index that arrived before the META: ignored, not fatal
            }
        }
        if (symbols.size < k) return
        val slices = Fountain.decode(k, media.chunkBytes, symbols) ?: return // dependent symbols so far; wait for more
        val bytes = ByteArray(media.totalBytes)
        var off = 0
        for (s in slices) { val n = minOf(s.size, media.totalBytes - off); if (n <= 0) break; System.arraycopy(s, 0, bytes, off, n); off += n }
        if (off != media.totalBytes || !Crypto.sha256(bytes).contentEquals(media.sha256)) {
            MeshLog.w("media ${MeshLog.short(mediaId)} failed its hash; dropped"); discardMedia(media); return
        }
        files.write(mediaId, bytes)
        db.media().deleteChunks(mediaId)
        db.media().setState(mediaId, MediaState.COMPLETE)
        db.media().refreshReceived(mediaId)
        sendAckFor(me, from.target(), media.messageId.hexToBytes())
        _mediaArrived.tryEmit(MediaArrived(mediaId, from.nodeId, media.mime, from.starred))
    }

    private suspend fun discardMedia(media: MediaEntity) {
        db.media().deleteChunks(media.id)
        db.media().delete(media.id)
        db.messages().delete(media.messageId)
        files.delete(media.id)
    }

    private suspend fun removeMessageLocally(msg: MessageEntity) {
        msg.mediaId?.let { id ->
            db.media().get(id)?.let { m ->
                if (m.bundleIds.isNotEmpty()) db.bundles().deleteByIds(m.bundleIds.split(','))
            }
            db.media().deleteChunks(id); db.media().delete(id); files.delete(id)
        }
        if (msg.outgoing) db.bundles().deleteByIds(listOf(msg.id))
        db.messages().delete(msg.id)
    }

    /**
     * Sends a photo or clip to a friend. The META (description + thumbnail)
     * travels like text. Photo slices travel through the mesh too; clip slices
     * get `maxHops = 0`, so only a direct link to the recipient ever carries
     * them. Returns the message id.
     */
    suspend fun sendMedia(contactId: String, media: PreparedMedia): String? {
        val me = identityStore.current ?: return null
        val contact = db.contacts().get(contactId) ?: return null
        if (!contact.mutual || contact.blocked) return null
        val limit = if (Media.isVideo(media.mime)) Media.MAX_VIDEO_BYTES else Media.MAX_IMAGE_BYTES
        if (media.bytes.isEmpty() || media.bytes.size > limit) return null
        val settings = settingsRepo.current()
        val mediaId = Crypto.randomBytes(16)
        val chunks = Media.chunkCount(media.bytes.size)
        val meta = MediaMeta(
            id = mediaId, mime = media.mime, width = media.width, height = media.height, durationMs = media.durationMs,
            totalBytes = media.bytes.size, chunkBytes = Media.CHUNK_BYTES, chunks = chunks, sha256 = Crypto.sha256(media.bytes),
            thumb = media.thumb.takeIf { it.isNotEmpty() && it.size <= Media.MAX_THUMB_BYTES }, direct = media.direct,
        )
        val metaBundle = seal(me, contact.target(), BundleKind.MEDIA_META, Payload(senderSignPub = me.signPub, senderName = me.name, media = meta), settings) ?: return null
        val messageId = metaBundle.h.id.toHex()
        val mediaHex = mediaId.toHex()
        val now = System.currentTimeMillis()
        val ids = ArrayList<String>(chunks + 1)
        ids += messageId
        val sliceBundles = ArrayList<Bundle>(chunks)
        for (i in 0 until chunks) {
            val from = i * Media.CHUNK_BYTES
            val slice = media.bytes.copyOfRange(from, minOf(from + Media.CHUNK_BYTES, media.bytes.size))
            val b = seal(
                me, contact.target(), BundleKind.MEDIA_CHUNK,
                Payload(senderSignPub = me.signPub, senderName = me.name, chunk = MediaChunk(mediaId, i, slice)), settings,
                copies = if (media.direct) 1 else settings.sprayCopies,
                maxHops = if (media.direct) 0 else settings.maxHops,
            ) ?: return null
            sliceBundles += b
            ids += b.h.id.toHex()
        }
        // Through the mesh, slices take different roads. Rateless repair symbols let the receiver finish
        // from any K independent symbols instead of waiting for one particular missing slice.
        if (!media.direct && chunks > 1) {
            val padded = Fountain.slices(media.bytes, Media.CHUNK_BYTES)
            for (r in 0 until Fountain.repairCount(chunks)) {
                val seed = java.nio.ByteBuffer.wrap(Crypto.randomBytes(4)).int
                val b = seal(
                    me, contact.target(), BundleKind.MEDIA_CHUNK,
                    Payload(senderSignPub = me.signPub, senderName = me.name, chunk = MediaChunk(mediaId, chunks + r, Fountain.repair(padded, seed), seed)), settings,
                    copies = settings.sprayCopies, maxHops = settings.maxHops,
                ) ?: return null
                sliceBundles += b
                ids += b.h.id.toHex()
            }
        }
        files.write(mediaHex, media.bytes)
        db.messages().insert(
            MessageEntity(
                id = messageId, contactId = contactId, outgoing = true,
                bodyEnc = storageCipher.wrap(mediaLabel(media.mime).toByteArray()),
                createdAt = now, state = MessageState.QUEUED, kind = BundleKind.MEDIA_META, expiresAt = metaBundle.h.expires, mediaId = mediaHex,
            ),
        )
        db.media().upsert(
            MediaEntity(
                id = mediaHex, messageId = messageId, contactId = contactId, outgoing = true, mime = media.mime,
                width = media.width, height = media.height, durationMs = media.durationMs, totalBytes = media.bytes.size,
                chunkBytes = Media.CHUNK_BYTES, chunks = chunks, sha256 = meta.sha256,
                thumbEnc = meta.thumb?.let { storageCipher.wrap(it) }, direct = media.direct, state = MediaState.COMPLETE,
                received = chunks, createdAt = now, bundleIds = ids.joinToString(","),
            ),
        )
        storeBundle(metaBundle, BundleOrigin.LOCAL, receivedFrom = null)
        sliceBundles.forEach { storeBundle(it, BundleOrigin.LOCAL, receivedFrom = null) }
        post { pushToAllLinks() }
        return messageId
    }

    /**
     * Removes a 1:1 message here and, with [everyone], asks the other phone to
     * do the same. Anything of ours still travelling for it is withdrawn.
     */
    suspend fun deleteMessage(messageId: String, everyone: Boolean): Boolean {
        val me = identityStore.current ?: return false
        val msg = db.messages().get(messageId) ?: return false
        if (msg.groupId != null) { db.messages().delete(messageId); return true }
        removeMessageLocally(msg)
        if (everyone) {
            val c = db.contacts().get(msg.contactId) ?: return true
            if (c.blocked) return true
            val settings = settingsRepo.current()
            seal(me, c.target(), BundleKind.DELETE, Payload(senderSignPub = me.signPub, senderName = me.name, ackOf = messageId.hexToBytes()), settings, copies = CONTROL_COPIES)
                ?.let { storeBundle(it, BundleOrigin.LOCAL, receivedFrom = null) }
            post { pushToAllLinks() }
        }
        return true
    }

    /** Deleting a whole chat also drops its encrypted photo and clip files. */
    suspend fun deleteConversationMedia(contactId: String) {
        for (id in db.media().idsForContact(contactId)) {
            db.media().get(id)?.let { m -> if (m.bundleIds.isNotEmpty()) db.bundles().deleteByIds(m.bundleIds.split(',')) }
            db.media().deleteChunks(id); db.media().delete(id); files.delete(id)
        }
    }

    private fun mediaLabel(mime: String) = when {
        Media.isVideo(mime) -> "🎬 Video"
        Media.isAudio(mime) -> "🎙️ Voice note"
        else -> "📷 Photo"
    }

    private suspend fun sendAck(me: LocalIdentity, to: Target, original: Bundle) = sendAckFor(me, to, original.h.id, original.hops)

    /** The receipt names the bundle and how far it travelled; relays carry it back sealed, so they learn nothing. */
    private suspend fun sendAckFor(me: LocalIdentity, to: Target, bundleId: ByteArray, hops: Int = 0) {
        val settings = settingsRepo.current()
        val ack = seal(me, to, BundleKind.ACK, Payload(senderSignPub = me.signPub, senderName = me.name, ackOf = bundleId, hops = hops), settings, copies = CONTROL_COPIES, useChain = false) ?: return
        storeBundle(ack, BundleOrigin.LOCAL, receivedFrom = null)
        pushToAllLinks()
    }

    // ---- SOS ----------------------------------------------------------------

    /** A photo, clip or voice note finished arriving (radio mode plays starred friends' notes out loud). */
    class MediaArrived(val mediaId: String, val contactId: String, val mime: String, val starred: Boolean)
    private val _mediaArrived = MutableSharedFlow<MediaArrived>(extraBufferCapacity = 16)
    val mediaArrived: SharedFlow<MediaArrived> = _mediaArrived

    /** Distress received, for the service to sound the alarm and for the SOS screen. */
    private val _sos = MutableSharedFlow<SosEventEntity>(extraBufferCapacity = 16)
    val sos: SharedFlow<SosEventEntity> = _sos

    /**
     * An AI job to (or answer for) a mutual friend, sealed for them alone, one copy (it is for
     * them, nobody else needs to carry spares). A request may wait hours for the helper to open
     * Farhop (models run only on screen), so it lives [AI_TTL_MS].
     */
    suspend fun sendAi(contactId: String, kind: Int, job: app.farhop.protocol.AiJob): Boolean {
        val me = identityStore.current ?: return false
        val c = db.contacts().get(contactId)?.takeIf { aiAllowed(it) } ?: return false
        val settings = settingsRepo.current()
        val b = seal(me, c.target(), kind, Payload(senderSignPub = me.signPub, senderName = me.name, ai = job), settings, copies = 1, ttlMillis = AI_TTL_MS) ?: return false
        storeBundle(b, BundleOrigin.LOCAL, receivedFrom = null)
        post { pushToAllLinks() }
        return true
    }

    /** A model offer or acceptance for a mutual friend: one copy, short-lived (both phones are side by side). */
    suspend fun sendModelOffer(contactId: String, kind: Int, offer: app.farhop.protocol.ModelOffer): Boolean {
        val me = identityStore.current ?: return false
        val c = db.contacts().get(contactId)?.takeIf { aiAllowed(it) } ?: return false
        val settings = settingsRepo.current()
        val b = seal(me, c.target(), kind, Payload(senderSignPub = me.signPub, senderName = me.name, model = offer), settings, copies = 1, ttlMillis = MODEL_OFFER_TTL_MS) ?: return false
        storeBundle(b, BundleOrigin.LOCAL, receivedFrom = null)
        post { pushToAllLinks() }
        return true
    }

    /**
     * Our capabilities changed (on-device AI turned on or off, a model downloaded): tell every
     * identified link now with a PING, which builds that predate it ignore, instead of relinking.
     */
    fun announceCaps() = post {
        val caps = announcedCaps()
        val targets = linksMutex.withLock { linkMap.values.filter { it.authenticated }.toList() }
        targets.forEach { send(it, Frame(t = FrameType.PING, caps = caps)) }
    }

    /** What this phone announces in Hello and PING right now. */
    fun announcedCaps(): List<String> = (localCaps() + VoiceCodec.CAP_PCM16).distinct()

    private suspend fun onCaps(link: Link, caps: List<String>) {
        link.capsNow = sanitizeCaps(caps)
        linksMutex.withLock { publishLinks() }
    }

    /**
     * Two tiers at once: a sealed parcel to every friend (full detail, many
     * copies, max hops) and a flood on the universal channel that any Farhop
     * phone, paired or not, can read and relay. [cancel] sends the all-clear.
     */
    suspend fun sendSos(body: SosBody): Boolean {
        val me = identityStore.current ?: return false
        val settings = settingsRepo.current()
        val payload = Payload(senderSignPub = me.signPub, senderName = me.name, sos = body)
        var any = false
        for (f in db.contacts().friends()) {
            seal(me, f.target(), BundleKind.SOS, payload, settings, copies = BundleCodec.MAX_COPIES, ttlMillis = SOS_TTL_MS, maxHops = BundleCodec.MAX_HOPS_CAP, useChain = false)
                ?.let { storeBundle(it, BundleOrigin.LOCAL, receivedFrom = null); any = true }
        }
        val flood = ChannelCodec.seal(me, ChannelCodec.universalKey, BundleKind.SOS, payload, SOS_TTL_MS, BundleCodec.MAX_HOPS_CAP, BundleCodec.MAX_COPIES)
        storeBundle(flood, BundleOrigin.LOCAL, receivedFrom = null)
        // Our own shout shows in our list too, so we can see it went out.
        db.sos().upsert(SosEventEntity(flood.h.id.toHex(), me.nodeIdHex, me.name, body.lat, body.lon, body.accuracyM, body.battery, body.note, body.at, tier = 1, cancelled = body.cancel))
        post { pushToAllLinks() }
        return true || any
    }

    /**
     * A personal alert (missed check-in, possible fall) to the friends the user chose, sealed to
     * each like an SOS parcel but never on the open channel: it is for them, not for everyone.
     * Returns how many friends it was sealed for.
     */
    suspend fun sendSosTo(body: SosBody, contactIds: Set<String>): Int {
        val me = identityStore.current ?: return 0
        val settings = settingsRepo.current()
        val payload = Payload(senderSignPub = me.signPub, senderName = me.name, sos = body)
        var n = 0
        for (f in db.contacts().friends().filter { it.nodeId in contactIds && !it.blocked }) {
            seal(me, f.target(), BundleKind.SOS, payload, settings, copies = BundleCodec.MAX_COPIES, ttlMillis = SOS_TTL_MS, maxHops = BundleCodec.MAX_HOPS_CAP, useChain = false)
                ?.let { storeBundle(it, BundleOrigin.LOCAL, receivedFrom = null); n++ }
        }
        post { pushToAllLinks() }
        return n
    }

    private suspend fun recordSos(senderId: String, senderName: String, body: SosBody, tier: Int, bundle: Bundle) {
        if (body.cancel) { db.sos().cancelFrom(senderId); return }
        val pos = SosPosition.sane(body.lat, body.lon, body.accuracyM)
        val ev = SosEventEntity(bundle.h.id.toHex(), senderId, senderName, pos?.lat, pos?.lon, pos?.accuracyM, body.battery, body.note?.take(200), body.at.coerceAtMost(System.currentTimeMillis()), tier, hops = bundle.hops, fixAt = body.fixAt?.coerceAtMost(System.currentTimeMillis())?.takeIf { pos != null })
        db.sos().upsert(ev)
        if (pos != null) db.waypoints().upsert(WaypointEntity(senderId, "sos", pos.lat, pos.lon, pos.accuracyM, "SOS", kind = 9, at = ev.at))
        _sos.tryEmit(ev)
    }

    // ---- waypoints ----------------------------------------------------------

    /** My position to every friend (live ping) or a pin to one friend / a whole group. */
    suspend fun sendWaypoint(w: Waypoint, toContactId: String? = null, groupId: String? = null): Boolean {
        val me = identityStore.current ?: return false
        val settings = settingsRepo.current()
        val targets: List<Target> = when {
            toContactId != null -> listOfNotNull(db.contacts().get(toContactId)?.takeIf { it.mutual && !it.blocked }?.target())
            groupId != null -> db.groups().members(groupId).filter { it.nodeId != me.nodeIdHex }.map { it.target() }
            else -> db.contacts().friends().map { it.target() }
        }
        if (targets.isEmpty()) return false
        val payload = Payload(senderSignPub = me.signPub, senderName = me.name, waypoint = w)
        val live = w.kind == 0 && w.label == null
        for (t in targets) {
            seal(me, t, BundleKind.WAYPOINT, payload, settings, copies = if (live) 1 else CONTROL_COPIES, ttlMillis = if (live) LIVE_POSITION_TTL_MS else settings.ttlMillis, useChain = false)
                ?.let { storeBundle(it, BundleOrigin.LOCAL, receivedFrom = null) }
        }
        post { pushToAllLinks() }
        return true
    }

    // ---- ephemeral channels -------------------------------------------------

    /** Channel keys decrypted once per process; the universal SOS channel is always present. */
    private val channelKeys = HashMap<String, ByteArray>()
    @Volatile private var channelKeysLoaded = false

    private suspend fun loadChannelKeys() {
        if (channelKeysLoaded) return
        channelKeysLoaded = true
        channelKeys[ChannelCodec.universalId.toHex()] = ChannelCodec.universalKey
        for (c in db.channels().live(System.currentTimeMillis())) {
            storageCipher.unwrap(c.keyEnc)?.let { channelKeys[c.id] = it }
        }
    }

    private suspend fun channelKey(idHex: String): ByteArray? { loadChannelKeys(); return channelKeys[idHex] }

    /** Joins (or creates) a channel from its name and passphrase; both sides derive the same key. */
    suspend fun joinChannel(name: String, passphrase: String, lifetimeMs: Long): String? {
        val clean = name.trim().removePrefix("#").take(MAX_NAME_CHARS)
        if (clean.isEmpty() || passphrase.trim().length < 4) return null
        val key = ChannelCodec.key(clean, passphrase)
        val id = ChannelCodec.id(key).toHex()
        val now = System.currentTimeMillis()
        loadChannelKeys()
        channelKeys[id] = key
        db.channels().upsert(ChannelEntity(id, "#$clean", storageCipher.wrap(key), now, now + lifetimeMs.coerceIn(60_000L, 14L * 24 * 60 * 60 * 1000), hueOf(id), now))
        return id
    }

    suspend fun leaveChannel(id: String) {
        channelKeys.remove(id)
        db.messages().deleteChannelMessages(id)
        db.channels().delete(id)
    }

    suspend fun sendChannelText(channelId: String, text: String): String? {
        val me = identityStore.current ?: return null
        val c = db.channels().get(channelId) ?: return null
        val key = channelKey(channelId) ?: return null
        val body = Wire.clip(text.trim())
        if (body.isEmpty()) return null
        val settings = settingsRepo.current()
        val ttl = (c.expiresAt - System.currentTimeMillis()).coerceIn(60_000L, settings.ttlMillis)
        val bundle = ChannelCodec.seal(me, key, BundleKind.CHANNEL, Payload(senderSignPub = me.signPub, senderName = me.name, text = body), ttl, settings.maxHops, settings.sprayCopies)
        val id = bundle.h.id.toHex()
        val now = System.currentTimeMillis()
        storeBundle(bundle, BundleOrigin.LOCAL, receivedFrom = null)
        db.messages().insert(MessageEntity(id, me.nodeIdHex, outgoing = true, bodyEnc = storageCipher.wrap(body.toByteArray()), createdAt = now, state = MessageState.RELAYED, kind = BundleKind.CHANNEL, expiresAt = bundle.h.expires, channelId = channelId))
        db.channels().touch(channelId, now)
        post { pushToAllLinks() }
        return id
    }

    // ---- trip packs ---------------------------------------------------------

    /**
     * One scan configures the phone: joins the channels, stores the groups
     * with the member keys in the pack (as joined: scanning was the choice),
     * adds unknown members as contacts without any consent, stars the named
     * friends and applies the field settings. Nothing here can let anyone
     * message us: consent stays mutual as always.
     */
    suspend fun applyTripPack(p: TripPack): String {
        val me = identityStore.current ?: return "Set up your identity first."
        val now = System.currentTimeMillis()
        var channels = 0; var groups = 0; var people = 0; var stars = 0
        for (c in p.channels) if (joinChannel(c.name, c.passphrase, c.hours * 60L * 60 * 1000) != null) channels++
        for (g in p.groups) {
            val gid = g.id.toHex()
            val creatorId = g.creator.toHex()
            if (g.members.none { NodeId.of(it.signPub).toHex() == me.nodeIdHex }) continue // not for me
            if (g.members.any { it.signPub.size != Crypto.KEY_BYTES || !Crypto.isUsableX25519(it.dhPub) }) continue
            val existing = db.groups().get(gid)
            db.groups().upsert(GroupEntity(gid, g.name.trim().take(MAX_NAME_CHARS).ifEmpty { "Group" }, creatorId, existing?.createdAt ?: now, joined = true, hue = hueOf(gid), lastActivityAt = now, invitedBy = existing?.invitedBy))
            db.groups().clearMembers(gid)
            for (m in g.members) {
                val id = NodeId.of(m.signPub).toHex()
                val name = m.name.trim().take(MAX_NAME_CHARS).ifEmpty { "Unnamed" }
                db.groups().upsertMember(GroupMemberEntity(gid, id, name, m.signPub, m.dhPub, m.kemHash))
                if (id != me.nodeIdHex && db.contacts().get(id) == null) {
                    db.contacts().upsert(ContactEntity(id, name, m.signPub, m.dhPub, verified = false, blocked = false, firstSeenAt = now, lastSeenAt = now, hue = hueOf(id), kemHash = m.kemHash, metVia = MetVia.QR))
                    people++
                }
            }
            groups++
        }
        for (id in p.star) if (db.contacts().get(id) != null) { db.contacts().setStarred(id, true); stars++ }
        p.shareLocation?.let { settingsRepo.setShareLocation(it) }
        p.sosListen?.let { settingsRepo.setSosListen(it) }
        p.nightMode?.let { settingsRepo.setNightMode(it) }
        reprobe()
        return buildString {
            append("Trip \"${p.name}\" set up: ")
            val parts = ArrayList<String>()
            if (channels > 0) parts += "$channels channel${if (channels == 1) "" else "s"}"
            if (groups > 0) parts += "$groups group${if (groups == 1) "" else "s"}"
            if (people > 0) parts += "$people new contact${if (people == 1) "" else "s"} (friend requests still needed)"
            if (stars > 0) parts += "$stars starred"
            append(if (parts.isEmpty()) "nothing new for this phone." else parts.joinToString(", ") + ".")
        }
    }

    suspend fun groupsForPack(): List<TripPack.Group> = db.groups().all().filter { it.joined }.map { g ->
        TripPack.Group(g.id.hexToBytes(), g.name, g.creatorId.hexToBytes(), db.groups().members(g.id).map { MemberCard(it.name, it.signPub, it.dhPub, it.kemHash) })
    }

    private suspend fun deliverChannel(me: LocalIdentity, bundle: Bundle, payload: Payload, channelId: String) {
        val senderId = bundle.h.src.toHex()
        if (senderId == me.nodeIdHex) return
        if (db.contacts().get(senderId)?.blocked == true) return
        val now = System.currentTimeMillis()
        val senderName = payload.senderName.trim().take(MAX_NAME_CHARS).ifEmpty { "Unnamed" }
        when (bundle.h.kind) {
            BundleKind.SOS -> {
                val body = payload.sos ?: return
                if (!settingsRepo.current().sosListen) return
                recordSos(senderId, senderName, body, tier = 1, bundle = bundle)
            }
            BundleKind.CHANNEL -> {
                val text = payload.text ?: return
                val id = bundle.h.id.toHex()
                if (db.channels().get(channelId) == null) return
                db.messages().insert(MessageEntity(id, senderId, outgoing = false, bodyEnc = storageCipher.wrap(Wire.clip(text).toByteArray()), createdAt = bundle.h.created.coerceAtMost(now), state = MessageState.RECEIVED, kind = BundleKind.CHANNEL, expiresAt = bundle.h.expires, channelId = channelId))
                db.channels().touch(channelId, now)
                _incoming.tryEmit(IncomingMessage(senderId, senderName, id, IncomingKind.CHANNEL_MESSAGE, groupId = channelId, groupName = db.channels().get(channelId)?.name))
            }
            else -> Unit
        }
    }

    private suspend fun onHave(link: Link, id: ByteArray) {
        val hex = id.toHex()
        val b = db.bundles().get(hex) ?: return
        val toDst = link.nodeId != null && b.dstId == link.nodeId
        db.handoffs().insert(HandoffEntity(hex, link.peerKey, System.currentTimeMillis(), toDst))
        if (b.origin == BundleOrigin.LOCAL) advanceMessageFor(hex, if (toDst) MessageState.SENT_TO_PEER else MessageState.RELAYED)
    }

    private fun sendHave(link: Link, id: ByteArray) {
        send(link, Frame(t = FrameType.HAVE, have = id))
    }

    // ---- groups -------------------------------------------------------------

    suspend fun createGroup(name: String, memberIds: List<String>): String? {
        val me = identityStore.current ?: return null
        val clean = name.trim().take(MAX_NAME_CHARS)
        if (clean.isEmpty()) return null
        val friends = db.contacts().friends().filter { it.nodeId in memberIds }.take(MAX_GROUP_MEMBERS - 1)
        if (friends.isEmpty()) return null
        val id = Crypto.randomBytes(16).toHex()
        val now = System.currentTimeMillis()
        db.groups().upsert(GroupEntity(id, clean, me.nodeIdHex, now, joined = true, hue = hueOf(id), lastActivityAt = now))
        db.groups().upsertMember(GroupMemberEntity(id, me.nodeIdHex, me.name, me.signPub, me.dhPub, me.kemHash))
        friends.forEach { db.groups().upsertMember(GroupMemberEntity(id, it.nodeId, it.name, it.signPub, it.dhPub, it.kemHash ?: it.kemPub?.let { k -> Crypto.sha256(k) })) }
        sendInvites(me, id)
        return id
    }

    suspend fun addMembers(groupId: String, memberIds: List<String>): Boolean {
        val me = identityStore.current ?: return false
        val g = db.groups().get(groupId) ?: return false
        if (g.creatorId != me.nodeIdHex) return false
        val current = db.groups().members(groupId).size
        val add = db.contacts().friends().filter { it.nodeId in memberIds }.take((MAX_GROUP_MEMBERS - current).coerceAtLeast(0))
        if (add.isEmpty()) return false
        add.forEach { db.groups().upsertMember(GroupMemberEntity(groupId, it.nodeId, it.name, it.signPub, it.dhPub, it.kemHash ?: it.kemPub?.let { k -> Crypto.sha256(k) })) }
        sendInvites(me, groupId)
        return true
    }

    private suspend fun sendInvites(me: LocalIdentity, groupId: String) {
        val g = db.groups().get(groupId) ?: return
        val members = db.groups().members(groupId)
        val card = GroupCard(
            id = groupId.hexToBytes(), name = g.name, creator = g.creatorId.hexToBytes(),
            members = members.map { MemberCard(it.name, it.signPub, it.dhPub, it.kemHash) },
        )
        val settings = settingsRepo.current()
        for (m in members) {
            if (m.nodeId == me.nodeIdHex) continue
            seal(me, m.target(), BundleKind.GROUP_INVITE, Payload(senderSignPub = me.signPub, senderName = me.name, group = card), settings)
                ?.let { storeBundle(it, BundleOrigin.LOCAL, receivedFrom = null) }
        }
        post { pushToAllLinks() }
    }

    private suspend fun onGroupInvite(me: LocalIdentity, from: ContactEntity, card: GroupCard, now: Long) {
        if (card.id.size != 16 || card.creator.size != NodeId.BYTES || card.members.isEmpty() || card.members.size > MAX_GROUP_MEMBERS) return
        if (card.members.any { it.signPub.size != Crypto.KEY_BYTES || !Crypto.isUsableX25519(it.dhPub) }) return
        val gid = card.id.toHex()
        val creatorId = card.creator.toHex()
        if (from.nodeId != creatorId) return
        if (card.members.none { NodeId.of(it.signPub).toHex() == me.nodeIdHex }) return
        val existing = db.groups().get(gid)
        db.groups().upsert(
            GroupEntity(
                id = gid, name = card.name.trim().take(MAX_NAME_CHARS).ifEmpty { "Group" }, creatorId = creatorId,
                createdAt = existing?.createdAt ?: now, joined = existing?.joined ?: false, hue = hueOf(gid),
                lastActivityAt = now, invitedBy = from.nodeId,
            ),
        )
        db.groups().clearMembers(gid)
        for (m in card.members) {
            val id = NodeId.of(m.signPub).toHex()
            db.groups().upsertMember(GroupMemberEntity(gid, id, m.name.trim().take(MAX_NAME_CHARS).ifEmpty { "Unnamed" }, m.signPub, m.dhPub, m.kemHash))
        }
        if (existing == null || !existing.joined) {
            _incoming.tryEmit(IncomingMessage(from.nodeId, from.name, null, IncomingKind.GROUP_INVITE, gid, card.name))
        }
    }

    suspend fun joinGroup(groupId: String) = db.groups().setJoined(groupId, true)

    suspend fun leaveGroup(groupId: String) {
        val me = identityStore.current ?: return
        val g = db.groups().get(groupId) ?: return
        if (g.joined) {
            val settings = settingsRepo.current()
            for (m in db.groups().members(groupId)) {
                if (m.nodeId == me.nodeIdHex) continue
                seal(me, m.target(), BundleKind.GROUP_LEAVE, Payload(senderSignPub = me.signPub, senderName = me.name, groupId = groupId.hexToBytes()), settings, copies = CONTROL_COPIES)
                    ?.let { storeBundle(it, BundleOrigin.LOCAL, receivedFrom = null) }
            }
        }
        db.messages().deleteGroupMessages(groupId)
        db.groups().clearMembers(groupId)
        db.groups().delete(groupId)
        post { pushToAllLinks() }
    }

    suspend fun sendGroupText(groupId: String, text: String): String? {
        val me = identityStore.current ?: return null
        val g = db.groups().get(groupId) ?: return null
        if (!g.joined) return null
        val body = Wire.clip(text.trim())
        if (body.isEmpty()) return null
        val settings = settingsRepo.current()
        val messageId = Crypto.randomBytes(16).toHex()
        val now = System.currentTimeMillis()
        db.messages().insert(
            MessageEntity(
                id = messageId, contactId = me.nodeIdHex, outgoing = true,
                bodyEnc = storageCipher.wrap(body.toByteArray()),
                createdAt = now, state = MessageState.QUEUED, kind = BundleKind.GROUP_TEXT, expiresAt = now + settings.ttlMillis, groupId = groupId,
            ),
        )
        db.groups().touch(groupId, now)
        for (m in db.groups().members(groupId)) {
            if (m.nodeId == me.nodeIdHex) continue
            val bundle = seal(me, m.target(), BundleKind.GROUP_TEXT, Payload(senderSignPub = me.signPub, senderName = me.name, text = body, groupId = groupId.hexToBytes()), settings) ?: continue
            storeBundle(bundle, BundleOrigin.LOCAL, receivedFrom = null)
            db.groups().insertDelivery(GroupDeliveryEntity(bundle.h.id.toHex(), messageId, m.nodeId))
        }
        post { pushToAllLinks() }
        return messageId
    }

    // ---- voice --------------------------------------------------------------

    suspend fun sendVoice(endpointId: String, talk: Int, seq: Long, flags: Int, codec: Int, data: ByteArray): Boolean {
        val link = linksMutex.withLock { linkMap[endpointId] } ?: run { MeshLog.w("voice: no link ${MeshLog.short(endpointId)}"); return false }
        if (!link.friend) { MeshLog.w("voice: link ${MeshLog.short(endpointId)} is not a friend link"); return false }
        val key = link.voiceKey ?: run { MeshLog.w("voice: link ${MeshLog.short(endpointId)} has no voice key"); return false }
        val talkId = link.talkBase or (talk and Int.MAX_VALUE)
        val ct = Crypto.seal(key, Crypto.counterNonce(talkId, seq), voiceAad(talkId, seq, flags), data)
        return send(link, Frame(t = FrameType.VOICE, voice = VoiceFrame(talkId, seq, flags, codec, ct))).also {
            if (!it) MeshLog.w("voice: radio refused the frame for ${MeshLog.short(endpointId)} (state ${transport.endpoints.value[endpointId]?.state})")
        }
    }

    /** Frames must carry the *peer's* direction bit; seq is strictly increasing per talk and remembered past END. */
    private fun onVoice(link: Link, v: VoiceFrame) {
        val key = link.voiceKey ?: return
        if (v.codec != VoiceCodec.PCM16_16K && v.codec != VoiceCodec.OPUS_16K) return
        if ((v.talk and Int.MIN_VALUE) != (link.peerTalkBase and Int.MIN_VALUE)) return
        val last = link.lastSeqByTalk[v.talk]
        if (last != null && v.seq <= last) return
        val data = Crypto.open(key, Crypto.counterNonce(v.talk, v.seq), voiceAad(v.talk, v.seq, v.flags), v.ct) ?: return
        link.lastSeqByTalk[v.talk] = v.seq
        if (link.lastSeqByTalk.size > 64) link.lastSeqByTalk.remove(link.lastSeqByTalk.keys.first())
        _voice.tryEmit(IncomingVoice(link.endpointId, v.talk, v.seq, v.flags, v.codec, data))
    }

    private fun voiceAad(talk: Int, seq: Long, flags: Int): ByteArray = talk.toBytesBE() + seq.toBytesBE() + flags.toBytesBE()

    // ---- helpers ------------------------------------------------------------

    private fun send(link: Link, frame: Frame): Boolean = transport.send(link.endpointId, Wire.encode(frame)) != Transport.NOT_SENT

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
                endpointId = l.endpointId, endpointName = l.endpointName, nodeId = l.nodeId, peerName = contactName,
                authenticated = l.authenticated, anonymous = l.anonymous, peerRelays = l.peerRelays, connectedAt = l.connectedAt,
                bundlesSent = l.sent, bundlesReceived = l.received, peerCaps = l.capsNow ?: l.hello?.caps ?: emptyList(),
                matchedContact = l.matched != null, friend = l.friend,
            )
        }
        _links.update { snapshot }
    }

    fun linkFor(nodeId: String): LinkInfo? = _links.value.values.firstOrNull { it.nodeId == nodeId && it.authenticated }

    suspend fun settings() = settingsRepo.settings.first()

    companion object {
        const val VOICE_FLAG_START = 1
        const val VOICE_FLAG_END = 2
        const val MAX_GROUP_MEMBERS = 50

        private const val MAX_NAME_CHARS = 32
        private const val PUSH_BATCH = 40
        private const val MAX_PUSH_PER_LINK = 200
        /** Destination payloads queued on one link without a radio confirmation yet. */
        private const val MAX_IN_FLIGHT = 400
        private const val MAX_ANON_HANDOFFS = 2
        private const val MAX_PROBES_PER_LINK = 20
        /** Slices that arrived before their META, per friend (≈ 3 MB). */
        private const val MAX_ORPHAN_CHUNKS_PER_CONTACT = 400
        /** At least as long as a bundle can live, so slices that beat their META are still there when it comes. */
        private const val ORPHAN_CHUNK_RETENTION_MS = 15L * 24 * 60 * 60 * 1000
        private const val MAX_BLOOM_FILL = 0.5
        private const val PER_PEER_QUOTA_DIVISOR = 4
        private const val UNTRUSTED_POOL_DIVISOR = 4
        private const val TRUSTED_SOURCE_BUNDLES = 200
        private const val UNTRUSTED_SOURCE_BUNDLES = 20
        private const val CONTROL_COPIES = 2
        /** An AI request waits this long for the helper to open Farhop. */
        const val AI_TTL_MS = 6L * 60 * 60 * 1000
        /** A model offer is for a friend standing next to you; an old one means nothing. */
        const val MODEL_OFFER_TTL_MS = 10L * 60 * 1000
        private const val REPROBE_REPLY_GAP_MS = 3_000L
        /** How long an unidentified, non-relay link may wait for the peer to recognise us. */
        private const val HANDSHAKE_GRACE_MS = 6_000L
        /** Probe, Hello and AUTH take well under a second on a healthy link; this allows for a congested one. */
        private const val HANDSHAKE_TIMEOUT_MS = 20_000L
        private const val STATUS_TTL_MS = 24L * 60 * 60 * 1000
        private const val SOS_TTL_MS = 24L * 60 * 60 * 1000
        private const val CHAIN_PING_TTL_MS = 10L * 60 * 1000
        /** Most sketch-proven ids looked up per push; the rest wait for the next summary. */
        private const val MAX_SKETCH_QUERY = 2000
        private const val LIVE_POSITION_TTL_MS = 60L * 60 * 1000
        private const val WAYPOINT_RETENTION_MS = 3L * 24 * 60 * 60 * 1000
        private const val SOS_RETENTION_MS = 7L * 24 * 60 * 60 * 1000
        private const val MAINTENANCE_INTERVAL_MS = 60_000L
        private const val POWER_TICK_MS = 5_000L
        /** Smart scanning state is written every this many windows. */
        private const val LEARNER_SAVE_EVERY = 10
        /** Longer than the longest bundle lifetime, so a replayed bundle is still recognised. */
        private const val SETTLED_RETENTION_MS = 15L * 24 * 60 * 60 * 1000
        private const val ENCOUNTER_RETENTION_MS = 7L * 24 * 60 * 60 * 1000
        private const val HANDOFF_RETENTION_MS = 15L * 24 * 60 * 60 * 1000

        /** Who may ask this phone's AI, or answer our asks: mutual friends, never blocked ones. */
        fun aiAllowed(c: ContactEntity?): Boolean = c != null && c.mutual && !c.blocked

        /** A peer's capability list as we keep it: a few short tokens, nothing else. */
        fun sanitizeCaps(caps: List<String>): List<String> =
            caps.asSequence().filter { it.length in 1..32 && it.all { ch -> ch.isLetterOrDigit() || ch == '-' || ch == '_' } }.distinct().take(16).toList()

        fun hueOf(nodeId: String): Float = (nodeId.take(4).toInt(16) % 360).toFloat()
    }
}
