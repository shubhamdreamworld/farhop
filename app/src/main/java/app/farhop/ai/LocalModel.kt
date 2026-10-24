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
enum class LocalModelSpec(val label: String, val detail: String, val file: String, val url: String, val mb: Int, val licence: String) {
    QWEN_1_5B(
        "Qwen2.5 1.5B", "Better translations · needs about 2 GB of free memory",
        "qwen2.5-1.5b-instruct-q8.task",
        "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
        1524, "Apache-2.0",
    ),
    QWEN_0_5B(
        "Qwen2.5 0.5B", "A third of the size, about twice as fast, rougher translations",
        "qwen2.5-0.5b-instruct-q8.task",
        "https://huggingface.co/litert-community/Qwen2.5-0.5B-Instruct/resolve/main/Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
        521, "Apache-2.0",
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
    private fun fileOf(s: LocalModelSpec) = File(dir, s.file)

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
                        File(dir, "$name.part").renameTo(File(dir, name))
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
