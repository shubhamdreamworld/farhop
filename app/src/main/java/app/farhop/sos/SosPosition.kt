package app.farhop.sos

import java.util.Locale

/** How a position in a distress call is checked and shown: numbers anyone can read out on a radio. */
object SosPosition {
    data class P(val lat: Double, val lon: Double, val accuracyM: Int?)

    /** A usable position, or null (missing half, out of range, NaN). Accuracy outside 0..100 km is dropped, not the fix. */
    fun sane(lat: Double?, lon: Double?, accuracyM: Int?): P? {
        if (lat == null || lon == null || lat.isNaN() || lon.isNaN()) return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return P(lat, lon, accuracyM?.takeIf { it in 0..100_000 })
    }

    /** "30.97651, 76.53312": five decimals is about a metre, and the order is what maps expect. */
    fun coords(lat: Double, lon: Double): String = String.format(Locale.US, "%.5f, %.5f", lat, lon)

    /** "30.97651, 76.53312 · ±12 m · fix 3 min old" */
    fun describe(lat: Double, lon: Double, accuracyM: Int?, fixAt: Long?, now: Long): String = buildString {
        append(coords(lat, lon))
        accuracyM?.let { append(" · ±").append(it).append(" m") }
        fixAt?.let { append(" · fix ").append(age(now - it)) }
    }

    fun age(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return when {
            s < 60 -> "just now"
            s < 3600 -> "${s / 60} min old"
            s < 48 * 3600 -> "${s / 3600} h old"
            else -> "${s / 86400} days old"
        }
    }

    /**
     * `geo:` link any maps app opens (offline maps too: OsmAnd, Organic Maps, Google Maps with
     * downloaded areas); the pin carries [label]. No web address, so nothing needs the internet.
     */
    fun geoUri(lat: Double, lon: Double, label: String): String {
        val c = String.format(Locale.US, "%.6f,%.6f", lat, lon)
        val safe = label.filter { it.isLetterOrDigit() || it == ' ' }.trim().ifEmpty { "SOS" }
        return "geo:$c?q=$c(" + java.net.URLEncoder.encode(safe, "UTF-8").replace("+", "%20") + ")"
    }
}
