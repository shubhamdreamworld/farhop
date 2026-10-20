package app.farhop.sos

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import app.farhop.util.MeshLog
import app.farhop.util.toHex
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.nio.ByteBuffer

/**
 * The universal distress beacon: a raw Bluetooth LE advertisement that any
 * phone running Farhop hears without pairing, consent or a link.
 *
 *   manufacturer id 0xFFFF, data = "FHS1" ‖ id[6] ‖ flags ‖ battery ‖ lat[4] ‖ lon[4] ‖ ttlMin
 *   flags: bit0 cancel ("I am fine"), bits 1-2 hop count
 *
 * A phone that hears one repeats it for a few minutes with the hop count
 * raised (up to 3), so the shout carries beyond radio range. 20 bytes of
 * payload fit the legacy 31-byte advertisement on every Android 10+ phone.
 */
class SosBeacon(private val context: Context) {
    class Heard(val id: String, val cancel: Boolean, val hops: Int, val battery: Int?, val lat: Double?, val lon: Double?, val rssi: Int, val at: Long)

    private val _heard = MutableSharedFlow<Heard>(extraBufferCapacity = 32)
    val heard: SharedFlow<Heard> = _heard

    private val adapter: BluetoothAdapter? get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    private var advertiser: BluetoothLeAdvertiser? = null
    private var advertising = false
    private var scanner: BluetoothLeScanner? = null
    private var scanning = false
    private val recent = HashMap<String, Long>()

    private fun permitted(perm: String) = Build.VERSION.SDK_INT < 31 || ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED

    fun encode(id6: ByteArray, cancel: Boolean, hops: Int, battery: Int?, lat: Double?, lon: Double?, ttlMin: Int): ByteArray =
        Companion.encode(id6, cancel, hops, battery, lat, lon, ttlMin)

    fun decode(data: ByteArray, rssi: Int): Heard? = Companion.decode(data, rssi)

    /** Starts (or replaces) the advertisement. Returns false when Bluetooth or the permission is missing. */
    @Suppress("MissingPermission")
    fun advertise(payload: ByteArray): Boolean {
        if (!permitted(Manifest.permission.BLUETOOTH_ADVERTISE)) return false
        val a = adapter?.takeIf { runCatching { it.isEnabled }.getOrDefault(false) }?.bluetoothLeAdvertiser ?: return false
        stopAdvertising()
        advertiser = a
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(false)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder().setIncludeDeviceName(false).addManufacturerData(COMPANY, payload).build()
        return try {
            a.startAdvertising(settings, data, advertiseCallback)
            advertising = true
            true
        } catch (e: Exception) {
            MeshLog.w("sos advertise failed", e); false
        }
    }

    @Suppress("MissingPermission")
    fun stopAdvertising() {
        if (!advertising) return
        runCatching { advertiser?.stopAdvertising(advertiseCallback) }
        advertising = false
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) { MeshLog.w("sos advertise error $errorCode"); advertising = false }
    }

    /** Listens for beacons; low power, filtered in the chip so it costs little. */
    @Suppress("MissingPermission")
    fun startScanning(): Boolean {
        if (scanning) return true
        if (!permitted(Manifest.permission.BLUETOOTH_SCAN)) return false
        val s = adapter?.takeIf { runCatching { it.isEnabled }.getOrDefault(false) }?.bluetoothLeScanner ?: return false
        val filter = ScanFilter.Builder().setManufacturerData(COMPANY, MAGIC, byteArrayOf(-1, -1, -1, -1)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build()
        return try {
            s.startScan(listOf(filter), settings, scanCallback)
            scanner = s; scanning = true; true
        } catch (e: Exception) {
            MeshLog.w("sos scan failed", e); false
        }
    }

    @Suppress("MissingPermission")
    fun stopScanning() {
        if (!scanning) return
        runCatching { scanner?.stopScan(scanCallback) }
        scanning = false
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val data = result.scanRecord?.getManufacturerSpecificData(COMPANY) ?: return
            val h = decode(data, result.rssi) ?: return
            // One report per sender per minute: a beacon repeats many times a second.
            val now = System.currentTimeMillis()
            val key = h.id + (if (h.cancel) "c" else "")
            if (now - (recent[key] ?: 0L) < 60_000L) return
            recent[key] = now
            _heard.tryEmit(h)
        }
        override fun onScanFailed(errorCode: Int) { MeshLog.w("sos scan error $errorCode"); scanning = false }
    }

    companion object {
        const val COMPANY = 0xFFFF
        val MAGIC = "FHS1".toByteArray()
        /** "FHS1" 4 + id 6 + flags 1 + battery 1 + lat 4 + lon 4 + ttl 1. Was 20, one short: every SOS crashed the app. */
        const val SIZE = 21
        /** Older senders never got the ttl byte out; accept what decode actually reads. */
        private const val MIN_SIZE = 20

        fun encode(id6: ByteArray, cancel: Boolean, hops: Int, battery: Int?, lat: Double?, lon: Double?, ttlMin: Int): ByteArray {
            val b = ByteBuffer.allocate(SIZE)
            b.put(MAGIC); b.put(id6, 0, 6)
            b.put(((if (cancel) 1 else 0) or ((hops.coerceIn(0, 3)) shl 1)).toByte())
            b.put((battery ?: 255).coerceIn(0, 255).toByte())
            b.putInt(lat?.let { (it * 1e6).toInt() } ?: Int.MIN_VALUE)
            b.putInt(lon?.let { (it * 1e6).toInt() } ?: Int.MIN_VALUE)
            b.put(ttlMin.coerceIn(0, 255).toByte())
            return b.array()
        }

        fun decode(data: ByteArray, rssi: Int): Heard? {
            if (data.size < MIN_SIZE || !data.copyOf(4).contentEquals(MAGIC)) return null
            val b = ByteBuffer.wrap(data)
            b.position(4)
            val id = ByteArray(6).also { b.get(it) }
            val flags = b.get().toInt() and 0xFF
            val bat = b.get().toInt() and 0xFF
            val lat = b.int; val lon = b.int
            return Heard(
                id = id.toHex(), cancel = flags and 1 != 0, hops = (flags shr 1) and 3,
                battery = bat.takeIf { it != 255 },
                lat = lat.takeIf { it != Int.MIN_VALUE }?.let { it / 1e6 }, lon = lon.takeIf { it != Int.MIN_VALUE }?.let { it / 1e6 },
                rssi = rssi, at = System.currentTimeMillis(),
            )
        }
    }
}
