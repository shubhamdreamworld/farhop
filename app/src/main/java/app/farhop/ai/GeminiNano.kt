package app.farhop.ai

import app.farhop.protocol.AiJob
import app.farhop.util.MeshLog
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

/**
 * Tier A: Gemini Nano, built into some phones (Pixel 9+, Motorola Edge 70 Pro, Galaxy S24+...)
 * through Android AICore and ML Kit's Prompt API. Nothing to download in Farhop. AICore only
 * serves the app on screen ("ErrorCode 30: Background usage is blocked").
 */
class GeminiNano : AiModel {
    override val tier = AiJob.TIER_BUILT_IN
    private var model: GenerativeModel? = null
    private val lock = Mutex()
    private val _status = MutableStateFlow(AiStatus.CHECKING)
    override val status: StateFlow<AiStatus> = _status
    override var modelName: String? = null
        private set

    suspend fun refresh() {
        val m = model ?: runCatching { Generation.getClient() }.getOrNull()?.also { model = it }
        if (m == null) { _status.value = AiStatus.UNAVAILABLE; return }
        val s = runCatching { m.checkStatus() }.getOrDefault(FeatureStatus.UNAVAILABLE)
        if (s == FeatureStatus.AVAILABLE && modelName == null) modelName = runCatching { m.getBaseModelName() }.getOrNull() ?: "gemini-nano"
        _status.value = when (s) {
            FeatureStatus.AVAILABLE -> AiStatus.READY
            FeatureStatus.DOWNLOADING -> AiStatus.DOWNLOADING
            // Farhop does not ask AICore to download Nano: on phones that support it, the system does.
            else -> AiStatus.UNAVAILABLE
        }
        MeshLog.d("Gemini Nano: status $s, model $modelName")
    }

    override suspend fun generate(prompt: AiPrompt): String = lock.withLock {
        val m = model ?: error("no on-device AI")
        val text = if (prompt.system.isBlank()) prompt.user else "${prompt.system}\n\n${prompt.user}"
        withTimeout(TIMEOUT_MS) { m.generateContent(text).candidates.firstOrNull()?.text?.trim() }
            ?.takeIf { it.isNotBlank() } ?: error("no answer")
    }

    private companion object {
        const val TIMEOUT_MS = 60_000L
    }
}
