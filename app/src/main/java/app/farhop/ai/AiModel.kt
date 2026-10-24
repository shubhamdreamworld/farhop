package app.farhop.ai

import app.farhop.protocol.AiJob
import kotlinx.coroutines.flow.StateFlow

/** Where an on-device model stands on this phone. */
enum class AiStatus { CHECKING, READY, NEEDS_DOWNLOAD, DOWNLOADING, UNAVAILABLE, OFF }

/**
 * One on-device model. Two kinds exist:
 *  - tier A, [AiJob.TIER_BUILT_IN]: Gemini Nano built into the phone (AICore), capability [MeshAi.CAP_BUILT_IN];
 *  - tier B, [AiJob.TIER_DOWNLOADED]: a small open model downloaded into Farhop, capability [MeshAi.CAP_DOWNLOADED].
 * A phone with neither (tier C) asks a friend's phone over the mesh.
 *
 * Both only ever run while Farhop is on screen ([MeshAi] makes sure): AICore refuses background
 * callers, and a downloaded model takes too much memory and battery to run unseen.
 */
interface AiModel {
    val tier: Int
    val status: StateFlow<AiStatus>
    /** A short model name for the answer's "translated by" line and the research log. */
    val modelName: String?
    /** Answers [prompt]; throws when the model fails. */
    suspend fun generate(prompt: AiPrompt): String
    /** Farhop left the screen: stop and free memory. */
    fun onBackground() {}
}

/** A prompt in two parts: small chat models follow a short system line best. */
data class AiPrompt(val system: String, val user: String)

object AiPrompts {
    /** The prompt for [job]. Only words this phone chose go in besides the text (targets are a fixed list). */
    fun forJob(job: AiJob): AiPrompt {
        val text = job.text.take(AiJob.MAX_TEXT)
        return when (job.task) {
            AiJob.TRANSLATE -> {
                val lang = when (job.target) { "Hindi" -> "Hindi, written in Devanagari script"; else -> "English" }
                AiPrompt(
                    "You are a translator. Translate the user's message into $lang. Keep names, numbers and times as they are. Reply with only the translation, nothing else.",
                    text,
                )
            }
            AiJob.EXPLAIN -> AiPrompt("Explain the user's message in simple words, in one or two sentences.", text)
            AiJob.SUMMARIZE -> AiPrompt("Summarize the user's messages in a few short sentences. Mention anything urgent first.", text)
            else -> AiPrompt("", text)
        }
    }

    /** Small models sometimes wrap the answer in quotes or a label; keep just the text. */
    fun clean(answer: String): String {
        var t = answer.trim().removeSuffix("<|im_end|>").removeSuffix("<end_of_turn>").trim()
        for (label in listOf("Translation:", "अनुवाद:", "Hindi:", "English:")) if (t.startsWith(label)) t = t.removePrefix(label).trim()
        if (t.length >= 2 && (t.first() == '"' && t.last() == '"' || t.first() == '“' && t.last() == '”')) t = t.substring(1, t.length - 1).trim()
        return t
    }
}
