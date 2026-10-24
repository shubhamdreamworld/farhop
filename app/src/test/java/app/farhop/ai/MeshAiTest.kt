package app.farhop.ai

import app.farhop.data.db.ContactEntity
import app.farhop.mesh.LinkInfo
import app.farhop.mesh.MeshEngine
import app.farhop.protocol.AiJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/** The helper's queue: friends' jobs wait for Farhop to be on screen, then run once. Plus who may ask whom. */
class MeshAiTest {
    private class FakeModel(override val tier: Int, ready: Boolean, private val fg: StateFlow<Boolean>, val runMs: Long = 50) : AiModel {
        val st = MutableStateFlow(if (ready) AiStatus.READY else AiStatus.UNAVAILABLE)
        override val status: StateFlow<AiStatus> = st
        override val modelName = "fake-$tier"
        var runs = 0
        var backgrounds = 0
        override suspend fun generate(prompt: AiPrompt): String {
            runs++
            delay(runMs)
            // Like AICore: a model asked while the app is not on screen refuses.
            check(fg.value) { "ErrorCode 30: Background usage is blocked" }
            return "translated " + prompt.user.substringAfterLast("\n")
        }
        override fun onBackground() { backgrounds++ }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val fg = MutableStateFlow(false)
    private val answers = Collections.synchronizedList(ArrayList<AiJob>())
    private val served = Collections.synchronizedList(ArrayList<Triple<AiJob, String, Long>>())

    @After fun stop() = scope.cancel()

    private fun job(n: Int, text: String = "message $n") = AiJob(ByteArray(8) { n.toByte() }, AiJob.TRANSLATE, text, target = "Hindi")
    private fun ai(vararg models: AiModel) = MeshAi(scope, fg, models.toList()) { a, from, w -> served += Triple(a, from, w) }
    private suspend fun until(what: String, ms: Long = 3_000, ok: () -> Boolean) =
        try { withTimeout(ms) { while (!ok()) delay(10) } } catch (e: Exception) { throw AssertionError("not within $ms ms: $what", e) }

    @Test
    fun aFriendsJobWaitsForTheScreenThenRunsOnce() = runBlocking {
        val model = FakeModel(AiJob.TIER_BUILT_IN, ready = true, fg = fg)
        val ai = ai(model)
        ai.serve(job(1), "friendA") { answers += it }
        delay(300)
        assertTrue("nothing runs in the background", answers.isEmpty())
        assertEquals(0, model.runs)
        assertEquals(1, ai.queued.value)

        fg.value = true // Farhop comes to the screen
        until("answered") { answers.size == 1 }
        val a = answers.single()
        assertEquals("translated message 1", a.result)
        assertEquals(AiJob.TIER_BUILT_IN, a.tier)
        assertEquals("fake-1", a.model)
        assertTrue("waited about 300 ms, got ${a.waitedMs}", (a.waitedMs ?: 0) >= 250)
        assertEquals(0, ai.queued.value)
        assertEquals("friendA", served.single().second)
        delay(200)
        assertEquals("answered once", 1, answers.size)
        assertEquals(1, model.runs)
    }

    @Test
    fun leavingTheScreenMidJobKeepsItForNextTime() = runBlocking {
        fg.value = true
        val model = FakeModel(AiJob.TIER_DOWNLOADED, ready = true, fg = fg, runMs = 400)
        val ai = ai(model)
        ai.serve(job(2), "friendA") { answers += it }
        until("started") { model.runs == 1 }
        fg.value = false // the helper presses Home mid-answer
        until("model told to stop") { model.backgrounds >= 1 }
        delay(600)
        assertTrue("no failed answer goes back", answers.isEmpty())
        assertEquals(1, ai.queued.value)

        fg.value = true
        until("answered after coming back") { answers.size == 1 }
        assertEquals("translated message 2", answers.single().result)
        assertEquals(2, model.runs)
        assertEquals(0, ai.queued.value)
    }

