package app.farhop.research

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Pure parts of research mode (no Android): pseudonyms and the ONE simulator trace. */
object ResearchFormat {
    /** The study key: every phone with the same study code derives the same one. */
    fun studyKey(code: String): ByteArray = MessageDigest.getInstance("SHA-256").digest("farhop-research-v1:$code".toByteArray())

    /** Pseudonym: first 12 bytes of HMAC-SHA256(study key, id), hex. */
    fun pseudonym(key: ByteArray, id: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(id.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
    }

    private val TIME = Regex("\"t\":(\\d+)")
    private val EVENT = Regex("\"e\":\"([a-z_]+)\"")
    private val PEER = Regex("\"peer\":\"([0-9a-f?]+)\"")
    private val AUTH = Regex("\"auth\":(true|false)")

    /**
     * ONE simulator external events ("StandardEventsReader"): "<seconds> CONN <a> <b> up|down".
     * This phone is host 0; peers are numbered in order of first appearance, and the map is
     * appended as a comment so traces from several phones can be merged by pseudonym.
     */
    fun oneTrace(lines: Sequence<String>, self: String?): String {
        val events = ArrayList<Triple<Long, String, Boolean>>()
        for (line in lines) {
            val e = EVENT.find(line)?.groupValues?.get(1) ?: continue
            if (e != "link_auth" && e != "link_down") continue
            val t = TIME.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: continue
            val peer = PEER.find(line)?.groupValues?.get(1) ?: continue
            when (e) {
                "link_auth" -> events += Triple(t, peer, true)
                "link_down" -> if (AUTH.find(line)?.groupValues?.get(1) == "true") events += Triple(t, peer, false)
            }
        }
        if (events.isEmpty()) return "# no authenticated links recorded yet\n"
        events.sortBy { it.first }
        val hosts = LinkedHashMap<String, Int>()
        self?.let { hosts[it] = 0 }
        if (self == null) hosts["self"] = 0
        fun host(id: String) = hosts.getOrPut(id) { hosts.size }
        val t0 = events.first().first
        val sb = StringBuilder("# Farhop research trace. Host 0 = this phone (${self ?: "unknown"}). Times in seconds from the first event.\n")
        for ((t, peer, up) in events) {
            sb.append("%.3f".format(java.util.Locale.ROOT, (t - t0) / 1000.0)).append(" CONN 0 ").append(host(peer)).append(if (up) " up" else " down").append('\n')
        }
        sb.append("# host map: ").append(hosts.entries.joinToString(", ") { "${it.value}=${it.key}" }).append('\n')
        return sb.toString()
    }
}
