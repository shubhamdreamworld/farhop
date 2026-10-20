package app.farhop.field

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.farhop.AppContainer
import app.farhop.MeshApp
import app.farhop.data.db.MessageState
import app.farhop.media.PreparedMedia
import app.farhop.protocol.Media
import app.farhop.security.Vault
import app.farhop.service.MeshService
import app.farhop.ui.Permissions
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random

/**
 * The real thing: two phones, real radios, no loopback. Run the same test on both
 * at once, one with `-e role A` (Alpha) and one with `-e role B` (Bravo):
 *
 *   adb -s <phone1> shell am instrument -w -e role A -e class app.farhop.field.TwoPhoneTest app.farhop.debug.test/androidx.test.runner.AndroidJUnitRunner
 *   adb -s <phone2> shell am instrument -w -e role B -e class app.farhop.field.TwoPhoneTest app.farhop.debug.test/androidx.test.runner.AndroidJUnitRunner
 *
 * The phones find each other, become friends, then exercise text, replies, a room written
 * on a settled link, a photo, and finally text with both screens off and the phones forced
 * into Doze. Each step's time goes to logcat under the tag TWOPHONE. Skipped without a role.
 */
@RunWith(AndroidJUnit4::class)
class TwoPhoneTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val role = InstrumentationRegistry.getArguments().getString("role")
    private val me get() = if (role == "A") "Alpha" else "Bravo"
    private val them get() = if (role == "A") "Bravo" else "Alpha"
    private val pin = "258036"
    private val t0 = System.currentTimeMillis()
    /** Only this run counts: the test apps keep their data between runs (and the friends made on them). */
    private val since = t0 - 60_000

    private fun log(msg: String) = Log.w("TWOPHONE", "[$me +${(System.currentTimeMillis() - t0) / 1000}s] $msg")
    private fun shell(cmd: String): String =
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
        // Install with `adb install -g` grants these; some phones (OPPO) refuse a grant from the test itself.
        (Permissions.mesh() + Permissions.microphone + Permissions.notifications())
            .forEach { p -> runCatching { ins.uiAutomation.grantRuntimePermission(ctx.packageName, p) } }
        check(Permissions.meshGranted(ctx)) { "nearby permissions missing: reinstall with adb install -g" }
        when (c.vault.state.value) {
            Vault.State.NONE -> check(c.createVault(pin)) { "vault" }
            Vault.State.LOCKED -> { c.vault.unlock(pin); c.onUnlocked() }
            Vault.State.UNLOCKED -> c.onUnlocked()
        }
        if (c.identityStore.current == null) c.identityStore.create(me)
        c.settings.setDiscoverable(true); c.settings.setRelayEnabled(true); c.settings.setOnboarded(true)
        c.settings.setMeshAutoStart(true); c.settings.setSosListen(true)
        MeshService.start(ctx)
        until("mesh running", 30_000) { c.engine.running.value.takeIf { it } }
    }

    private suspend fun incoming(c: AppContainer, peer: String, prefix: String) =
        c.messages.conversation(peer).first().firstOrNull { !it.outgoing && it.createdAt >= since && it.body.startsWith(prefix) }

    private suspend fun delivered(c: AppContainer, id: String) =
        c.db.messages().get(id)?.takeIf { it.state == MessageState.DELIVERED }

    @Test
    fun fieldRun() = runBlocking<Unit> {
        assumeTrue("needs -e role A|B", role == "A" || role == "B")
        val c = MeshApp.container(ins.targetContext)
        ready(c)
        val run = Random.nextInt(1000, 9999) // keeps this run's messages apart from an earlier run's
        log("I am $me (${c.identityStore.current!!.nodeIdHex.take(8)}), looking for $them")

        // 1. Find each other over the air and authenticate.
        val peer = until("found and authenticated $them", 240_000) {
            c.engine.links.value.values.firstOrNull { it.authenticated && it.peerName == them && it.nodeId != null }?.nodeId
        }
        // 2. Friends both ways.
        c.messages.befriend(peer)
        until("friendship mutual", 120_000) { c.db.contacts().get(peer)?.takeIf { it.mutual } }

        // 3. Text and reply.
        if (role == "A") {
            val ids = (1..3).map { c.messages.send(peer, "hello-$it from Alpha")!! }
            for ((i, id) in ids.withIndex()) until("text ${i + 1} delivered (signed receipt)", 90_000) { delivered(c, id) }
            until("Bravo's reply received", 120_000) { incoming(c, peer, "reply-1") }
        } else {
            until("Alpha's 3 texts received", 120_000) { c.messages.conversation(peer).first().count { !it.outgoing && it.createdAt >= since && it.body.startsWith("hello-") }.takeIf { it >= 3 } }
            val id = c.messages.send(peer, "reply-1 from Bravo")!!
            until("reply delivered", 90_000) { delivered(c, id) }
        }

        // 4. A room written well after the link settled (the bug from the field).
        val room = c.messages.joinChannel("ridge", "glacier9", 2L * 60 * 60 * 1000)!!
        delay(8_000)
        suspend fun roomHas(prefix: String) = c.messages.channelMessages(room).first().firstOrNull { !it.outgoing && it.createdAt >= since && it.body.startsWith(prefix) }
        if (role == "A") {
            c.messages.sendToChannel(room, "room-A rope up at the col")!!
            until("room reply from Bravo", 120_000) { roomHas("room-B") }
        } else {
            until("room message from Alpha on a settled link", 120_000) { roomHas("room-A") }
            c.messages.sendToChannel(room, "room-B roger")!!
        }

        // 5. A 70 kB photo, Alpha to Bravo.
        if (role == "A") {
            val bytes = ByteArray(70_000).also { Random(run).nextBytes(it) }
            val id = c.messages.sendMedia(peer, PreparedMedia(bytes, Media.MIME_IMAGE, 640, 480, 0, ByteArray(100), direct = false))!!
            until("photo delivered", 180_000) { delivered(c, id) }
        } else {
            until("photo arrived complete", 180_000) {
                c.db.media().observeForContact(peer).first().firstOrNull { it.state == app.farhop.data.db.MediaState.COMPLETE && !it.outgoing && it.mime == Media.MIME_IMAGE && (c.db.messages().get(it.messageId)?.createdAt ?: 0) >= since }
            }
        }

        // 6. A 2-second voice note, Alpha to Bravo (Opus inside an Ogg-like container).
        if (role == "A") {
            val note = app.farhop.audio.VoiceNote.encode(ByteArray(16_000 * 2 * 2) { (it % 251).toByte() })
            if (note == null) log("SKIP voice note: no Opus encoder on this phone")
            else {
                val id = c.messages.sendMedia(peer, PreparedMedia(note, Media.MIME_NOTE, 1, 1, 2000, ByteArray(0), direct = false))!!
                until("voice note delivered", 120_000) { delivered(c, id) }
            }
        } else {
            val m = until("voice note arrived complete", 120_000) {
                c.db.media().observeForContact(peer).first().firstOrNull { !it.outgoing && it.mime == Media.MIME_NOTE && it.state == app.farhop.data.db.MediaState.COMPLETE && (c.db.messages().get(it.messageId)?.createdAt ?: 0) >= since }
            }
            val decoded = app.farhop.audio.VoiceNote.decode(c.messages.loadMedia(m.id)!!)
            check(decoded != null && decoded.durationMs in 1800..2200) { "voice note decodes to 2 s, got ${decoded?.durationMs}" }
            log("ok: voice note decodes (${decoded!!.durationMs} ms)")
        }

        // 7. Live push-to-talk, the walkie way: friend as channel, hold the talk button 3 s. Both directions,
        //    first with Farhop on screen, then minimised (volume key / notification Talk in a pocket).
        //    Android lends the microphone to a background service only if it took it while on screen,
        //    exactly as a person turning on Walkie mode in the app does.
        c.walkie.start(); c.walkie.setEnabled(true); c.walkie.setChannel(app.farhop.audio.WalkieController.channelKey(peer))
        val screen = androidx.test.core.app.ActivityScenario.launch(app.farhop.MainActivity::class.java)
        until("microphone held by the background service", 30_000) { c.micServiceReady.value.takeIf { it } }
        until("walkie channel hears $them", 60_000) { c.walkie.state.value.endpoints.takeIf { it.isNotEmpty() } }
        var heard = 0L
        val ear = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            c.ptt.state.collect { s -> if (s.mode == app.farhop.audio.PttEngine.Mode.RECEIVING && s.framesReceived > heard) heard = s.framesReceived }
        }
        suspend fun talk(): Long {
            var sent = 0L
            val mouth = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch { c.ptt.state.collect { if (it.framesSent > sent) sent = it.framesSent } }
            c.walkie.buttonDown(); delay(3_000); c.walkie.buttonUp(); delay(1_000)
            mouth.cancel(); log("talked 3 s: $sent voice frames sent, codec ${c.ptt.state.value.codec}")
            return sent
        }
        suspend fun hear(who: String) {
            until("live voice from $who (≥ 50 frames of 20 ms)", 60_000) { heard.takeIf { it >= 50 } }
            until("$who's transmission ended", 20_000) { (c.ptt.state.value.mode != app.farhop.audio.PttEngine.Mode.RECEIVING).takeIf { it } }
            log("heard $heard frames"); heard = 0
        }
        if (role == "A") { check(talk() >= 50) { "Alpha's mic sent too few frames" }; hear("Bravo") }
        else { hear("Alpha"); delay(1_500); check(talk() >= 50) { "Bravo's mic sent too few frames" } }
        delay(3_000)
        log("walkie, minimised")
        screen.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        delay(2_000)
        if (role == "A") { check(talk() >= 50) { "Alpha's mic sent too few frames while minimised" }; hear("Bravo (minimised)") }
        else { hear("Alpha (minimised)"); delay(1_500); check(talk() >= 50) { "Bravo's mic sent too few frames while minimised" } }
        delay(3_000)
        ear.cancel()
        screen.close()

        // 8. SOS: the alarm reaches the friend, then the all-clear. (The receiving phone sounds its alarm.)
        c.sos.start()
        suspend fun sosFrom(cancelled: Boolean) = c.messages.sosEvents().first().firstOrNull { it.senderId == peer && it.cancelled == cancelled && it.at >= since }
        if (role == "A") {
            check(c.sos.trigger("field test, ignore"))
            until("Bravo confirms SOS by a text", 120_000) { incoming(c, peer, "sos-seen") }
            c.sos.cancel()
            until("Bravo confirms the all-clear", 120_000) { incoming(c, peer, "sos-clear") }
        } else {
            val ev = until("SOS from Alpha", 120_000) { sosFrom(cancelled = false) }
            log("SOS note='${ev.note}' battery=${ev.battery}")
            c.messages.send(peer, "sos-seen")
            until("Alpha's all-clear", 120_000) { sosFrom(cancelled = true) }
            c.messages.send(peer, "sos-clear")
        }

        // 9. Map and radar: a dropped pin and a live position.
        if (role == "A") {
            check(c.messages.dropPin(app.farhop.protocol.Waypoint(27.9881, 86.9250, 12, "Base camp", 1, System.currentTimeMillis()), toContactId = null))
            check(c.messages.shareLocationNow { app.farhop.sos.Locator.Fix(27.9890, 86.9260, 9, System.currentTimeMillis(), stale = false) })
            until("Bravo saw both on the map", 120_000) { incoming(c, peer, "map-ok") }
        } else {
            until("Alpha's pin on the map", 120_000) { c.messages.waypoints().first().firstOrNull { it.contactId == peer && it.label == "Base camp" && it.at >= since } }
            until("Alpha's live position on the radar", 120_000) { c.messages.waypoints().first().firstOrNull { it.contactId == peer && it.slot == "live" && it.at >= since } }
            c.messages.send(peer, "map-ok")
        }

        // 10. A group: invite, join, talk both ways.
        if (role == "A") {
            val g = c.messages.createGroup("Rope team", listOf(peer))!!
            until("group message from Bravo", 120_000) { c.messages.groupConversation(g).first().firstOrNull { !it.outgoing && it.createdAt >= since && it.body.startsWith("group-B") } }
            c.messages.sendToGroup(g, "group-A on belay")!!
        } else {
            val g = until("group invite", 120_000) { c.db.groups().all().firstOrNull { it.name == "Rope team" && it.createdAt >= since } }
            c.messages.joinGroup(g.id)
            c.messages.sendToGroup(g.id, "group-B climbing")!!
            until("group message from Alpha", 120_000) { c.messages.groupConversation(g.id).first().firstOrNull { !it.outgoing && it.createdAt >= since && it.body.startsWith("group-A") } }
        }

        // 11. Delete for everyone.
        if (role == "A") {
            val id = c.messages.send(peer, "oops-1 wrong chat")!!
            until("oops delivered", 90_000) { delivered(c, id) }
            check(c.messages.deleteMessage(id, everyone = true))
            until("Bravo confirms the delete", 120_000) { incoming(c, peer, "deleted-ok") }
        } else {
            val m = until("oops arrived", 90_000) { incoming(c, peer, "oops-1") }
            until("oops removed by Alpha", 90_000) { (c.db.messages().get(m.id) == null).takeIf { it } }
            c.messages.send(peer, "deleted-ok")
        }

        // 12. Screens off, Doze forced: the background service must still carry text both ways.
        log("screen off + forced Doze")
        shell("input keyevent KEYCODE_SLEEP"); shell("dumpsys battery unplug"); log(shell("dumpsys deviceidle force-idle").trim())
        try {
            delay(20_000)
            if (role == "A") {
                val id = c.messages.send(peer, "doze-1 from Alpha")!!
                until("text delivered while both phones dozed", 180_000) { delivered(c, id) }
                until("Bravo's dozing reply", 180_000) { incoming(c, peer, "doze-2") }
            } else {
                until("text received while dozing", 180_000) { incoming(c, peer, "doze-1") }
                val id = c.messages.send(peer, "doze-2 from Bravo")!!
                until("dozing reply delivered", 180_000) { delivered(c, id) }
            }
        } finally {
            shell("dumpsys deviceidle unforce"); shell("dumpsys battery reset"); shell("input keyevent KEYCODE_WAKEUP")
        }
        log("ALL STEPS PASSED")
    }
}