    @Test
    fun aFullQueueSaysBusyAndCopiesAreIgnored() = runBlocking {
        val ai = ai(FakeModel(AiJob.TIER_BUILT_IN, ready = true, fg = fg))
        repeat(MeshAi.MAX_PER_FRIEND) { ai.serve(job(it), "friendA") { a -> answers += a } }
        ai.serve(job(0), "friendA") { a -> answers += a } // the same job again (a second copy)
        assertEquals(MeshAi.MAX_PER_FRIEND, ai.queued.value)
        ai.serve(job(99), "friendA") { a -> answers += a }
        until("busy answer") { answers.size == 1 }
        assertEquals(MeshAi.ERR_BUSY, answers.single().error)
        // Another friend still gets a place.
        ai.serve(job(50), "friendB") { a -> answers += a }
        assertEquals(MeshAi.MAX_PER_FRIEND + 1, ai.queued.value)

        fg.value = true
        until("all answered", 5_000) { answers.size == MeshAi.MAX_PER_FRIEND + 2 }
        assertEquals(MeshAi.MAX_PER_FRIEND + 1, answers.count { it.result != null })
    }

    @Test
    fun noModelMeansAnHonestError() = runBlocking {
        fg.value = true
        val ai = ai(FakeModel(AiJob.TIER_BUILT_IN, ready = false, fg = fg), FakeModel(AiJob.TIER_DOWNLOADED, ready = false, fg = fg))
        ai.serve(job(3), "friendA") { answers += it }
        until("answered") { answers.size == 1 }
        assertNull(answers.single().result)
        assertEquals(MeshAi.ERR_NO_AI, answers.single().error)
    }

    @Test
    fun builtInModelFirstThenDownloaded() = runBlocking {
        fg.value = true
        val nano = FakeModel(AiJob.TIER_BUILT_IN, ready = false, fg = fg)
        val local = FakeModel(AiJob.TIER_DOWNLOADED, ready = true, fg = fg)
        val ai = ai(nano, local)
        assertEquals(AiJob.TIER_DOWNLOADED, ai.tier.first())
        assertEquals(AiJob.TIER_DOWNLOADED, ai.runLocal(job(4)).tier)
        nano.st.value = AiStatus.READY
        assertEquals(AiJob.TIER_BUILT_IN, ai.tier.first { it == AiJob.TIER_BUILT_IN })
        assertEquals(AiJob.TIER_BUILT_IN, ai.runLocal(job(5)).tier)
        assertEquals(1, local.runs)
        // In the background nothing runs, even for this phone's own user.
        fg.value = false
        assertEquals(MeshAi.ERR_BACKGROUND, ai.runLocal(job(6)).error)
        assertFalse(ai.canRunHere)
    }

    @Test
    fun capabilitiesTellTheTiersApart() {
        assertEquals("ai1", MeshAi.capFor(AiJob.TIER_BUILT_IN))
        assertEquals("ai2", MeshAi.capFor(AiJob.TIER_DOWNLOADED))
        assertNull(MeshAi.capFor(0))
        assertEquals(AiJob.TIER_BUILT_IN, MeshAi.tierOf(listOf("voice-opus", "ai2", "ai1")))
        assertEquals(AiJob.TIER_DOWNLOADED, MeshAi.tierOf(listOf("ai2")))
        assertEquals(0, MeshAi.tierOf(listOf("voice-pcm16")))
        assertEquals(listOf("voice-pcm16", "ai1"), MeshEngine.sanitizeCaps(listOf("voice-pcm16", "ai1", "ai1", "x".repeat(40), "bad cap", "")))
    }

    // ---- who may ask whom ------------------------------------------------------------------

    private fun contact(mine: Boolean, theirs: Boolean, blocked: Boolean = false) = ContactEntity(
        nodeId = "aa".repeat(16), name = "Alpha", signPub = ByteArray(32), dhPub = ByteArray(32),
        blocked = blocked, firstSeenAt = 0, lastSeenAt = 0, hue = 0f, consentMine = mine, consentTheirs = theirs,
    )

