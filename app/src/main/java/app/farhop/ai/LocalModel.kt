package app.farhop.ai

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import app.farhop.protocol.AiJob
import app.farhop.util.MeshLog
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Models Farhop can download for tier B, all from Google's `litert-community` on Hugging Face
 * (not gated, so a plain download works), in MediaPipe's `.task` format, Apache-2.0, ChatML prompts.
 *
 * Gemma 3 1B translates Hindi better, but it is gated on Hugging Face (a sign-in and accepting the
 * Gemma Terms of Use are needed to fetch it), so Farhop cannot download it by itself.
 */
enum class LocalModelSpec(val label: String, val detail: String, val file: String, val url: String, val mb: Int, val licence: String,
    /** The exact published file (Hugging Face's LFS size and SHA-256, checked 2026-10-25): imports and copies from friends must match. */
    val bytes: Long, val sha256: String,
) {
    QWEN_1_5B(
        "Qwen2.5 1.5B", "Better translations · needs about 2 GB of free memory",
        "qwen2.5-1.5b-instruct-q8.task",
        "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
        1524, "Apache-2.0",
        1_597_913_616L, "8d867a7c93a6acf2892f08e0174e2f6f351ad256b7e3cfb6d6cd9c89794b42e0",
    ),
    QWEN_0_5B(
        "Qwen2.5 0.5B", "A third of the size, about twice as fast, rougher translations",
        "qwen2.5-0.5b-instruct-q8.task",
        "https://huggingface.co/litert-community/Qwen2.5-0.5B-Instruct/resolve/main/Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
        521, "Apache-2.0",
        546_660_344L, "e608953f169aeb1bd7b9155fec2559825e08453fc209b84eda3a781ed0452fd2",
    );

    companion object {
        /**
         * Chosen on the OPPO CPH2251 (Android 13, 8 GB), five short field messages each way, 2026-10-25
         * (docs/research-mode.md, "On-device AI benchmark"): the 1.5B gets the gist of most messages
         * (warm median 4.4 s, slowest 11 s); the 0.5B is faster (median 2.9 s) but mostly wrong and
         * refuses or invents in Hindi to English. Quality first, and 4 s is fine for a field message.
         */
        val DEFAULT = QWEN_1_5B
        fun of(name: String?) = entries.firstOrNull { it.name == name } ?: DEFAULT
        /** The known model a file of [bytes] and [sha256] is, or null: Farhop installs nothing else. */
        fun identify(bytes: Long, sha256: String): LocalModelSpec? = entries.firstOrNull { it.bytes == bytes && it.sha256.equals(sha256, ignoreCase = true) }
        fun byName(name: String?): LocalModelSpec? = entries.firstOrNull { it.name == name }
    }
}

/**
 * Tier B: a small open model downloaded into Farhop once and run by Google's MediaPipe LLM
 * Inference engine on the phone's CPU, for phones without Gemini Nano. The download is the only
 * thing in Farhop that uses the internet, and only when the user taps Download.
 *
 * Memory: the model takes 0.6–2 GB of RAM while loaded, so it is closed [IDLE_UNLOAD_MS] after
 * the last answer and at once when Farhop leaves the screen; it never runs in the background.
 */
class LocalModel(context: Context, private val scope: CoroutineScope) : AiModel {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("local_ai", Context.MODE_PRIVATE)
    private val lock = Mutex()
    override val tier = AiJob.TIER_DOWNLOADED

