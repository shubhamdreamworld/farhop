package app.farhop.field

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.farhop.MeshApp
import app.farhop.data.db.MessageState
import app.farhop.security.Vault
import app.farhop.service.MeshService
import app.farhop.ui.Permissions
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Hours in the background, screens off: does the mesh keep carrying messages?
 * Run on two phones at once (`-e role A` / `-e role B`, optional `-e minutes 120`).
 * Every [EVERY_MS] Alpha sends "soak-N"; Bravo answers each with "echo-N".
 * Each round's delivery time goes to logcat under SOAK; the end needs 95 % of rounds
 * delivered both ways. The phones must already be friends (run TwoPhoneTest first).
 */
@RunWith(AndroidJUnit4::class)
class SoakTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val role = args.getString("role")
    private val minutes = args.getString("minutes")?.toIntOrNull() ?: 120
    private val me get() = if (role == "A") "Alpha" else "Bravo"
    private val them get() = if (role == "A") "Bravo" else "Alpha"
    private val t0 = System.currentTimeMillis()

    private fun log(msg: String) = Log.w("SOAK", "[$me +${(System.currentTimeMillis() - t0) / 60_000}m] $msg")
    private fun shell(cmd: String) { runCatching { ins.uiAutomation.executeShellCommand(cmd).close() } }

    @Test
    fun soak() = runBlocking<Unit> {
        assumeTrue("needs -e role A|B", role == "A" || role == "B")
        val ctx = ins.targetContext
        val c = MeshApp.container(ctx)
        check(Permissions.meshGranted(ctx)) { "install with adb install -g" }
        when (c.vault.state.value) {
            Vault.State.NONE -> error("run TwoPhoneTest first: no identity yet")
            Vault.State.LOCKED -> { c.vault.unlock(PIN); c.onUnlocked() }
            Vault.State.UNLOCKED -> c.onUnlocked()
        }
        MeshService.start(ctx)
        val peer = c.db.contacts().friends().filter { it.name == them }.maxByOrNull { it.lastSeenAt }?.nodeId ?: error("not friends with $them yet")
        shell("input keyevent KEYCODE_SLEEP") // screens off: the background path is what is under test
        log("soak for $minutes min, round every ${EVERY_MS / 1000} s")

        val end = t0 + minutes * 60_000L
        var rounds = 0; var ok = 0; var worst = 0L; var total = 0L
        val answered = HashSet<String>()
        while (System.currentTimeMillis() < end) {
            val roundStart = System.currentTimeMillis()
            if (role == "A") {
                rounds++
                val tag = "soak-$rounds-$t0"
                val id = c.messages.send(peer, tag)!!
                var echoed = false
                while (System.currentTimeMillis() - roundStart < EVERY_MS - 2_000) {
                    val delivered = c.db.messages().get(id)?.state == MessageState.DELIVERED
                    echoed = c.messages.conversation(peer).first().any { !it.outgoing && it.body == "echo-$tag" }
                    if (delivered && echoed) break
                    delay(1_000)
                }
                val took = System.currentTimeMillis() - roundStart
                val links = c.engine.links.value.values.count { it.authenticated }
                if (echoed) { ok++; total += took; worst = maxOf(worst, took) }
                log("round $rounds: ${if (echoed) "ok in ${took / 1000}s" else "NO ANSWER"} · links $links · ok $ok/$rounds")
            } else {
                // Bravo: answer every soak message once.
                for (m in c.messages.conversation(peer).first()) {
                    if (m.outgoing || !m.body.startsWith("soak-") || m.body in answered) continue
                    answered += m.body
                    c.messages.send(peer, "echo-${m.body}")
                    log("answered ${m.body.substringBefore("-1")}")
                }
                delay(1_000)
                continue
            }
            val rest = EVERY_MS - (System.currentTimeMillis() - roundStart)
            if (rest > 0) delay(rest)
        }
        if (role == "A") {
            val rate = if (rounds == 0) 0.0 else ok * 100.0 / rounds
            log("SOAK DONE: $ok/$rounds rounds (${"%.1f".format(rate)} %), average ${if (ok == 0) 0 else total / ok / 1000}s, worst ${worst / 1000}s")
            assertTrue("only $ok of $rounds rounds made it", rate >= 95.0)
        } else log("SOAK DONE: answered ${answered.size}")
    }

    companion object {
        private const val PIN = "258036"
        private const val EVERY_MS = 120_000L
    }
}