    @Test
    fun onlyMutualFriendsMayAskOrAnswer() {
        assertFalse("a stranger", MeshEngine.aiAllowed(null))
        assertFalse("a request I never accepted", MeshEngine.aiAllowed(contact(mine = false, theirs = true)))
        assertFalse("someone who never accepted me", MeshEngine.aiAllowed(contact(mine = true, theirs = false)))
        assertTrue("a mutual friend", MeshEngine.aiAllowed(contact(mine = true, theirs = true)))
        assertFalse("a blocked friend", MeshEngine.aiAllowed(contact(mine = true, theirs = true, blocked = true)))
    }

    private fun link(name: String, caps: List<String>, friend: Boolean = true, authenticated: Boolean = true) = LinkInfo(
        endpointId = "ep-$name", endpointName = name, nodeId = "node-$name", peerName = name, authenticated = authenticated,
        anonymous = false, peerRelays = true, connectedAt = 0, bundlesSent = 0, bundlesReceived = 0, peerCaps = caps, friend = friend,
    )

    @Test
    fun aHelperIsALinkedMutualFriendWithAiBuiltInFirst() {
        assertNull(AiRequester.pickHelper(listOf(link("Plain", listOf("voice-pcm16")))))
        assertNull("not a mutual friend", AiRequester.pickHelper(listOf(link("Stranger", listOf("ai1"), friend = false))))
        assertNull("not identified", AiRequester.pickHelper(listOf(link("Anon", listOf("ai1"), authenticated = false))))
        val pick = AiRequester.pickHelper(listOf(link("Bravo", listOf("ai2")), link("Alpha", listOf("voice-opus", "ai1"))))
        assertEquals("Alpha", pick?.peerName)
        assertEquals("Bravo", AiRequester.pickHelper(listOf(link("Bravo", listOf("ai2"))))?.peerName)
    }

    @Test
    fun promptsUseOnlyFixedWordsAndAnswersAreCleaned() {
        val p = AiPrompts.forJob(AiJob(ByteArray(8), AiJob.TRANSLATE, "Bring the rope", target = "Hindi"))
        assertTrue(p.system.contains("Hindi, written in Devanagari"))
        assertTrue(p.user.startsWith("Translate into Hindi") && p.user.endsWith("\n\nBring the rope"))
        assertEquals("रस्सी लाओ", AiPrompts.clean("Translation: \"रस्सी लाओ\"<|im_end|>"))
        assertEquals("Bring the rope", AiPrompts.clean("  Bring the rope \n"))
    }
}

class SmallModelOutputTest {
    @Test
    fun byteLevelPiecesAreDecodedBackToDevanagari() {
        // Seen on the OPPO: Qwen2.5 0.5B through MediaPipe, "Meet at the col…" → Hindi.
        assertEquals("बीमा चीन", ByteLevel.repair("बीमाĠà¤ļीन"))
        assertEquals("plain English stays", ByteLevel.repair("plain English stays"))
        assertEquals("मिलो, 4 बजे", ByteLevel.repair("मिलो, 4 बजे"))
        assertFalse(ByteLevel.looksEncoded("Café at 4"))
    }

    @Test
    fun loopsAreCutAndNumbersAreNot() {
        assertEquals("ok abc", trimRepeats("ok " + "abc".repeat(6)))
        assertEquals("battery 1000000", trimRepeats("battery 1000000"))
        assertEquals("Meet at the col.", trimRepeats("Meet at the col."))
        assertEquals("रस्सी लाओ", AiPrompts.clean("Sure, here's the translation:\n\n\"रस्सी लाओ\""))
    }
}

class LostLeadBytesTest {
    @Test
    fun devanagariWhoseLeadBytesTheEngineLostIsRebuilt() {
        assertEquals("पानी", ByteLevel.repair("पा�¨ी"))
        assertEquals("गांधी", ByteLevel.repair("à¤Ĺा�Ĥधी"))
        assertEquals("मिले", ByteLevel.repair("मि�²े"))
        assertEquals("मिली", ByteLevel.repair("मि�²�\u0080")) // ी after a consonant: the second row
        assertEquals("है।", ByteLevel.repair("है�¤"))
        assertEquals("बात है", ByteLevel.repair("बा�¤ है"))
    }
}
