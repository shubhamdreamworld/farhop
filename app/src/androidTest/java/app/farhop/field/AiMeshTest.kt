package app.farhop.field

import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.farhop.AppContainer
import app.farhop.MainActivity
import app.farhop.MeshApp
import app.farhop.ai.AiNote
import app.farhop.ai.AiRoute
import app.farhop.ai.AiStatus
import app.farhop.ai.MeshAi
import app.farhop.protocol.AiJob
import app.farhop.security.Vault
import app.farhop.service.MeshService
import app.farhop.ui.Permissions
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AI over the mesh on two real phones: Bravo (no built-in AI) asks Alpha (Gemini Nano) to
 * translate, over the radio, end to end encrypted, mutual friends only.
 *
 *   adb -s <Alpha> shell am instrument -w -e role A -e class app.farhop.field.AiMeshTest app.farhop.debug.test/androidx.test.runner.AndroidJUnitRunner
 *   adb -s <Bravo> shell am instrument -w -e role B -e class app.farhop.field.AiMeshTest app.farhop.debug.test/androidx.test.runner.AndroidJUnitRunner
 *
 * 1. Alpha minimised: Bravo's request waits on Alpha (AICore serves only the app on screen),
 *    Bravo shows "Asked Alpha's phone…"; Alpha comes back to the screen and answers.
 * 2. Alpha on screen: the request is answered at once.
 * 3. If Bravo has a downloaded model, Bravo translates on its own phone (tier B).
 * Timings go to logcat under TWOPHONE. Skipped without a role.
 */
