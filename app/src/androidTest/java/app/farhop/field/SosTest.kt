package app.farhop.field

import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.farhop.AppContainer
import app.farhop.MeshApp
import app.farhop.security.Vault
import app.farhop.service.MeshService
import app.farhop.sos.Locator
import app.farhop.sos.SosPosition
import app.farhop.ui.Permissions
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * SOS with position, both directions, on two real phones (Bravo first, then Alpha).
 *
 *   adb -s <Alpha> shell am instrument -w -e role A -e class app.farhop.field.SosTest app.farhop.debug.test/androidx.test.runner.AndroidJUnitRunner
 *   adb -s <Bravo> shell am instrument -w -e role B -e class app.farhop.field.SosTest app.farhop.debug.test/androidx.test.runner.AndroidJUnitRunner
 *
 * Each phone first logs what its real location source can give (permission, the system Location
 * switch, a cached fix). The calls themselves use a test position, because the phones' own
 * Location switch is the owner's to set: the test checks that the position travels, is stored
 * and is shown (numbers, accuracy, age, notification, a geo: link), not the GPS chip.
 * Both phones ring. Timings under TWOPHONE.
 */
@RunWith(AndroidJUnit4::class)
class SosTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val role = InstrumentationRegistry.getArguments().getString("role")
    private val me get() = if (role == "A") "Alpha" else "Bravo"
    private val them get() = if (role == "A") "Bravo" else "Alpha"
    private val pin = "258036"
    private val t0 = System.currentTimeMillis()
    private val since = t0 - 5_000

    private fun log(msg: String) = Log.w("TWOPHONE", "[$me sos +${(System.currentTimeMillis() - t0) / 1000}s] $msg")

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
        (Permissions.mesh() + Permissions.microphone + Permissions.notifications() + Permissions.location)
            .forEach { p -> runCatching { ins.uiAutomation.grantRuntimePermission(ctx.packageName, p) } }
        when (c.vault.state.value) {
            Vault.State.NONE -> check(c.createVault(pin)) { "vault" }
            Vault.State.LOCKED -> { c.vault.unlock(pin); c.onUnlocked() }
            Vault.State.UNLOCKED -> c.onUnlocked()
        }
        if (c.identityStore.current == null) c.identityStore.create(me)
        c.settings.setDiscoverable(true); c.settings.setRelayEnabled(true); c.settings.setOnboarded(true); c.settings.setMeshAutoStart(true); c.settings.setSosListen(true)
        MeshService.start(ctx)
        until("mesh running", 30_000) { c.engine.running.value.takeIf { it } }
    }

    private suspend fun incoming(c: AppContainer, peer: String, prefix: String) =
        c.messages.conversation(peer).first().firstOrNull { !it.outgoing && it.createdAt >= since && it.body.startsWith(prefix) }

    @Test
    fun sosWithPositionBothWays() = runBlocking<Unit> {
        assumeTrue("needs -e role A|B", role == "A" || role == "B")
        val c = MeshApp.container(ins.targetContext)
        ready(c)
        val loc = c.sos.locator
        val real = loc.lastKnown()
        log("real location: permitted=${loc.permitted()} systemLocationOn=${loc.enabled()} cachedFix=${real != null}${real?.let { " (±${it.accuracyM} m, ${(System.currentTimeMillis() - it.at) / 60000} min old)" } ?: ""}")
        val peer = until("found and authenticated $them", 240_000) {
            c.engine.links.value.values.firstOrNull { it.authenticated && it.peerName == them && it.nodeId != null }?.nodeId
        }
        c.messages.befriend(peer)
        until("friendship mutual", 120_000) { c.db.contacts().get(peer)?.takeIf { it.mutual } }
        c.sos.start()
        // Bravo calls first, then Alpha.
        if (role == "B") { caller(c, peer, 1); receiver(c, peer, 2) } else { receiver(c, peer, 1); caller(c, peer, 2) }
        loc.fake = null
        log("ALL SOS STEPS PASSED")
    }

    private fun testFix(round: Int) = Locator.Fix(30.976512 + round * 0.001, 76.533118, 12 + round, System.currentTimeMillis() - 90_000, stale = false)

    private suspend fun caller(c: AppContainer, peer: String, round: Int) {
        c.messages.send(peer, "sos-ready-$round")
        until("$them ready for round $round", 120_000) { incoming(c, peer, "sos-listening-$round") }
        c.sos.locator.fake = testFix(round)
        check(c.sos.trigger("sos test $round, ignore"))
        val seen = until("$them saw my SOS with position (round $round)", 120_000) { incoming(c, peer, "sos-seen-$round") }
        log("$them reports: ${seen.body.removePrefix("sos-seen-$round ")}")
        check(seen.body.contains(SosPosition.coords(testFix(round).lat, testFix(round).lon))) { "position not shown right: ${seen.body}" }
        c.sos.cancel()
        until("$them saw the all-clear (round $round)", 120_000) { incoming(c, peer, "sos-clear-$round") }
        c.sos.locator.fake = null
    }

    private suspend fun receiver(c: AppContainer, peer: String, round: Int) {
        until("$them ready to call (round $round)", 240_000) { incoming(c, peer, "sos-ready-$round") }
        val from = System.currentTimeMillis() - 5_000
        c.messages.send(peer, "sos-listening-$round")
        val ev = until("SOS from $them (round $round)", 120_000) {
            c.messages.sosEvents().first().firstOrNull { it.senderId == peer && it.tier == 0 && !it.cancelled && it.at >= from && it.lat != null }
        }
        val want = testFix(round)
        check(abs(ev.lat!! - want.lat) < 1e-6 && abs(ev.lon!! - want.lon) < 1e-6 && ev.accuracyM == want.accuracyM) { "position ${ev.lat},${ev.lon} ±${ev.accuracyM}" }
        check(ev.fixAt != null && System.currentTimeMillis() - ev.fixAt!! in 60_000..600_000) { "fix time ${ev.fixAt}" }
        val shown = SosPosition.describe(ev.lat!!, ev.lon!!, ev.accuracyM, ev.fixAt, System.currentTimeMillis())
        log("shown: $shown · battery ${ev.battery}% · note '${ev.note}'")
        // The alarm notification carries the same numbers.
        val nm = ins.targetContext.getSystemService(NotificationManager::class.java)
        val note = until("SOS notification with the position", 20_000) {
            nm.activeNotifications.firstOrNull { it.notification.extras.getCharSequence("android.title")?.contains("SOS from") == true }
                ?.notification?.extras?.getCharSequence("android.text")?.toString()?.takeIf { it.contains(SosPosition.coords(ev.lat!!, ev.lon!!)) }
        }
        log("notification: $note")
        val maps = ins.targetContext.packageManager.resolveActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SosPosition.geoUri(ev.lat!!, ev.lon!!, "SOS $them"))), 0)
        log("open in maps: ${maps?.activityInfo?.packageName ?: "no maps app (numbers still shown)"}")
        c.messages.send(peer, "sos-seen-$round $shown")
        until("$them's all-clear (round $round)", 120_000) {
            c.messages.sosEvents().first().firstOrNull { it.id == ev.id && it.cancelled }
        }
        val id = c.messages.send(peer, "sos-clear-$round")!!
        // The test process ends right after the last step: let the radio carry the last word first.
        until("my all-clear receipt delivered (round $round)", 60_000) { c.db.messages().get(id)?.takeIf { it.state == app.farhop.data.db.MessageState.DELIVERED } }
    }
}
