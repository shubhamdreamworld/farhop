package app.farhop.ai

import app.farhop.mesh.LinkInfo
import app.farhop.mesh.MeshEngine
import app.farhop.protocol.AiJob
import app.farhop.protocol.BundleKind
import app.farhop.research.ResearchLog
import app.farhop.security.Crypto
import app.farhop.util.toHex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** What the chat shows under a message the user asked the AI about. */
sealed interface AiNote {
    /** Running on this phone ([helperName] null) or asked of [helperName]'s phone, which answers once Farhop is open there. */
    data class Working(val helperName: String?, val target: String?) : AiNote
    /** [byName] null = this phone. [ms]: end to end, as this phone saw it. */
    data class Done(val text: String, val byName: String?, val model: String?, val tier: Int?, val ms: Long) : AiNote
    data class Failed(val reason: String) : AiNote
}

/** Who would answer a job right now. */
sealed interface AiRoute {
    data object Here : AiRoute
    data class Friend(val nodeId: String, val name: String, val tier: Int) : AiRoute
    data object Nobody : AiRoute
}

/**
 * Asking for an AI job, in this order: Gemini Nano on this phone (tier A), a model downloaded
 * into Farhop on this phone (tier B), then a linked mutual friend whose phone announced
 * [MeshAi.CAP_BUILT_IN] or [MeshAi.CAP_DOWNLOADED] (inference as a mesh service, tier C asks).
 *
 * Results are kept in memory by message id ([notes]) for this run of the app (v1).
 */
class AiRequester(
    private val scope: CoroutineScope,
    private val engine: MeshEngine,
    private val ai: MeshAi,
    private val research: ResearchLog?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _notes = MutableStateFlow<Map<String, AiNote>>(emptyMap())
    val notes: StateFlow<Map<String, AiNote>> = _notes

    private class InFlight(val messageId: String, val helperId: String, val helperName: String, val at: Long)
    private val inFlight = ConcurrentHashMap<String, InFlight>()

    init {
        scope.launch { engine.aiResponses.collect { (from, job) -> onAnswer(from, job) } }
    }

    fun route(links: Collection<LinkInfo> = engine.links.value.values): AiRoute =
        if (ai.canRunHere) AiRoute.Here else pickHelper(links)?.let { AiRoute.Friend(it.nodeId!!, it.peerName ?: "a friend", MeshAi.tierOf(it.peerCaps)) } ?: AiRoute.Nobody

    /** Translates message [messageId] into [target] ("Hindi" or "English"); the answer appears in [notes]. */
    suspend fun translate(messageId: String, text: String, target: String) = ask(messageId, AiJob.TRANSLATE, text, target)

    suspend fun ask(messageId: String, task: Int, text: String, target: String? = null): AiNote {
        val job = AiJob(Crypto.randomBytes(8), task, text.take(AiJob.MAX_TEXT), target)
        val jobId = job.id.toHex()
        val t0 = clock()
        when (val r = route()) {
            AiRoute.Here -> {
                val tier = ai.best()?.tier ?: 0
                set(messageId, AiNote.Working(null, target))
                research?.aiRequest(jobId, task, target, job.text.length, null, tier)
                val a = ai.runLocal(job)
                val ms = clock() - t0
                research?.aiResponse(jobId, null, a.result != null, a.error, ms, a.model, a.tier, null, null)
                return set(messageId, a.result?.let { AiNote.Done(it, null, a.model, a.tier, ms) } ?: AiNote.Failed(a.error ?: "failed"))
            }
            is AiRoute.Friend -> {
                if (!engine.sendAi(r.nodeId, BundleKind.AI_REQUEST, job)) return set(messageId, AiNote.Failed("could not send the request"))
                inFlight[jobId] = InFlight(messageId, r.nodeId, r.name, t0)
                research?.aiRequest(jobId, task, target, job.text.length, r.nodeId, r.tier)
                val note = set(messageId, AiNote.Working(r.name, target))
                // The request lives as long as its bundle; after that no answer can come.
                scope.launch {
                    delay(MeshEngine.AI_TTL_MS)
                    inFlight.remove(jobId)?.let { f ->
                        research?.aiResponse(jobId, f.helperId, false, "expired", clock() - f.at, null, null, null, null)
                        set(f.messageId, AiNote.Failed("no answer from ${f.helperName}'s phone"))
                    }
                }
                return note
            }
            AiRoute.Nobody -> return set(messageId, AiNote.Failed("no phone with AI nearby"))
        }
    }

    private fun onAnswer(from: String, a: AiJob) {
        val jobId = a.id.toHex()
        val f = inFlight[jobId]?.takeIf { it.helperId == from } ?: return // not ours, or not from whom we asked
        inFlight.remove(jobId)
        val ms = clock() - f.at
        research?.aiResponse(jobId, from, a.result != null, a.error, ms, a.model, a.tier, a.ms, a.waitedMs)
        set(f.messageId, a.result?.let { AiNote.Done(it.take(AiJob.MAX_TEXT), f.helperName, a.model?.take(40), a.tier, ms) } ?: AiNote.Failed(a.error?.take(80) ?: "failed"))
    }

    private fun set(messageId: String, note: AiNote): AiNote {
        _notes.update { it + (messageId to note) }
        return note
    }

    companion object {
        /** The best linked mutual friend to ask: built-in model first, then a downloaded one. */
        fun pickHelper(links: Collection<LinkInfo>): LinkInfo? = links
            .filter { it.authenticated && it.friend && it.nodeId != null && MeshAi.tierOf(it.peerCaps) > 0 }
            .minByOrNull { MeshAi.tierOf(it.peerCaps) }
    }
}
