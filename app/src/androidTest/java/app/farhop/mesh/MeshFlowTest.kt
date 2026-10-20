package app.farhop.mesh

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.farhop.audio.VoiceNote
import app.farhop.data.SettingsRepository
import app.farhop.data.db.MeshDatabase
import app.farhop.data.db.MessageState
import app.farhop.identity.IdentityStore
import app.farhop.media.MediaFiles
import app.farhop.media.PreparedMedia
import app.farhop.protocol.BundleKind
import app.farhop.protocol.Frame
import app.farhop.protocol.FrameType
import app.farhop.protocol.Media
import app.farhop.protocol.SosBody
import app.farhop.protocol.Waypoint
import app.farhop.protocol.Wire
import app.farhop.security.Crypto
import app.farhop.security.SecretBox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random

/**
 * Two complete Farhop engines in one process, joined by a loopback radio:
 * every user-facing flow end to end on a real phone (Room, Bouncy Castle,
 * MediaCodec), without a second device.
 */
@RunWith(AndroidJUnit4::class)
class MeshFlowTest {
    private class PlainBox : SecretBox {
        override fun wrap(plaintext: ByteArray, aad: ByteArray) = plaintext.copyOf()
        override fun unwrap(blob: ByteArray, aad: ByteArray) = blob.copyOf()
    }

    private class Phone(val name: String, ctx: Context, scope: CoroutineScope, val transport: LoopbackTransport, settings: SettingsRepository) {
        val db: MeshDatabase = Room.inMemoryDatabaseBuilder(ctx, MeshDatabase::class.java).allowMainThreadQueries().build()
        val identity = IdentityStore(ctx, PlainBox(), fileName = "test-identity-$name.bin")
        val files = MediaFiles(ctx, PlainBox(), dirName = "test-media-$name")
        val engine = MeshEngine(scope, identity, transport, db, settings, PlainBox(), files)
        val id: String get() = identity.current!!.nodeIdHex
    }

    private lateinit var ctx: Context
    private lateinit var scope: CoroutineScope
    private lateinit var a: Phone
    private lateinit var b: Phone
    private lateinit var settings: SettingsRepository

    @Before
    fun up() = runBlocking {
        ctx = InstrumentationRegistry.getInstrumentation().targetContext
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        settings = SettingsRepository(ctx)
        settings.setDiscoverable(true); settings.setRelayEnabled(true); settings.setSosListen(true)
        val (ta, tb) = LoopbackTransport.pair(scope)
        a = Phone("A", ctx, scope, ta, settings); b = Phone("B", ctx, scope, tb, settings)
        File(ctx.filesDir, "test-identity-A.bin").delete(); File(ctx.filesDir, "test-identity-B.bin").delete()
        a.identity.create("Alice"); b.identity.create("Bob")
        a.engine.start(); b.engine.start()
    }

    @After
    fun down() {
        a.engine.stop(); b.engine.stop()
        scope.cancel()
        a.db.close(); b.db.close()
    }

    private suspend fun <T> until(timeoutMs: Long = 20_000, what: String, probe: suspend () -> T?): T = withTimeout(timeoutMs) {
        while (true) { probe()?.let { return@withTimeout it }; delay(100) }
        @Suppress("UNREACHABLE_CODE") throw IllegalStateException(what)
    }

    private suspend fun linked() {
        until(what = "A sees B authenticated") { a.engine.links.value.values.firstOrNull { it.authenticated && it.nodeId == b.id } }
        until(what = "B sees A authenticated") { b.engine.links.value.values.firstOrNull { it.authenticated && it.nodeId == a.id } }
    }

    private suspend fun befriend() {
        linked()
        assertTrue(a.engine.consent(b.id))
        until(what = "B gets the request") { b.db.contacts().get(a.id)?.takeIf { it.consentTheirs } }
        assertTrue(b.engine.consent(a.id))
        until(what = "A sees mutual") { a.db.contacts().get(b.id)?.takeIf { it.mutual } }
        until(what = "B sees mutual") { b.db.contacts().get(a.id)?.takeIf { it.mutual } }
        until(what = "links flagged friend") { a.engine.links.value.values.firstOrNull { it.friend } }
    }

    @Test
    fun strangersLinkAndAuthenticateBothWays() = runBlocking { linked() }

    @Test
    fun friendRequestAndAcceptMakeItMutual() = runBlocking { befriend() }

