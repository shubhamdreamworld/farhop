package app.farhop.sos

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** A position fix from the phone's own GPS; no Google services, no network. */
class Locator(private val context: Context) {
    class Fix(val lat: Double, val lon: Double, val accuracyM: Int, val at: Long, val stale: Boolean)

    private val lm get() = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager

    fun permitted(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun enabled(): Boolean = lm?.let { runCatching { it.isLocationEnabled }.getOrDefault(false) } ?: false

    /** The best cached fix, if any, without waiting for the GPS. */
    @Suppress("MissingPermission")
    fun lastKnown(): Fix? {
        if (!permitted()) return null
        val m = lm ?: return null
        val best = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { p -> runCatching { m.getLastKnownLocation(p) }.getOrNull() }
            .maxByOrNull { it.time } ?: return null
        return best.toFix(stale = System.currentTimeMillis() - best.time > 2 * 60_000L)
    }

    /** Waits up to [timeoutMs] for a fresh fix; falls back to the last known one. */
    @Suppress("MissingPermission")
    suspend fun current(timeoutMs: Long = 15_000L): Fix? {
        if (!permitted() || !enabled()) return lastKnown()
        val m = lm ?: return lastKnown()
        val provider = when {
            runCatching { m.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false) -> LocationManager.GPS_PROVIDER
            runCatching { m.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false) -> LocationManager.NETWORK_PROVIDER
            else -> return lastKnown()
        }
        val fresh = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Location?> { cont ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val signal = CancellationSignal()
                    cont.invokeOnCancellation { signal.cancel() }
                    runCatching {
                        m.getCurrentLocation(provider, signal, ContextCompat.getMainExecutor(context)) { loc -> if (cont.isActive) cont.resume(loc) }
                    }.onFailure { if (cont.isActive) cont.resume(null) }
                } else {
                    val listener = object : LocationListener {
                        override fun onLocationChanged(location: Location) { if (cont.isActive) cont.resume(location) }
                        @Deprecated("Deprecated in Java") override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
                        override fun onProviderEnabled(provider: String) {}
                        override fun onProviderDisabled(provider: String) { if (cont.isActive) cont.resume(null) }
                    }
                    cont.invokeOnCancellation { runCatching { m.removeUpdates(listener) } }
                    @Suppress("DEPRECATION")
                    runCatching { m.requestSingleUpdate(provider, listener, Looper.getMainLooper()) }.onFailure { if (cont.isActive) cont.resume(null) }
                }
            }
        }
        return fresh?.toFix(stale = false) ?: lastKnown()
    }

    private fun Location.toFix(stale: Boolean) = Fix(latitude, longitude, if (hasAccuracy()) accuracy.toInt() else 999, time, stale)

    companion object {
        /** Great-circle distance in metres. */
        fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(lat2 - lat1); val dLon = Math.toRadians(lon2 - lon1)
            val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.sin(dLon / 2) * Math.sin(dLon / 2)
            return 2 * r * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
        }

        /** Initial bearing from point 1 to point 2, degrees clockwise from true north, 0..360. */
        fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2); val dl = Math.toRadians(lon2 - lon1)
            val y = Math.sin(dl) * Math.cos(p2)
            val x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl)
            return (Math.toDegrees(Math.atan2(y, x)) + 360.0) % 360.0
        }

        fun describeDistance(m: Double): String = when {
            m < 1000 -> "${m.toInt()} m"
            m < 10_000 -> String.format(java.util.Locale.US, "%.1f km", m / 1000)
            else -> "${(m / 1000).toInt()} km"
        }

        /** "ahead", "to your right", … for a bearing relative to where the phone points. */
        fun describeRelative(relDeg: Double): String {
            val d = ((relDeg % 360) + 360) % 360
            return when {
                d < 22.5 || d >= 337.5 -> "ahead"
                d < 67.5 -> "ahead, to your right"
                d < 112.5 -> "to your right"
                d < 157.5 -> "behind, to your right"
                d < 202.5 -> "behind you"
                d < 247.5 -> "behind, to your left"
                d < 292.5 -> "to your left"
                else -> "ahead, to your left"
            }
        }
    }
}
