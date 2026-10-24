package app.farhop.field

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.farhop.AppContainer
import app.farhop.MeshApp
import app.farhop.safety.AlertReason
import app.farhop.safety.SafetyState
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
 * The check-in timer on two real phones (never a real fall): Bravo is the person with the timer,
 * Alpha the friend chosen to be alerted.
 *
 *   adb -s <Alpha> shell am instrument -w -e role A -e class app.farhop.field.SafetyTest app.farhop.debug.test/androidx.test.runner.AndroidJUnitRunner
 *   adb -s <Bravo> shell am instrument -w -e role B -e class app.farhop.field.SafetyTest app.farhop.debug.test/androidx.test.runner.AndroidJUnitRunner
 *
 * 1. A 10-second timer runs out: Alpha gets the "missed check-in" alert over the mesh, then the all-clear.
 * 2. A timer stopped with "I'm OK": no alert.
 * 3. A fall reported by the detector, answered with "I'm OK" within the minute: no alert.
 * Both phones ring during the test. Timings under TWOPHONE.
 */
@RunWith(AndroidJUnit4::class)
class SafetyTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val role = InstrumentationRegistry.getArguments().getString("role")
    private val me get() = if (role == "A") "Alpha" else "Bravo"
    private val them get() = if (role == "A") "Bravo" else "Alpha"
    private val pin = "258036"
    private val t0 = System.currentTimeMillis()
    private val since = t0 - 5_000

    private fun log(msg: String) = Log.w("TWOPHONE", "[$me safety +${(System.currentTimeMillis() - t0) / 1000}s] $msg")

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
    fun checkInTimer() = runBlocking<Unit> {
        assumeTrue("needs -e role A|B", role == "A" || role == "B")
        val c = MeshApp.container(ins.targetContext)
        ready(c)
        val peer = until("found and authenticated $them", 240_000) {
            c.engine.links.value.values.firstOrNull { it.authenticated && it.peerName == them && it.nodeId != null }?.nodeId
        }
        c.messages.befriend(peer)
        until("friendship mutual", 120_000) { c.db.contacts().get(peer)?.takeIf { it.mutual } }
        if (role == "A") friend(c, peer) else walker(c, peer)
        log("ALL SAFETY STEPS PASSED")
    }

    /** Bravo: the person with the timer. */
    private suspend fun walker(c: AppContainer, peer: String) {
        val s = c.safety
        s.imOk() // nothing left over from an earlier run
        s.setContacts(setOf(peer))
        until("Alpha listening", 120_000) { incoming(c, peer, "safety-ready") }

        // 1. The timer runs out.
        val started = System.currentTimeMillis()
        s.startCheckIn(10_000)
        val alerted = until("timer ran out and the alert went out", 30_000) { s.state.value as? SafetyState.Alerted }
        check(alerted.sentTo == 1 && alerted.reason == AlertReason.MISSED_CHECK_IN) { "alerted $alerted" }
        log("alert sealed ${System.currentTimeMillis() - started} ms after start (timer 10 s)")
        val seen = until("Alpha confirms the alert", 120_000) { incoming(c, peer, "checkin-seen") }
        log("Alpha saw it: ${seen.body}")
        s.imOk()
        until("Alpha confirms the all-clear", 120_000) { incoming(c, peer, "checkin-clear") }

        // 2. Stopped in time.
        c.messages.send(peer, "cancel-test-start")
        s.startCheckIn(10_000)
        delay(3_000)
        s.imOk()
        delay(12_000)
        check(s.state.value == SafetyState.Idle) { "after I'm OK: ${s.state.value}" }
        log("ok: timer stopped with I'm OK, no alert")

        // 3. A fall reported by the detector, answered within the minute.
        s.onFall()
        val falling = s.state.value
        check(falling is SafetyState.Counting && falling.reason == AlertReason.POSSIBLE_FALL) { "fall: $falling" }
        delay(3_000)
        s.imOk()
        delay(2_000)
        check(s.state.value == SafetyState.Idle) { "after fall I'm OK: ${s.state.value}" }
        log("ok: possible fall answered with I'm OK, no alert")
        c.messages.send(peer, "safety-done")
        until("Alpha saw no alert for 2 and 3", 120_000) { incoming(c, peer, "no-alert-ok") }
        s.setContacts(emptySet())
    }

    /** Alpha: the friend who is alerted. */
    private suspend fun friend(c: AppContainer, peer: String) {
        suspend fun sos(cancelled: Boolean, after: Long) = c.messages.sosEvents().first().firstOrNull { it.senderId == peer && it.cancelled == cancelled && it.at >= after }
        c.messages.send(peer, "safety-ready")
        val ev = until("missed check-in alert from Bravo", 120_000) { sos(cancelled = false, after = since) }
        check(ev.note?.startsWith("Missed check-in") == true) { "note '${ev.note}'" }
        log("alert: '${ev.note}', battery ${ev.battery}, position ${ev.lat != null}, ${ev.hops} hops")
        c.messages.send(peer, "checkin-seen ${ev.note}")
        until("Bravo's all-clear", 120_000) { sos(cancelled = true, after = since) }
        c.messages.send(peer, "checkin-clear")

        val quietFrom = until("Bravo starts the stop-in-time test", 120_000) { incoming(c, peer, "cancel-test-start") }.createdAt
        until("Bravo done", 120_000) { incoming(c, peer, "safety-done") }
        delay(5_000) // anything sealed just before "done" has time to arrive
        val stray = c.messages.sosEvents().first().firstOrNull { it.senderId == peer && !it.cancelled && it.at >= quietFrom }
        check(stray == null) { "an alert came although Bravo tapped I'm OK: '${stray?.note}'" }
        log("ok: no alert while Bravo answered in time")
        c.messages.send(peer, "no-alert-ok")
    }
}