    @Test
    fun textIsDeliveredAcknowledgedAndChainConfirmed() = runBlocking {
        befriend()
        val id = a.engine.sendText(b.id, "hello over the loopback 🙂")!!
        val got = until(what = "B receives the text") { b.db.messages().get(id) }
        assertEquals(a.id, got.contactId)
        until(what = "A sees DELIVERED") { a.db.messages().get(id)?.takeIf { it.state == MessageState.DELIVERED } }
        // After the ping round trip both sides hold a confirmed chain and the next text uses it.
        until(what = "chain confirmed on A") { a.db.chains().all().firstOrNull { it.confirmedAt != null } }
        until(what = "chain confirmed on B") { b.db.chains().all().firstOrNull { it.confirmedAt != null } }
        val id2 = a.engine.sendText(b.id, "second")!!
        until(what = "second text delivered") { a.db.messages().get(id2)?.takeIf { it.state == MessageState.DELIVERED } }
        val bundle = Wire.decode(a.db.bundles().get(id2)!!.bytes)!!.bundle!!
        assertNotNull("second text sealed with the confirmed chain", bundle.h.chain)
    }

    @Test
    fun textFromNonFriendIsRefused() = runBlocking {
        linked()
        assertNull(a.engine.sendText(b.id, "should not go"))
    }

    @Test
    fun photoCompletesEvenWhenSomeSlicesAreLost() = runBlocking {
        befriend()
        val bytes = ByteArray(70_000).also { Random(3).nextBytes(it) }
        // Drop every third MEDIA_CHUNK frame from A to B: repair symbols must cover it.
        var seen = 0
        a.transport.drop = { f -> val fr = Wire.decode(f); if (fr?.t == FrameType.BUNDLE && fr.bundle?.h?.kind == BundleKind.MEDIA_CHUNK) (++seen % 3 == 0) else false }
        val msgId = a.engine.sendMedia(b.id, PreparedMedia(bytes, Media.MIME_IMAGE, 640, 480, 0, ByteArray(100), direct = false))!!
        val media = until(timeoutMs = 60_000, what = "B completes the photo") { b.db.media().forMessage(msgId)?.takeIf { it.state == app.farhop.data.db.MediaState.COMPLETE } }
        assertTrue("some slices were dropped", a.transport.droppedFrames > 0)
        assertTrue(bytes.contentEquals(b.files.read(media.id)!!))
        until(what = "A sees the photo delivered") { a.db.messages().get(msgId)?.takeIf { it.state == MessageState.DELIVERED } }
        Unit
    }

    @Test
    fun voiceNoteTravelsAndDecodes() = runBlocking {
        befriend()
        val pcm = ByteArray(16_000 * 2 * 2) { (it % 251).toByte() } // 2 s
        val note = VoiceNote.encode(pcm) ?: return@runBlocking // no Opus encoder on this phone: nothing to test
        val msgId = a.engine.sendMedia(b.id, PreparedMedia(note, Media.MIME_NOTE, 1, 1, 2000, ByteArray(0), direct = false))!!
        val media = until(what = "B completes the note") { b.db.media().forMessage(msgId)?.takeIf { it.state == app.farhop.data.db.MediaState.COMPLETE } }
        val decoded = VoiceNote.decode(b.files.read(media.id)!!)
        assertNotNull(decoded)
        assertTrue(decoded!!.durationMs in 1900..2100)
    }

    @Test
    fun deleteForEveryoneRemovesOnBothPhones() = runBlocking {
        befriend()
        val id = a.engine.sendText(b.id, "oops")!!
        until(what = "B has it") { b.db.messages().get(id) }
        assertTrue(a.engine.deleteMessage(id, everyone = true))
        until(what = "B removed it") { if (b.db.messages().get(id) == null) true else null }
        assertNull(a.db.messages().get(id))
    }

    @Test
    fun channelRoomIsSharedByPassphrase() = runBlocking {
        linked()
        val ca = a.engine.joinChannel("basecamp", "sunrise", 60L * 60 * 1000)!!
        val cb = b.engine.joinChannel("BaseCamp", "sunrise", 60L * 60 * 1000)!!
        assertEquals(ca, cb)
        val id = a.engine.sendChannelText(ca, "tea at six")!!
        val got = until(what = "B reads the room") { b.db.messages().get(id) }
        assertEquals(cb, got.channelId)
    }

