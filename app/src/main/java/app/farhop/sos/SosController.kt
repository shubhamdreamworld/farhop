package app.farhop.sos

import android.content.Context
import android.os.BatteryManager
import app.farhop.data.SettingsRepository
import app.farhop.data.db.MeshDatabase
import app.farhop.data.db.SosEventEntity
import app.farhop.data.db.WaypointEntity
import app.farhop.identity.IdentityStore
import app.farhop.mesh.MeshEngine
import app.farhop.protocol.SosBody
import app.farhop.util.MeshLog
import app.farhop.util.toHex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/**
 * One tap, two shouts: a sealed parcel to every friend through the mesh and
 * a raw Bluetooth beacon any Farhop phone hears. Both repeat with a fresh
 * position until the person taps "I'm OK" or an hour passes. Beacons from
 * others are recorded, raised as alarms, and repeated onward.
 */
class SosController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val engine: MeshEngine,
    private val db: () -> MeshDatabase,
    private val identity: IdentityStore,
    private val settings: SettingsRepository,
) {
    data class Active(val startedAt: Long, val note: String?, val lastSentAt: Long, val sends: Int, val lastFix: Locator.Fix?)

    val locator = Locator(context)
    val beacon = SosBeacon(context)

    private val _active = MutableStateFlow<Active?>(null)
    val active: StateFlow<Active?> = _active

    /** Every distress we learn about, from the mesh or the air, for the service's alarm. */
    private val _alarms = MutableSharedFlow<SosEventEntity>(extraBufferCapacity = 32)
    val alarms: SharedFlow<SosEventEntity> = merge(engine.sos, _alarms).let { f -> MutableSharedFlow<SosEventEntity>(extraBufferCapacity = 32).also { out -> scope.launch { f.collect { out.emit(it) } } } }

    private var repeatJob: Job? = null
    private var relayJob: Job? = null
    private var listenJob: Job? = null

    fun start() {
        if (listenJob != null) return
        listenJob = scope.launch { beacon.heard.collect { onHeard(it) } }
        scope.launch { settings.settings.collect { if (it.sosListen) beacon.startScanning() else beacon.stopScanning() } }
    }

    private fun myId6(): ByteArray = identity.current?.nodeId?.copyOf(6) ?: ByteArray(6)

    private fun battery(): Int? {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return null
        return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }
    }

    /** Raises the alarm. Returns false only if no identity exists yet. */
    fun trigger(note: String?): Boolean {
        if (identity.current == null) return false
        val now = System.currentTimeMillis()
        _active.value = Active(now, note?.trim()?.take(200)?.ifEmpty { null }, 0, 0, null)
        repeatJob?.cancel()
        repeatJob = scope.launch {
            var sends = 0
            suspend fun shout(fix: Locator.Fix?) {
                val body = SosBody(fix?.lat, fix?.lon, fix?.accuracyM, battery(), _active.value?.note, System.currentTimeMillis(), fixAt = fix?.at)
                MeshLog.d("sos shout ${sends + 1}: " + if (fix == null) "no position (permission ${locator.permitted()}, location on ${locator.enabled()})" else "position ±${fix.accuracyM} m, ${(System.currentTimeMillis() - fix.at) / 1000} s old")
                runCatching { engine.sendSos(body) }.onFailure { MeshLog.w("sos send failed", it) }
                // The air beacon is a bonus; nothing about it may stop the mesh call from repeating.
                runCatching { beacon.advertise(beacon.encode(myId6(), cancel = false, hops = 0, battery = body.battery, lat = body.lat, lon = body.lon, ttlMin = 60)) }
                    .onFailure { MeshLog.w("sos beacon failed", it) }
                sends++
                _active.value = _active.value?.copy(lastSentAt = System.currentTimeMillis(), sends = sends, lastFix = fix ?: _active.value?.lastFix)
            }
            // The first call goes out at once, with the last known position: a satellite fix can take
            // 20 s or never come in a gully. The moment a fresh fix arrives, the call goes again with it.
            val quick = runCatching { locator.lastKnown() }.getOrNull()
            shout(quick)
            val fresh = runCatching { locator.current(FIX_TIMEOUT_MS) }.getOrNull()
            if (fresh != null && !fresh.stale) shout(fresh)
            delay(REPEAT_MS)
            while (sends < MAX_SENDS) {
                shout(runCatching { locator.current(FIX_TIMEOUT_MS) }.getOrNull())
                delay(REPEAT_MS)
            }
            stop(sendAllClear = false)
        }
        return true
    }

    /** "I'm OK": tells friends and the air, then goes quiet. */
    fun cancel() = stop(sendAllClear = true)

    private fun stop(sendAllClear: Boolean) {
        repeatJob?.cancel(); repeatJob = null
        val wasActive = _active.value != null
        _active.value = null
        scope.launch {
            if (sendAllClear && wasActive) {
                runCatching { engine.sendSos(SosBody(at = System.currentTimeMillis(), battery = battery(), cancel = true)) }
                runCatching { beacon.advertise(beacon.encode(myId6(), cancel = true, hops = 0, battery = battery(), lat = null, lon = null, ttlMin = 2)) }.onFailure { MeshLog.w("sos all-clear beacon failed", it) }
                delay(ALL_CLEAR_MS)
            }
            beacon.stopAdvertising()
        }
    }

    /** A beacon from the air: record it, alarm, and repeat it onward (up to 3 hops) unless we are shouting ourselves. */
    private suspend fun onHeard(h: SosBeacon.Heard) {
        if (h.id == myId6().toHex()) return
        val senderId = "ble:" + h.id
        if (h.cancel) { runCatching { db().sos().cancelFrom(senderId) }; return }
        val ev = SosEventEntity(
            id = "ble-" + h.id + "-" + (h.at / 600_000L), senderId = senderId, senderName = "Nearby phone", lat = h.lat, lon = h.lon,
            accuracyM = null, battery = h.battery, note = null, at = h.at, tier = 1, hops = h.hops,
        )
        runCatching {
            db().sos().upsert(ev)
            if (h.lat != null && h.lon != null) db().waypoints().upsert(WaypointEntity(senderId, "sos", h.lat, h.lon, null, "SOS", kind = 9, at = h.at))
        }
        _alarms.tryEmit(ev)
        if (_active.value == null && h.hops < 3 && settings.current().sosListen) {
            relayJob?.cancel()
            relayJob = scope.launch {
                runCatching { beacon.advertise(beacon.encode(h.id.chunked(2).map { it.toInt(16).toByte() }.toByteArray(), cancel = false, hops = h.hops + 1, battery = h.battery, lat = h.lat, lon = h.lon, ttlMin = 5)) }.onFailure { MeshLog.w("sos relay beacon failed", it) }
                delay(RELAY_MS)
                if (_active.value == null) beacon.stopAdvertising()
            }
        }
    }

    companion object {
        private const val REPEAT_MS = 10L * 60 * 1000
        /** Six rounds ten minutes apart, plus the extra call when the first fresh fix arrives. */
        private const val MAX_SENDS = 7
        private const val FIX_TIMEOUT_MS = 20_000L
        private const val ALL_CLEAR_MS = 2L * 60 * 1000
        private const val RELAY_MS = 5L * 60 * 1000
    }
}
