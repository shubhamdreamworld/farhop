package app.farhop.research

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import app.farhop.BuildConfig
import app.farhop.transport.WifiAwareTransport
import app.farhop.util.MeshLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Research mode: an opt-in, on-device log of how the mesh behaves, for studying routing,
 * battery and contact patterns on real phones (see docs/research-mode.md).
 *
 * What it records: link up/down and duration, scan windows, bundle creation, hand-offs,
 * receptions, deliveries, delivery receipts, battery and screen state.
 * What it never records: message text, media, names, keys, location, raw ids.
 *
 * Every id (node, endpoint, bundle) is replaced by HMAC-SHA256(study key, id), truncated.
 * Phones that enter the same study code get the same pseudonyms, so their logs can be
 * merged into one trace; anyone without the code cannot map a pseudonym back to a phone.
 *
 * Nothing leaves the phone except through [export], which the user starts and shares.
 * Disabled = every call returns immediately.
 */
class ResearchLog(context: Context, private val scope: CoroutineScope) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("research", Context.MODE_PRIVATE)
    private val dir = File(app.filesDir, "research").apply { mkdirs() }
    private val lines = Channel<String>(capacity = 4096)

    @Volatile private var key: ByteArray? = null

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    val enabled: StateFlow<Boolean> = _enabled
    private val _studyCode = MutableStateFlow(prefs.getString(KEY_STUDY, null) ?: newStudyCode().also { prefs.edit { putString(KEY_STUDY, it) } })
    val studyCode: StateFlow<String> = _studyCode
    private val _stats = MutableStateFlow(Stats(0, 0))
    val stats: StateFlow<Stats> = _stats

    data class Stats(val events: Long, val bytes: Long)

    init {
        key = deriveKey(_studyCode.value)
        scope.launch(Dispatchers.IO) {
            refreshStats()
            for (first in lines) {
                runCatching {
                    // Drain whatever else is queued, then write in one go.
                    val batch = StringBuilder(first).append('\n')
                    var n = 1
                    while (true) { val next = lines.tryReceive().getOrNull() ?: break; batch.append(next).append('\n'); n++ }
                    File(dir, "events-${day()}.ndjson").appendText(batch.toString())
                    // Running totals; a full recount only after old files were trimmed.
                    _stats.value = Stats(_stats.value.events + n, _stats.value.bytes + batch.length)
                    if (trim()) refreshStats()
                }.onFailure { MeshLog.w("research log write failed", it) }
            }
        }
        if (_enabled.value) session("start")
    }

    // ---- switches -------------------------------------------------------------------------

    fun setEnabled(on: Boolean) {
        if (on == _enabled.value) return
        if (!on) session("stop")
        _enabled.value = on
        prefs.edit { putBoolean(KEY_ENABLED, on) }
        if (on) session("start")
    }

    /** Phones that share a study code get matching pseudonyms. Changing it starts a new pseudonym space. */
    fun setStudyCode(code: String) {
        val c = code.trim().uppercase(Locale.ROOT).filter { it.isLetterOrDigit() || it == '-' }.take(32)
        if (c.length < 4) return
        _studyCode.value = c
        key = deriveKey(c)
        prefs.edit { putString(KEY_STUDY, c) }
        if (_enabled.value) session("study_changed")
    }

    fun deleteAll() {
        scope.launch(Dispatchers.IO) {
            dir.listFiles()?.forEach { it.delete() }
            refreshStats()
        }
    }

    // ---- events (all cheap no-ops when off) ------------------------------------------------

    fun session(what: String) = log("session") {
        put("what", what)
        put("app", BuildConfig.VERSION_NAME)
        put("sdk", Build.VERSION.SDK_INT)
        put("model", Build.MODEL)
    }

    /** The local node's own pseudonym, so merged traces know which node wrote which file. */
    fun self(nodeId: String) = log("self") { put("node", p(nodeId)) }

    fun linkUp(endpointId: String) = log("link_up") { put("ep", p(endpointId)); put("medium", medium(endpointId)) }

    fun linkAuth(endpointId: String, peerNodeId: String, friend: Boolean, sinceUpMs: Long) = log("link_auth") {
        put("ep", p(endpointId)); put("peer", p(peerNodeId)); put("friend", friend); put("handshake_ms", sinceUpMs)
    }

    fun linkAnonymous(endpointId: String) = log("link_anon") { put("ep", p(endpointId)) }

    fun linkDown(endpointId: String, peerNodeId: String?, durationMs: Long, sent: Int, received: Int, authenticated: Boolean) = log("link_down") {
        put("ep", p(endpointId)); peerNodeId?.let { put("peer", p(it)) }
        put("dur_ms", durationMs); put("sent", sent); put("recv", received); put("auth", authenticated)
    }

    fun found() = log("found") {}

    /** End of a duty-cycle scan: did it find anyone, after how long unseen (previous rest + scan)? */
    fun scanResult(found: Boolean, exposureMs: Long?, learned: Boolean) = log("scan_result") {
        put("found", found); exposureMs?.let { put("exposure_ms", it) }; put("learned", learned)
    }

    fun scanWindow(tier: String, onMs: Long, offMs: Long, continuous: Boolean, advertiseOnly: Boolean, emptyCycles: Int, learnedArm: Int? = null) = log("scan") {
        learnedArm?.let { put("arm", it) }
        put("tier", tier); put("on_ms", onMs); put("off_ms", offMs); put("cont", continuous); put("adv_only", advertiseOnly); put("empty", emptyCycles)
    }

    fun power(batteryPercent: Int, charging: Boolean, screenOn: Boolean, foreground: Boolean) {
        val now = System.currentTimeMillis()
        val sig = "$batteryPercent|$charging|$screenOn|$foreground"
        // At most one sample a minute unless something other than the percentage changed.
        if (sig == lastPower) return
        if (sig.substringAfter('|') == lastPower.substringAfter('|') && now - lastPowerAt < 60_000) return
        lastPower = sig; lastPowerAt = now
        log("power") { put("batt", batteryPercent); put("chg", charging); put("screen", screenOn); put("fg", foreground) }
    }
    @Volatile private var lastPower = ""
    @Volatile private var lastPowerAt = 0L

    fun bundleCreated(bundleId: String, dstNodeId: String, kind: Int, size: Int, copies: Int, ttlMs: Long, maxHops: Int) = log("created") {
        put("b", p(bundleId)); put("dst", p(dstNodeId)); put("kind", kind); put("size", size); put("copies", copies); put("ttl_ms", ttlMs); put("max_hops", maxHops)
    }

    fun handoff(bundleId: String, peerKey: String, toDestination: Boolean, copiesGiven: Int, hops: Int, confirmed: Boolean) = log("handoff") {
        put("b", p(bundleId)); put("peer", p(peerKey)); put("to_dst", toDestination); put("copies", copiesGiven); put("hops", hops); put("radio_ok", confirmed)
    }

    fun received(bundleId: String, fromPeerKey: String, hops: Int, kind: Int, size: Int, forMe: Boolean, duplicate: Boolean, carried: Boolean) = log("received") {
        put("b", p(bundleId)); put("from", p(fromPeerKey)); put("hops", hops); put("kind", kind); put("size", size)
        put("for_me", forMe); put("dup", duplicate); put("carried", carried)
    }

    fun delivered(bundleId: String, srcNodeId: String, hops: Int, createdAt: Long) = log("delivered") {
        put("b", p(bundleId)); put("src", p(srcNodeId)); put("hops", hops); put("delay_ms", System.currentTimeMillis() - createdAt)
    }

    fun acked(bundleId: String, hops: Int?, createdAt: Long?) = log("acked") {
        put("b", p(bundleId)); hops?.let { put("hops", it) }; createdAt?.let { put("delay_ms", System.currentTimeMillis() - it) }
    }

    fun dropped(bundleId: String, reason: String) = log("dropped") { put("b", p(bundleId)); put("why", reason) }

    /**
     * An AI job this phone asked for. [helperNodeId] null = run on this phone. [tier]: 1 built-in
     * model (Gemini Nano), 2 downloaded model, of this phone or of the helper as announced.
     * Never the text, the language pair is enough.
     */
    fun aiRequest(jobId: String, task: Int, target: String?, chars: Int, helperNodeId: String?, tier: Int) = log("ai_request") {
        put("job", p(jobId)); put("task", task); target?.let { put("to_lang", it) }; put("chars", chars)
        put("local", helperNodeId == null); helperNodeId?.let { put("helper", p(it)) }; put("tier", tier)
    }

    /** Its answer: total latency [ms] as this phone saw it; the helper's own run and wait times when remote. */
    fun aiResponse(jobId: String, helperNodeId: String?, ok: Boolean, error: String?, ms: Long, model: String?, tier: Int?, helperMs: Long?, waitedMs: Long?) = log("ai_response") {
        put("job", p(jobId)); put("local", helperNodeId == null); helperNodeId?.let { put("helper", p(it)) }
        put("ok", ok); error?.let { put("err", errorCode(it)) }; put("ms", ms)
        model?.let { put("model", it) }; tier?.let { put("tier", it) }; helperMs?.let { put("helper_ms", it) }; waitedMs?.let { put("waited_ms", it) }
    }

    /** This phone answered a friend's job (or could not): run time and how long it waited for the screen. */
    fun aiServed(jobId: String, friendNodeId: String, ok: Boolean, error: String?, ms: Long?, waitedMs: Long, model: String?, tier: Int?) = log("ai_served") {
        put("job", p(jobId)); put("from", p(friendNodeId)); put("ok", ok); error?.let { put("err", errorCode(it)) }
        ms?.let { put("ms", it) }; put("waited_ms", waitedMs); model?.let { put("model", it) }; tier?.let { put("tier", it) }
    }

    /** Error texts reduced to a fixed code: nothing a model or a peer wrote reaches the log. */
    private fun errorCode(e: String): String = when (e) {
        "busy" -> "busy"; "no on-device AI" -> "no_ai"; "not sharing AI" -> "not_sharing"; "Farhop not on screen" -> "background"
        "took too long" -> "timeout"; "no answer" -> "empty"; "expired" -> "expired"; else -> "failed"
    }

    // ---- export ---------------------------------------------------------------------------

    /**
     * Writes a zip with the raw events, a connection trace in the ONE simulator's
     * StandardEventsReader format, metadata and a README. Returns the file, for sharing.
     */
    suspend fun export(selfNodeId: String?): File = withContext(Dispatchers.IO) {
        val out = File(app.cacheDir, "research").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(Date())
        val zip = File(out, "farhop-research-$stamp.zip")
        val files = dir.listFiles { f -> f.name.endsWith(".ndjson") }?.sortedBy { it.name }.orEmpty()
        val me = selfNodeId?.let { p(it) }
        ZipOutputStream(zip.outputStream().buffered()).use { z ->
            for (f in files) { z.putNextEntry(ZipEntry("events/${f.name}")); f.inputStream().use { it.copyTo(z) }; z.closeEntry() }
            val trace = files.asSequence().flatMap { it.readLines().asSequence() }
            z.putNextEntry(ZipEntry("one_connections.txt")); z.write(ResearchFormat.oneTrace(trace, me).toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("metadata.json")); z.write(metadata(me, files).toString(2).toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("README.txt")); z.write(README.toByteArray()); z.closeEntry()
        }
        zip
    }

    private fun metadata(me: String?, files: List<File>) = JSONObject().apply {
        put("schema", SCHEMA_VERSION)
        put("app_version", BuildConfig.VERSION_NAME)
        put("android_sdk", Build.VERSION.SDK_INT)
        put("device_model", Build.MODEL)
        put("self", me ?: JSONObject.NULL)
        put("study_code_fingerprint", sha256("farhop-study-fp:" + _studyCode.value).take(8))
        put("exported_at_utc", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date()))
        put("files", files.size)
        put("events", _stats.value.events)
    }

    // ---- plumbing ---------------------------------------------------------------------------

    private inline fun log(event: String, fill: JSONObject.() -> Unit) {
        if (!_enabled.value) return
        val o = JSONObject()
        o.put("t", System.currentTimeMillis())
        o.put("e", event)
        runCatching { o.fill() }
        lines.trySend(o.toString())
    }

    private fun p(id: String): String = key?.let { ResearchFormat.pseudonym(it, id) } ?: "?"

    private fun medium(endpointId: String) = if (endpointId.startsWith(WifiAwareTransport.PREFIX)) "wifi_aware" else "nearby"

    private fun deriveKey(code: String) = ResearchFormat.studyKey(code)

    private fun sha256(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun day() = SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(Date())

    /** Oldest day files go first once the log passes the cap. */
    private fun trim(): Boolean {
        if (_stats.value.bytes < MAX_BYTES) return false
        val files = dir.listFiles()?.sortedBy { it.name } ?: return false
        var total = files.sumOf { it.length() }
        var removed = false
        for (f in files) { if (total <= MAX_BYTES) break; total -= f.length(); f.delete(); removed = true }
        return removed
    }

    private fun refreshStats() {
        val files = dir.listFiles()?.filter { it.name.endsWith(".ndjson") }.orEmpty()
        val bytes = files.sumOf { it.length() }
        // Counting lines is cheap at this size (a few MB) and only runs after writes.
        val events = files.sumOf { f -> f.useLines { it.count() }.toLong() }
        _stats.value = Stats(events, bytes)
    }

    private fun newStudyCode(): String {
        val alphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
        val r = java.security.SecureRandom()
        return (1..8).map { alphabet[r.nextInt(alphabet.length)] }.joinToString("").let { it.take(4) + "-" + it.drop(4) }
    }

    companion object {
        private const val KEY_ENABLED = "enabled"
        private const val KEY_STUDY = "study"
        private const val MAX_BYTES = 64L * 1024 * 1024
        const val SCHEMA_VERSION = 1

        private val README = """
            Farhop research export (schema $SCHEMA_VERSION)

            events/*.ndjson   one JSON object per line: {"t": epoch ms (phone clock), "e": event, ...}
              session    start / stop / study_changed, app version, Android SDK, device model
              self       this phone's pseudonym
              link_up    a radio link opened (ep = endpoint pseudonym, medium = nearby | wifi_aware)
              link_auth  the link authenticated as a Farhop node (peer, friend, handshake_ms)
              link_anon  a relay-only link (no identities revealed)
              link_down  a link closed (dur_ms, sent, recv bundles, auth)
              found      discovery saw an endpoint
              scan       a duty-cycle window (tier, on_ms, off_ms, cont, adv_only, empty cycles, arm = smart-scan choice)
              scan_result  end of a scan: found anyone, exposure_ms (previous rest + scan), learned or fixed policy
              power      battery %, charging, screen on, app in foreground (at most 1/min)
              created    this phone created a bundle (dst, kind, size bytes, copies, ttl_ms, max_hops)
              handoff    a bundle went to a peer (to_dst, copies given, hops, radio_ok)
              received   a bundle arrived (from, hops, kind, size, for_me, dup, carried)
              delivered  a bundle for this phone was opened (src, hops, delay_ms since creation)
              acked      the recipient's signed receipt for our bundle arrived (hops, delay_ms)
              dropped    a held bundle was evicted (why)
              ai_request   an AI job this phone asked for (job, task, to_lang, chars, local or helper, tier 1 built-in / 2 downloaded)
              ai_response  its answer (job, ok, err code, ms end to end, model, tier, helper_ms run time on the helper, waited_ms for its screen)
              ai_served    a friend's job this phone answered (job, from, ok, err, ms, waited_ms, model, tier)

            Ids are HMAC-SHA256(study key, id) truncated to 12 bytes. Phones using the same study
            code share the pseudonym space, so files from several phones can be merged.
            No message content, names, keys or locations are recorded.

            one_connections.txt   connection up/down events in the ONE simulator's
              StandardEventsReader format (this phone = host 0). Merge files from all phones
              in a study by mapping the pseudonyms in the "# host map" line.

            Clocks are each phone's wall clock; align traces using shared link_auth/link_down pairs.
        """.trimIndent()
    }
}