@RunWith(AndroidJUnit4::class)
class AiMeshTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val role = InstrumentationRegistry.getArguments().getString("role")
    private val me get() = if (role == "A") "Alpha" else "Bravo"
    private val them get() = if (role == "A") "Bravo" else "Alpha"
    private val pin = "258036"
    private val t0 = System.currentTimeMillis()
    private val since = t0 - 60_000

    private fun log(msg: String) = Log.w("TWOPHONE", "[$me ai +${(System.currentTimeMillis() - t0) / 1000}s] $msg")
    private fun shell(cmd: String) =
        ins.uiAutomation.executeShellCommand(cmd).let { pfd -> android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().decodeToString() } }

    private suspend fun <T> until(what: String, timeoutMs: Long, probe: suspend () -> T?): T {
        val start = System.currentTimeMillis()
        val v = try {
            withTimeout(timeoutMs) { while (true) { probe()?.let { return@withTimeout it }; delay(250) }; @Suppress("UNREACHABLE_CODE") null!! }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            log("FAILED: $what (waited ${timeoutMs / 1000}s)"); throw AssertionError("$me: $what within ${timeoutMs / 1000}s", e)
        }
        log("ok: $what in ${(System.currentTimeMillis() - start) / 100 / 10.0}s")
        return v
    }

    private suspend fun ready(c: AppContainer) {
        val ctx = ins.targetContext
        (Permissions.mesh() + Permissions.microphone + Permissions.notifications())
            .forEach { p -> runCatching { ins.uiAutomation.grantRuntimePermission(ctx.packageName, p) } }
        check(Permissions.meshGranted(ctx)) { "nearby permissions missing: reinstall with adb install -g" }
        when (c.vault.state.value) {
            Vault.State.NONE -> check(c.createVault(pin)) { "vault" }
            Vault.State.LOCKED -> { c.vault.unlock(pin); c.onUnlocked() }
            Vault.State.UNLOCKED -> c.onUnlocked()
        }
        if (c.identityStore.current == null) c.identityStore.create(me)
        c.settings.setDiscoverable(true); c.settings.setRelayEnabled(true); c.settings.setOnboarded(true); c.settings.setMeshAutoStart(true)
        MeshService.start(ctx)
        until("mesh running", 30_000) { c.engine.running.value.takeIf { it } }
    }

    private suspend fun incoming(c: AppContainer, peer: String, prefix: String) =
        c.messages.conversation(peer).first().firstOrNull { !it.outgoing && it.createdAt >= since && it.body.startsWith(prefix) }

    @Test
    fun translateOverTheMesh() = runBlocking<Unit> {
        assumeTrue("needs -e role A|B", role == "A" || role == "B")
        val c = MeshApp.container(ins.targetContext)
        ready(c)
        shell("input keyevent KEYCODE_WAKEUP"); shell("wm dismiss-keyguard")
        val peer = until("found and authenticated $them", 240_000) {
            c.engine.links.value.values.firstOrNull { it.authenticated && it.peerName == them && it.nodeId != null }?.nodeId
        }
        c.messages.befriend(peer)
        until("friendship mutual", 120_000) { c.db.contacts().get(peer)?.takeIf { it.mutual } }
        if (role == "A") helper(c, peer) else asker(c, peer)
        log("ALL AI STEPS PASSED")
    }

    /** Alpha: Gemini Nano, shares it with friends. */
    private suspend fun helper(c: AppContainer, peer: String) {
        c.settings.setAiHelp(true)
        val screen = ActivityScenario.launch(MainActivity::class.java)
        try {
            until("Gemini Nano ready", 60_000) { (c.nano.status.value == AiStatus.READY).takeIf { it } }
            log("model ${c.nano.modelName}")
            until("announcing ${MeshAi.CAP_BUILT_IN}", 30_000) { c.engine.announcedCaps().takeIf { MeshAi.CAP_BUILT_IN in it } }

            // 1. Minimised: the request must wait for the screen.
            screen.moveToState(Lifecycle.State.CREATED)
            until("Farhop off screen", 10_000) { (!c.appForeground.value).takeIf { it } }
            c.messages.send(peer, "ai-ready minimised")
            until("Bravo's request waiting here", 180_000) { (c.meshAi.queued.value >= 1).takeIf { it } }
            delay(10_000)
            check(c.meshAi.queued.value >= 1) { "answered while off screen" }
            log("request still waiting after 10 s off screen; back to the screen")
            screen.moveToState(Lifecycle.State.RESUMED)
            until("request answered once on screen", 60_000) { (c.meshAi.queued.value == 0).takeIf { it } }
            until("Bravo got the answer (minimised case)", 180_000) { incoming(c, peer, "ai-ok-1") }

            // 2. On screen: answered at once.
            c.messages.send(peer, "ai-ready on-screen")
            until("Bravo got the answer (on-screen case)", 180_000) { incoming(c, peer, "ai-ok-2") }
            until("Bravo done", 300_000) { incoming(c, peer, "ai-done") }
        } finally {
            screen.close()
        }
    }

    /** Bravo: no built-in AI; asks Alpha, then (if it has one) uses its own downloaded model. */
    private suspend fun asker(c: AppContainer, peer: String) {
        val hadLocal = c.localModel.enabled.value
        c.localModel.setEnabled(false) // so the request really goes to Alpha
        val screen = ActivityScenario.launch(MainActivity::class.java)
        try {
            check(c.nano.status.first { it != AiStatus.CHECKING } != AiStatus.READY) { "this phone has Gemini Nano: run Bravo on a phone without it" }
            suspend fun ask(n: Int, text: String, target: String): AiNote.Done {
                val route = until("$them announces AI", 120_000) { (c.aiRequester.route() as? AiRoute.Friend)?.takeIf { it.nodeId == peer } }
                log("route: ${route.name}'s phone, tier ${route.tier}")
                val t = System.currentTimeMillis()
                val first = c.aiRequester.translate("test-$n", text, target)
                check(first is AiNote.Working && first.helperName == them) { "expected 'Asked $them's phone…', got $first" }
                log("asked: '${app.farhop.ui.chat.aiNoteText(first)}'")
                return until("translation $n from $them", 240_000) {
                    when (val note = c.aiRequester.notes.value["test-$n"]) {
                        is AiNote.Done -> note
                        is AiNote.Failed -> throw AssertionError("failed: ${note.reason}")
                        else -> null
                    }
                }.also { log("answer $n after ${System.currentTimeMillis() - t} ms: model ${it.model}, tier ${it.tier}: '${it.text}' (test text only)") }
            }

            // 1. Alpha minimised.
            until("Alpha minimised and ready", 240_000) { incoming(c, peer, "ai-ready minimised") }
            val r1 = ask(1, "Meet at the col at 4 pm, bring the rope.", "Hindi")
            check(r1.byName == them && r1.tier == AiJob.TIER_BUILT_IN && r1.text.any { it in 'ऀ'..'ॿ' }) { "unexpected answer $r1" }
            c.messages.send(peer, "ai-ok-1 ${r1.ms} ms")

            // 2. Alpha on screen.
            until("Alpha on screen and ready", 120_000) { incoming(c, peer, "ai-ready on-screen") }
            val r2 = ask(2, "पानी खत्म हो गया है, नीचे वाले कैंप पर मिलो।", "English")
            check(r2.byName == them && r2.text.any { it.isLetter() && it < 'ʰ' }) { "unexpected answer $r2" }
            c.messages.send(peer, "ai-ok-2 ${r2.ms} ms")

            // 3. Tier B on this phone, if a model is downloaded.
            c.localModel.setEnabled(true)
            val spec = c.localModel.spec.value
            if (c.localModel.downloaded(spec)) {
                until("local model ready", 20_000) { (c.localModel.status.value == AiStatus.READY).takeIf { it } }
                check(c.aiRequester.route() == AiRoute.Here) { "with a model here, this phone answers itself" }
                c.aiRequester.translate("test-3", "Meet at the col at 4 pm, bring the rope.", "Hindi")
                val r3 = c.aiRequester.notes.value["test-3"]
                check(r3 is AiNote.Done && r3.byName == null && r3.tier == AiJob.TIER_DOWNLOADED) { "local: $r3" }
                log("local ${spec.label}: ${r3.ms} ms, Devanagari=${r3.text.any { it in 'ऀ'..'ॿ' }}")
            } else log("SKIP tier B: no model downloaded on this phone")
            c.messages.send(peer, "ai-done")
        } finally {
            c.localModel.setEnabled(hadLocal || c.localModel.enabled.value)
            screen.close()
        }
    }
}
