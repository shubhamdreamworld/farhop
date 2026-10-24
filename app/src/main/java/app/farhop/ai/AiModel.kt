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

/** A prompt in two parts (small chat models follow a short system line best), and how long an answer may get. */
data class AiPrompt(val system: String, val user: String, val maxChars: Int = 4_000)

object AiPrompts {
    /** The prompt for [job]. Only words this phone chose go in besides the text (targets are a fixed list). */
    fun forJob(job: AiJob): AiPrompt {
        val text = job.text.take(AiJob.MAX_TEXT)
        return when (job.task) {
            AiJob.TRANSLATE -> {
                val lang = when (job.target) { "Hindi" -> "Hindi, written in Devanagari script"; else -> "English" }
                AiPrompt(
                    "You are a translation engine. You translate messages into $lang. Keep names, numbers and times as they are. Reply with only the translation, nothing else.",
                    "Translate into $lang:\n\n$text",
                    // A translation is about as long as the message; far longer means the model is looping.
                    maxChars = text.length * 5 + 80,
                )
            }
            AiJob.EXPLAIN -> AiPrompt("Explain the user's message in simple words, in one or two sentences.", text)
            AiJob.SUMMARIZE -> AiPrompt("Summarize the user's messages in a few short sentences. Mention anything urgent first.", text)
            else -> AiPrompt("", text)
        }
    }

    /** Small models sometimes wrap the answer in quotes, a label or a "Sure, here is…" line, or loop; keep just the text. */
    fun clean(answer: String): String {
        var t = trimRepeats(ByteLevel.repair(answer)).trim().removeSuffix("<|im_end|>").removeSuffix("<end_of_turn>").trim()
        val lines = t.lines().filter { it.isNotBlank() }
        if (lines.size > 1 && lines.first().trimEnd().endsWith(":")) t = lines.drop(1).joinToString("\n").trim()
        for (label in listOf("Translation:", "अनुवाद:", "Hindi:", "English:")) if (t.startsWith(label)) t = t.removePrefix(label).trim()
        if (t.length >= 2 && (t.first() == '"' && t.last() == '"' || t.first() == '“' && t.last() == '”')) t = t.substring(1, t.length - 1).trim()
        return t
    }
}

/**
 * A model stuck repeating the same few words ("ठीक है ठीक है ठीक है …") until it hits its limit:
 * keep one copy of a 2..40-character tail (with a letter in it) that repeats at least 3 times.
 */
fun trimRepeats(s: String): String {
    for (period in 2..40) {
        if (s.length < period * 3) break
        val unit = s.takeLast(period)
        if (unit.none { it.isLetter() }) continue
        var n = 0
        var end = s.length
        while (end >= period && s.regionMatches(end - period, unit, 0, period)) { n++; end -= period }
        if (n >= 3) return s.substring(0, end + period).trimEnd()
    }
    return s
}

/**
 * Some MediaPipe `.task` builds of Qwen hand back pieces of the byte-level BPE alphabet instead of
 * UTF-8 for non-Latin scripts ("Ġà¤ļ" for " च"), mixed with properly decoded text. Maps those
 * characters back to their bytes and decodes the whole as UTF-8. Text without them is untouched.
 */
object ByteLevel {
    private val byteOf: Map<Char, Int> = run {
        val bs = (('!'.code..'~'.code) + ('¡'.code..'¬'.code) + ('®'.code..'ÿ'.code)).toMutableList()
        val cs = bs.toMutableList()
        var n = 0
        for (b in 0..255) if (b !in bs) { bs += b; cs += 256 + n; n++ }
        bs.indices.associate { cs[it].toChar() to bs[it] }
    }

    /** True when [s] carries byte-level pieces: characters a translation never contains otherwise. */
    fun looksEncoded(s: String): Boolean = s.any { it.code in 0x100..0x143 } || Regex("à[¤¥][\u0080-\u00FF\u0100-\u0143]").containsMatchIn(s)

    fun repair(s: String): String {
        if (!looksEncoded(s) && '�' !in s) return s
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            val next = s.getOrNull(i + 1)
            val nb = next?.let { if (it.code in 0x80..0xBF) it.code else byteOf[it] }
            if (ch == '�' && nb != null && nb in 0x80..0xBF) {
                // The engine already turned a token holding the lead bytes E0 A4 / E0 A5 into "�":
                // keep the continuation byte as a placeholder and choose the Devanagari row below.
                out.write(String(Character.toChars(PLACEHOLDER + nb)).toByteArray(Charsets.UTF_8)); i += 2; continue
            }
            val bt = if (ch.code >= 0x80) byteOf[ch] else null
            if (bt != null) out.write(bt) else out.write(ch.toString().toByteArray(Charsets.UTF_8))
            i++
        }
        val text = String(out.toByteArray(), Charsets.UTF_8)
        val sb = StringBuilder()
        for ((k, c) in text.withIndex()) {
            if (c.code !in PLACEHOLDER + 0x80..PLACEHOLDER + 0xBF) { if (c != '�') sb.append(c); continue }
            val low = c.code - PLACEHOLDER - 0x80
            val prev = sb.lastOrNull()
            val atEnd = text.getOrNull(k + 1)?.let { it == '\n' } ?: true
            val consonantBefore = prev != null && (prev.code in 0x915..0x939 || prev.code in 0x958..0x95F || prev.code == 0x93C)
            sb.append(
                when {
                    // ी ु ू ृ … े ै ो ौ ् follow a consonant; ँ ं ः and the vowels अ … ऌ do not.
                    low <= 0x0D && consonantBefore -> (0x940 + low).toChar()
                    low == 0x24 && atEnd -> '।' // danda at the end, त elsewhere
                    else -> (0x900 + low).toChar()
                },
            )
        }
        return sb.toString()
    }

    /** Private-use characters standing for a Devanagari letter whose lead bytes were lost. */
    private const val PLACEHOLDER = 0xF000
}
