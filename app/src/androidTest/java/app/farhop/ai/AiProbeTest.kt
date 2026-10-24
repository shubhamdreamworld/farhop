package app.farhop.ai

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith

/** Reports whether this phone's built-in Gemini Nano is usable from Farhop (log tag AIPROBE). */
@RunWith(AndroidJUnit4::class)
class AiProbeTest {
    @Test
    fun probe() = runBlocking {
        // AICore serves only foreground apps: put a Farhop screen on top first (the lock screen is enough).
        val screen = androidx.test.core.app.ActivityScenario.launch(app.farhop.MainActivity::class.java)
        kotlinx.coroutines.delay(2_000)
        val model = Generation.getClient()
        val status = runCatching { model.checkStatus() }.onFailure { Log.w("AIPROBE", "checkStatus failed: $it") }.getOrNull()
        val name = when (status) {
            FeatureStatus.AVAILABLE -> "AVAILABLE"; FeatureStatus.DOWNLOADABLE -> "DOWNLOADABLE"
            FeatureStatus.DOWNLOADING -> "DOWNLOADING"; FeatureStatus.UNAVAILABLE -> "UNAVAILABLE"; else -> "unknown ($status)"
        }
        Log.w("AIPROBE", "Gemini Nano status: $name")
        runCatching { Log.w("AIPROBE", "base model: ${model.getBaseModelName()}, token limit: ${model.getTokenLimit()}") }
        if (status == FeatureStatus.AVAILABLE) {
            val t0 = System.currentTimeMillis()
            val r = withTimeout(60_000) { model.generateContent("Translate to Hindi, reply with only the translation: Meet at the col at 4 pm, bring the rope.") }
            Log.w("AIPROBE", "answer in ${System.currentTimeMillis() - t0} ms: ${r.candidates.firstOrNull()?.text}")
        }
        model.close()
        screen.close()
    }
}