    private val _status = MutableStateFlow(AiStatus.CHECKING)
    override val status: StateFlow<AiStatus> = _status
    private val _progress = MutableStateFlow(0f)
    /** Download progress 0..1 while [status] is DOWNLOADING. */
    val progress: StateFlow<Float> = _progress
    private val _spec = MutableStateFlow(LocalModelSpec.of(prefs.getString(KEY_MODEL, null)))
    val spec: StateFlow<LocalModelSpec> = _spec
    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, true))
    /** "Use the downloaded model": on by default once one is downloaded. */
    val enabled: StateFlow<Boolean> = _enabled
    private val _loaded = MutableStateFlow(false)
    /** True while the model is in memory. */
    val loaded: StateFlow<Boolean> = _loaded

    override val modelName: String get() = _spec.value.label

    private var llm: LlmInference? = null
    private var idleJob: Job? = null
    private var running: Job? = null

    private val dir get() = File(app.getExternalFilesDir(null), "models").apply { mkdirs() }
    /** Where [s] lives once installed (the share sender reads it from here). */
    fun fileOf(s: LocalModelSpec) = File(dir, s.file)

    init { refresh() }

    /** Size on the phone in MB (0 = not downloaded). */
    fun sizeMb(s: LocalModelSpec): Long = fileOf(s).let { if (it.exists()) it.length() / 1_048_576 else 0 }
    fun downloaded(s: LocalModelSpec) = fileOf(s).length() > MIN_MODEL_BYTES

    fun refresh() {
        scope.launch {
            val s = _spec.value
            _status.value = when {
                prefs.getLong(KEY_DOWNLOAD, -1) >= 0 -> { watchDownload(); AiStatus.DOWNLOADING }
                !downloaded(s) -> AiStatus.NEEDS_DOWNLOAD
                !_enabled.value -> AiStatus.OFF
                else -> AiStatus.READY
            }
        }
    }

    fun choose(s: LocalModelSpec) {
        if (s == _spec.value) return
        _spec.value = s
        prefs.edit { putString(KEY_MODEL, s.name) }
        scope.launch { unload(); refresh() }
    }

    fun setEnabled(on: Boolean) {
        _enabled.value = on
        prefs.edit { putBoolean(KEY_ENABLED, on) }
        if (!on) scope.launch { unload() }
        refresh()
    }

    /** Downloads the chosen model with Android's download manager (resumes by itself, shows a notification). */
    fun download() {
        if (prefs.getLong(KEY_DOWNLOAD, -1) >= 0) return
        val s = _spec.value
        val req = DownloadManager.Request(Uri.parse(s.url))
            .setTitle("Farhop AI model")
            .setDescription("${s.label} · ${s.mb} MB · one-time download, then it works offline")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationUri(Uri.fromFile(File(dir, "${s.file}.part")))
        val id = runCatching { app.getSystemService(DownloadManager::class.java).enqueue(req) }
            .onFailure { MeshLog.w("model download could not start", it) }.getOrNull() ?: return
        prefs.edit { putLong(KEY_DOWNLOAD, id); putString(KEY_DOWNLOAD_FILE, s.file) }
        _progress.value = 0f
        _status.value = AiStatus.DOWNLOADING
        watchDownload()
    }

    fun cancelDownload() {
        val id = prefs.getLong(KEY_DOWNLOAD, -1)
        if (id >= 0) runCatching { app.getSystemService(DownloadManager::class.java).remove(id) }
        prefs.edit { remove(KEY_DOWNLOAD) }
        refresh()
    }

    fun delete(s: LocalModelSpec = _spec.value) {
        scope.launch {
            if (s == _spec.value) unload()
            withContext(Dispatchers.IO) { fileOf(s).delete(); File(dir, "${s.file}.part").delete() }
            refresh()
        }
    }

    // ---- installing without the internet: a file the user picks, or a friend's copy -------------

    private val _installing = MutableStateFlow<Float?>(null)
    /** 0..1 while a picked file is being copied in and checked; null otherwise. */
    val installing: StateFlow<Float?> = _installing

    /** Why an import or a copy was refused, in words for the screen. */
    class Refused(message: String) : Exception(message)

    /**
     * Copies [input] into the models folder while hashing it, and keeps it only if it is exactly
     * one of the known files ([LocalModelSpec.identify]) — and [expected], when given. Anything else
     * is deleted. [total] (when known) drives [onProgress] 0..1.
     */
    suspend fun install(input: java.io.InputStream, total: Long, expected: LocalModelSpec? = null, onProgress: (Float) -> Unit = {}): LocalModelSpec = withContext(Dispatchers.IO) {
        val tmp = File(dir, "incoming-${System.nanoTime()}.part")
        try {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            var n = 0L
            val limit = LocalModelSpec.entries.maxOf { it.bytes }
            input.use { ins ->
                tmp.outputStream().buffered(1 shl 20).use { out ->
                    val buf = ByteArray(1 shl 20)
                    var lastShown = -1
                    while (true) {
                        val r = ins.read(buf)
                        if (r < 0) break
                        n += r
                        if (n > limit) throw Refused("This is not one of Farhop's models (too big).")
                        md.update(buf, 0, r); out.write(buf, 0, r)
                        if (total > 0) { val pct = (n * 100 / total).toInt(); if (pct != lastShown) { lastShown = pct; onProgress(n.toFloat() / total) } }
                    }
                }
            }
            val hex = md.digest().joinToString("") { "%02x".format(it) }
            val spec = LocalModelSpec.identify(n, hex)
                ?: throw Refused("This file is not one of Farhop's models (${n / 1_048_576} MB, a different checksum). Only ${LocalModelSpec.entries.joinToString(" or ") { it.label }} can be added.")
            if (expected != null && spec != expected) throw Refused("Expected ${expected.label}, got ${spec.label}.")
            if (spec == _spec.value) unload()
            val dest = fileOf(spec)
            dest.delete()
            check(tmp.renameTo(dest)) { "could not move the model into place" }
            MeshLog.d("model installed without download: ${spec.label} (${n / 1_048_576} MB, SHA-256 checked)")
            spec
        } finally {
            tmp.delete()
            refresh()
        }
    }

    /** Settings → "Import model file": a `.task` file the user picked (from a USB stick, a card, a file a friend sent). */
    suspend fun importFrom(uri: Uri): Result<LocalModelSpec> = runCatching {
        val cr = app.contentResolver
        val total = runCatching { cr.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull() ?: -1L
        if (total > 0 && LocalModelSpec.entries.none { it.bytes == total }) throw Refused("This file is not one of Farhop's models (${total / 1_048_576} MB). Only ${LocalModelSpec.entries.joinToString(" or ") { "${it.label} (${it.mb} MB)" }} can be added.")
        val input = cr.openInputStream(uri) ?: throw Refused("Could not open that file.")
        _installing.value = 0f
        try {
            install(input, total) { _installing.value = it }.also { choose(it) }
        } finally { _installing.value = null }
    }

    @Volatile private var watching = false
    private fun watchDownload() {
        if (watching) return
        watching = true
        scope.launch(Dispatchers.IO) {
            val dm = app.getSystemService(DownloadManager::class.java)
            try {
                while (true) {
                    val id = prefs.getLong(KEY_DOWNLOAD, -1)
                    if (id < 0) break
                    val row = runCatching {
                        dm.query(DownloadManager.Query().setFilterById(id))?.use { c ->
                            if (!c.moveToFirst()) null else Triple(
                                c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                                c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                                c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)).coerceAtLeast(1),
                            )
                        }
                    }.getOrNull()
                    val (st, done, total) = row ?: Triple(DownloadManager.STATUS_FAILED, 0L, 1L)
                    _progress.value = done.toFloat() / total
                    if (st == DownloadManager.STATUS_SUCCESSFUL) {
                        val name = prefs.getString(KEY_DOWNLOAD_FILE, null) ?: _spec.value.file
                        val part = File(dir, "$name.part")
                        val want = LocalModelSpec.entries.firstOrNull { it.file == name }
                        // The same check as an import or a friend's copy: only the published file is kept.
                        if (want != null && (part.length() != want.bytes || !sha256Hex(part).equals(want.sha256, true))) {
                            MeshLog.w("model download does not match the published file; deleted")
                            part.delete()
                        } else part.renameTo(File(dir, name))
                        prefs.edit { remove(KEY_DOWNLOAD) }
                        MeshLog.d("model downloaded: $name (${File(dir, name).length() / 1_048_576} MB)")
                        break
                    }
                    if (st == DownloadManager.STATUS_FAILED) {
                        MeshLog.w("model download failed")
                        prefs.edit { remove(KEY_DOWNLOAD) }
                        break
                    }
                    delay(1_000)
                }
            } finally {
                watching = false
                refresh()
            }
        }
    }

    // ---- running ----------------------------------------------------------------------------

    override suspend fun generate(prompt: AiPrompt): String {
        idleJob?.cancel()
        try {
            return lock.withLock {
                running = kotlinx.coroutines.currentCoroutineContext()[Job]
                withContext(Dispatchers.IO) {
                    val s = _spec.value
                    check(downloaded(s)) { "model not downloaded" }
                    val engine = llm ?: LlmInference.createFromOptions(
                        app,
                        LlmInference.LlmInferenceOptions.builder()
                            .setModelPath(fileOf(s).absolutePath)
                            .setMaxTokens(MAX_TOKENS)
                            .setMaxTopK(TOP_K)
                            .build(),
                    ).also { llm = it; _loaded.value = true }
                    // Qwen's chat format.
                    val text = "<|im_start|>system\n${prompt.system}<|im_end|>\n<|im_start|>user\n${prompt.user}<|im_end|>\n<|im_start|>assistant\n"
                    val session = LlmInferenceSession.createFromOptions(
                        engine,
                        // Translation wants the likeliest words, not creative ones.
                        LlmInferenceSession.LlmInferenceSessionOptions.builder().setTopK(1).build(),
                    )
                    val sb = StringBuilder()
                    var future: java.util.concurrent.Future<String>? = null
                    try {
                        session.addQueryChunk(text)
                        withTimeout(TIMEOUT_MS) {
                            suspendCancellableCoroutine { cont ->
                                val f = session.generateResponseAsync { partial, done ->
                                    val len = synchronized(sb) { sb.append(partial); sb.length }
                                    // Far longer than a translation can be: the model is looping. Keep what came, stop it.
                                    if (len > prompt.maxChars && !done && cont.isActive) { runCatching { session.cancelGenerateResponseAsync() }; cont.resume(Unit) }
                                    else if (done && cont.isActive) cont.resume(Unit)
                                }
                                future = f
                                f.addListener({ runCatching { f.get() }.exceptionOrNull()?.let { if (cont.isActive) cont.resumeWithException(it) } }, Runnable::run)
                                cont.invokeOnCancellation { runCatching { session.cancelGenerateResponseAsync() } }
                            }
                        }
                    } finally {
                        // A stopped answer: let the engine finish stopping before the session goes.
                        runCatching { future?.get(10, java.util.concurrent.TimeUnit.SECONDS) }
                        runCatching { session.close() }
                    }
                    synchronized(sb) { sb.toString() }.takeIf { it.isNotBlank() } ?: error("no answer")
                }
            }
        } finally {
            running = null
            scheduleIdleUnload()
        }
    }

    private fun scheduleIdleUnload() {
        idleJob?.cancel()
        idleJob = scope.launch { delay(IDLE_UNLOAD_MS); unload() }
    }

    private suspend fun unload() = lock.withLock {
        withContext(Dispatchers.IO) { runCatching { llm?.close() }; llm = null }
        if (_loaded.value) MeshLog.d("local model unloaded")
        _loaded.value = false
    }

    /** Farhop left the screen: stop any answer and free the memory now. */
    override fun onBackground() {
        running?.cancel()
        idleJob?.cancel()
        scope.launch { unload() }
    }

    companion object {
        /** A finished model file is at least this big (a broken download is smaller). */
        const val MIN_MODEL_BYTES = 100_000_000L
        /** The model leaves memory this long after the last answer. */
        const val IDLE_UNLOAD_MS = 60_000L
        /** Prompt plus answer: a 2,000-character message and its translation fit (the model file allows 1,280). */
        private const val MAX_TOKENS = 1280
        private const val TOP_K = 40
        private const val TIMEOUT_MS = 120_000L
        private const val KEY_MODEL = "model"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_DOWNLOAD = "download_id"
        private const val KEY_DOWNLOAD_FILE = "download_file"
    }
}

/** SHA-256 of a file, lower-case hex (a 1.5 GB model takes about ten seconds on a mid-range phone). */
fun sha256Hex(f: File): String {
    val md = java.security.MessageDigest.getInstance("SHA-256")
    f.inputStream().use { ins -> val buf = ByteArray(1 shl 20); while (true) { val r = ins.read(buf); if (r < 0) break; md.update(buf, 0, r) } }
    return md.digest().joinToString("") { "%02x".format(it) }
}