    /**
     * A congested radio loses one AUTH: one side is authenticated, the other is stuck mid-handshake
     * and discards everything. The stuck side must give up and relink, and a message the
     * authenticated side "sent" into the half-open link must still arrive.
     */
    @Test
    fun halfOpenHandshakeHealsAndItsMailStillArrives() = runBlocking {
        befriend()
        a.transport.breakLink()
        until(what = "links gone") { if (a.engine.links.value.isEmpty() && b.engine.links.value.isEmpty()) true else null }
        var loseOne = true
        b.transport.drop = { f -> loseOne && Wire.decode(f)?.t == FrameType.AUTH && run { loseOne = false; true } }
        a.transport.reconnectAfterDisconnectMs = 500; b.transport.reconnectAfterDisconnectMs = 500
        a.transport.reconnect()
        until(what = "B authenticated") { b.engine.links.value.values.firstOrNull { it.authenticated } }
        assertTrue("A stuck mid-handshake", a.engine.links.value.values.none { it.authenticated })
        val id = b.engine.sendText(a.id, "through a half-open link")!!
        val got = until(timeoutMs = 60_000, what = "A gets it after the link heals") { a.db.messages().get(id) }
        assertEquals(b.id, got.contactId)
        until(what = "B sees DELIVERED") { b.db.messages().get(id)?.takeIf { it.state == MessageState.DELIVERED } }
        Unit
    }

    /** Push-to-talk: three seconds held on A must arrive as live voice frames on B. */
    @Test
    fun liveVoiceReachesTheFriend() = runBlocking {
        befriend()
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(ctx.packageName, android.Manifest.permission.RECORD_AUDIO)
        val pa = app.farhop.audio.PttEngine(ctx, scope, a.engine, app.farhop.audio.Transcriber(ctx, settings))
        val pb = app.farhop.audio.PttEngine(ctx, scope, b.engine, app.farhop.audio.Transcriber(ctx, settings))
        val ep = until(what = "A's friend link") { a.engine.links.value.values.firstOrNull { it.friend }?.endpointId }
        var heard = 0L
        var sent = 0L
        val watch = scope.launch {
            launch { pb.state.collect { if (it.framesReceived > heard) heard = it.framesReceived } }
            launch { pa.state.collect { if (it.framesSent > sent) sent = it.framesSent } }
        }
        pa.startTalking(ep, b.id)
        delay(3_000)
        pa.stopTalking()
        delay(1_500)
        watch.cancel()
        assertTrue("A sent $sent frames in 3 s", sent >= 100)
        assertTrue("B heard $heard frames", heard >= 100)
        pa.release(); pb.release()
    }

    /** The race the room test used to win by luck: summaries swapped first, the message written after. */
    @Test
    fun roomMessageWrittenLongAfterLinkingStillArrives() = runBlocking {
        linked()
        delay(2_000) // both summaries are in: each side's "what the peer lacks" is settled and empty
        val ca = a.engine.joinChannel("ridge", "glacier9", 60L * 60 * 1000)!!
        b.engine.joinChannel("ridge", "glacier9", 60L * 60 * 1000)!!
        val id = a.engine.sendChannelText(ca, "rope up at the col")!!
        val got = until(timeoutMs = 10_000, what = "B reads a room message sent on a settled link") { b.db.messages().get(id) }
        assertEquals(ca, got.channelId)
    }

    @Test
    fun sosReachesFriendsAndTheUniversalChannel() = runBlocking {
        befriend()
        assertTrue(a.engine.sendSos(SosBody(lat = 12.9716, lon = 77.5946, accuracyM = 10, battery = 55, note = "ankle", at = System.currentTimeMillis())))
        val ev = until(what = "B records the SOS") { b.db.sos().observeRecent(0).first().firstOrNull { it.senderId == a.id && !it.cancelled } }
        assertEquals(55, ev.battery)
        assertTrue(ev.lat != null)
        assertTrue(a.engine.sendSos(SosBody(at = System.currentTimeMillis(), cancel = true)))
        until(what = "B sees the all-clear") { b.db.sos().observeRecent(0).first().firstOrNull { it.senderId == a.id && it.cancelled } }
        Unit
    }

    @Test
    fun waypointPingShowsOnTheFriendsRadar() = runBlocking {
        befriend()
        assertTrue(a.engine.sendWaypoint(Waypoint(51.5, -0.12, 8, "Bridge", 1, System.currentTimeMillis())))
        val w = until(what = "B stores the pin") { b.db.waypoints().observeRecent(0).first().firstOrNull { it.contactId == a.id } }
        assertEquals("Bridge", w.label)
    }

    @Test
    fun messageWaitsThroughALinkDropAndArrivesAfterReconnect() = runBlocking {
        befriend()
        a.transport.breakLink()
        until(what = "links gone") { if (a.engine.links.value.isEmpty()) true else null }
        val id = a.engine.sendText(b.id, "patience")!!
        delay(500)
        assertNull("not delivered while apart", b.db.messages().get(id))
        a.transport.reconnect()
        until(what = "re-authenticated") { a.engine.links.value.values.firstOrNull { it.authenticated } }
        until(what = "delivered after reconnect") { b.db.messages().get(id) }
        Unit
    }
}
