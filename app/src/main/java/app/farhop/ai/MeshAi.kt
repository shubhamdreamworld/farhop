package app.farhop.ai

import app.farhop.protocol.AiJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * This phone's on-device AI, for itself and, if the user allows, for friends.
 *
 * [models] in order of preference: Gemini Nano built into the phone (tier A), then a model
 * downloaded into Farhop (tier B). A phone with neither (tier C) asks a friend's phone over
 * the mesh ([AiRequester]). Nothing goes to a server.
 *
 * Models only run while Farhop is on screen ([appForeground]): AICore refuses background
 * callers, and a downloaded model is too heavy to run unseen. So a friend's job waits in
 * [pending] until Farhop is in the foreground here, then is answered. That suits a
 * delay-tolerant mesh: the answer goes back like any other bundle.
 *
 * Pure Kotlin on purpose (no Android types): the queue rules are unit-tested with fake models.
 */
class MeshAi(
    private val scope: CoroutineScope,
    private val appForeground: StateFlow<Boolean>,
    private val models: List<AiModel>,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Told about every friend's job this phone answered (or could not): for the research log. */
    private val onServed: (answer: AiJob, from: String, waitedMs: Long) -> Unit = { _, _, _ -> },
) {
    /** A friend's job waiting for the screen, with where its answer goes. */
    private class Pending(val job: AiJob, val from: String, val at: Long, val reply: suspend (AiJob) -> Unit)

    private val pending = ArrayDeque<Pending>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val _queued = MutableStateFlow(0)
    /** Friends' jobs waiting for Farhop to be on screen. */
    val queued: StateFlow<Int> = _queued

    init {
        scope.launch { for (w in wake) drain() }
        scope.launch {
            appForeground.collect { fg -> if (fg) wake.trySend(Unit) else models.forEach { it.onBackground() } }
        }
    }

    /** The model that would answer now, or null (none ready). */
    fun best(): AiModel? = models.firstOrNull { it.status.value == AiStatus.READY }

    /** True when this phone can answer its own request right now. */
    val canRunHere: Boolean get() = appForeground.value && best() != null

    /** Tier of the model that would answer (0 = none), as a flow: drives the announced capability. */
    val tier: Flow<Int> = combine(models.map { it.status }) { st ->
        models.indices.firstOrNull { st[it] == AiStatus.READY }?.let { models[it].tier } ?: 0
    }.distinctUntilChanged()

    /** Runs [job] on this phone's best model. Call only while Farhop is on screen. */
    suspend fun runLocal(job: AiJob): AiJob {
        if (!appForeground.value) return AiJob.answer(job, error = ERR_BACKGROUND)
        val m = awaitBest() ?: return AiJob.answer(job, error = ERR_NO_AI)
        val t0 = clock()
        val answer = runCatching { AiPrompts.clean(m.generate(AiPrompts.forJob(job))) }
        val ms = clock() - t0
        return answer.fold(
            onSuccess = { text ->
                if (text.isBlank()) AiJob.answer(job, error = "no answer", model = m.modelName, ms = ms, tier = m.tier)
                else AiJob.answer(job, result = text.take(AiJob.MAX_TEXT), model = m.modelName, ms = ms, tier = m.tier)
            },
            // The text of a model's error is not shown to a friend: it could quote the prompt.
            onFailure = { e -> AiJob.answer(job, error = if (!appForeground.value) ERR_BACKGROUND else if (e is TimeoutCancellationException) "took too long" else "the model failed", model = m.modelName, ms = ms, tier = m.tier) },
        )
    }

    /** Waits briefly for models still being checked (just after start), then picks the best ready one. */
    private suspend fun awaitBest(): AiModel? {
        best()?.let { return it }
        withTimeoutOrNull(CHECK_WAIT_MS) { combine(models.map { it.status }) { st -> st.none { it == AiStatus.CHECKING } }.first { it } }
        return best()
    }

    /**
     * A mutual friend's job (the engine has already checked that, and [AiJob.isServable]).
     * Answered now if Farhop is on screen, otherwise the next time it is. A full queue says so
     * at once instead of leaving the friend waiting.
     */
    fun serve(job: AiJob, from: String, reply: suspend (AiJob) -> Unit) {
        val refuse = synchronized(pending) {
            when {
                pending.any { it.from == from && it.job.id.contentEquals(job.id) } -> return // a copy of one already waiting
                pending.size >= MAX_PENDING || pending.count { it.from == from } >= MAX_PER_FRIEND -> true
                else -> { pending.addLast(Pending(job, from, clock(), reply)); _queued.value = pending.size; false }
            }
        }
        if (refuse) scope.launch { reply(AiJob.answer(job, error = ERR_BUSY)); onServed(AiJob.answer(job, error = ERR_BUSY), from, 0) }
        else wake.trySend(Unit)
    }

    private suspend fun drain() {
        while (appForeground.value) {
            val next = synchronized(pending) { pending.firstOrNull() } ?: return
            val answer = runLocal(next.job)
            // Farhop left the screen mid-answer (or AICore said so): keep the job for next time.
            if (answer.error == ERR_BACKGROUND || !appForeground.value && answer.result == null) return
            synchronized(pending) { pending.remove(next); _queued.value = pending.size }
            val waited = (clock() - next.at - (answer.ms ?: 0)).coerceAtLeast(0)
            val sent = AiJob.answer(next.job, answer.result, answer.error, answer.model, answer.ms, answer.tier, waitedMs = waited)
            runCatching { next.reply(sent) }
            onServed(sent, next.from, waited)
        }
    }

    companion object {
        /** Announced in Hello / PING by a phone that answers friends with Gemini Nano (tier A). */
        const val CAP_BUILT_IN = "ai1"
        /** Announced by a phone that answers friends with a downloaded model (tier B). */
        const val CAP_DOWNLOADED = "ai2"
        const val ERR_BUSY = "busy"
        const val ERR_NO_AI = "no on-device AI"
        const val ERR_NOT_SHARING = "not sharing AI"
        const val ERR_BACKGROUND = "Farhop not on screen"
        const val MAX_PENDING = 20
        const val MAX_PER_FRIEND = 5
        private const val CHECK_WAIT_MS = 15_000L

        fun capFor(tier: Int): String? = when (tier) {
            AiJob.TIER_BUILT_IN -> CAP_BUILT_IN
            AiJob.TIER_DOWNLOADED -> CAP_DOWNLOADED
            else -> null
        }

        /** Tier a peer's announced capabilities offer (0 = none); built-in beats downloaded. */
        fun tierOf(caps: Collection<String>): Int = when {
            CAP_BUILT_IN in caps -> AiJob.TIER_BUILT_IN
            CAP_DOWNLOADED in caps -> AiJob.TIER_DOWNLOADED
            else -> 0
        }
    }
}
