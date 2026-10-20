package app.farhop.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.farhop.MainActivity
import app.farhop.MeshApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Drives the real app the way a person would: passcode, onboarding, then every
 * tab and every screen reachable from it, pressing the buttons that are safe to
 * press on a phone with real neighbours (it never sends an SOS or a friend request).
 * A screen that crashes, hangs or loses its controls fails the walk.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
// Name order: the test that closes the window ("zz…") runs last, so it cannot unsettle the others.
@org.junit.FixMethodOrder(org.junit.runners.MethodSorters.NAME_ASCENDING)
class ScreenWalkTest {
    /** Grants what the permission dialogs would, before the activity starts (no dialogs to tap through). */
    private val perms = object : org.junit.rules.ExternalResource() {
        override fun before() {
            val ins = InstrumentationRegistry.getInstrumentation()
            // Some phones (OPPO) refuse grants from a test; there the APK is installed with `-g` instead.
            (Permissions.mesh() + Permissions.microphone + Permissions.notifications())
                .forEach { p -> runCatching { ins.uiAutomation.grantRuntimePermission(ins.targetContext.packageName, p) } }
        }
    }
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(perms).around(compose)

    private val pin = "258036"

    /** Waits; on a timeout the failure carries what the screen actually showed. */
    private fun waitFor(what: String, timeoutMs: Long, found: () -> Boolean) {
        try { compose.waitUntil(timeoutMs) { found() } }
        catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("waited ${timeoutMs / 1000} s for $what; screen:\n" + runCatching { compose.onRoot(useUnmergedTree = false).printToString() }.getOrDefault("(no screen)"), e)
        }
    }

    /** Lists only draw what is on screen: scroll each scrollable list towards [text] as a person would. */
    private fun scrollListsTo(text: String) {
        val lists = compose.onAllNodes(androidx.compose.ui.test.hasScrollToNodeAction())
        repeat(lists.fetchSemanticsNodes().size) { i ->
            runCatching { lists[i].performScrollToNode(hasText(text, substring = true)) }
        }
    }

    private fun shows(text: String, timeoutMs: Long = 15_000) =
        waitFor("'$text'", timeoutMs) {
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() ||
                run { scrollListsTo(text); compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
        }

    private fun showsIcon(desc: String, timeoutMs: Long = 15_000) =
        waitFor("icon '$desc'", timeoutMs) { compose.onAllNodesWithContentDescription(desc).fetchSemanticsNodes().isNotEmpty() }

    private fun text(t: String): SemanticsNodeInteraction = compose.onAllNodesWithText(t, substring = true).onFirst()
    private fun icon(d: String): SemanticsNodeInteraction = compose.onAllNodesWithContentDescription(d).onFirst()

    /** Scrolls the label into view when it sits in a scrolling screen; sheets and dialogs do not scroll. */
    private fun tap(t: String) {
        shows(t)
        runCatching { text(t).performScrollTo() }
        text(t).performClick(); compose.waitForIdle()
    }
    private fun tapNoScroll(t: String) { shows(t); text(t).performClick(); compose.waitForIdle() }
    private fun tapIcon(d: String) { showsIcon(d); icon(d).performClick(); compose.waitForIdle() }
    private fun back() { Espresso.pressBack(); compose.waitForIdle() }
    private fun tab(label: String) { tapIcon(label); shows(label) }

    /** Exact label inside the open dialog or sheet, not the same label on the screen underneath it. */
    private fun tapInDialog(t: String) {
        val inDialog = hasText(t) and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog())
        waitFor("'$t' in a dialog or sheet", 15_000) { compose.onAllNodes(hasText(t)).fetchSemanticsNodes().isNotEmpty() }
        // Alert dialogs report as dialogs; bottom sheets do not, and there the exact label is the sheet's own.
        val target = if (compose.onAllNodes(inDialog).fetchSemanticsNodes().isNotEmpty()) inDialog else hasText(t)
        compose.onAllNodes(target).onFirst().performClick(); compose.waitForIdle()
    }

    /** Types into the one text field whose own text or placeholder sibling reads [label]. */
    private fun typeInto(field: androidx.compose.ui.test.SemanticsMatcher, value: String) {
        waitFor("a text field", 15_000) { compose.onAllNodes(field).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(field).onFirst().performClick()
        compose.onAllNodes(field).onFirst().performTextInput(value)
        compose.waitForIdle()
    }

    /** Exact match: "6" must hit the key, not "Choose a 6-digit passcode". */
    private fun typePin() = pin.forEach { d ->
        waitFor("key $d", 15_000) { compose.onAllNodesWithText(d.toString()).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText(d.toString()).onFirst().performClick(); compose.waitForIdle()
    }

    /** Fresh install → onboarding; an earlier run in this process → already in; locked → passcode. */
    private fun getIn() {
        fun on(t: String) = compose.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty()
        fun inside() = compose.onAllNodesWithContentDescription("Settings").fetchSemanticsNodes().isNotEmpty()
        val gates = listOf("Choose a 6-digit passcode", "Enter it once more", "Enter your passcode", "What should people call you?", "YOUR FINGERPRINT", "Who can see you", "Four permissions")
        val deadline = System.currentTimeMillis() + 120_000
        // React to whatever is on screen until the tabs show: each step may take seconds (key generation, vault sealing).
        while (!inside()) {
            check(System.currentTimeMillis() < deadline) { "never reached the tabs; screen:\n" + compose.onRoot().printToString() }
            compose.waitUntil(30_000) { inside() || gates.any(::on) }
            when {
                inside() -> Unit
                on("Enter it once more") -> { typePin(); waitFor("the vault to seal", 60_000) { !on("Enter it once more") } }
                on("Choose a 6-digit passcode") -> { typePin(); compose.waitUntil(15_000) { !on("Choose a 6-digit passcode") } }
                on("Enter your passcode") -> { typePin(); compose.waitUntil(15_000) { !on("Enter your passcode") } }
                // Sealing the vault swaps the whole onboarding screen once more: let that settle before typing.
                on("What should people call you?") -> if (run { Thread.sleep(1_500); on("What should people call you?") }) {
                    // The step slides in: type only once the field takes text, and only tap once the button wakes up.
                    typeInto(hasSetTextAction(), "Walker")
                    waitFor("name accepted", 10_000) { compose.onAllNodes(hasText("Create my identity") and androidx.compose.ui.test.isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                    tap("Create my identity"); shows("YOUR FINGERPRINT", 30_000)
                }
                on("YOUR FINGERPRINT") -> { tap("Continue"); shows("Who can see you") }
                on("Who can see you") -> { tap("Only friends"); tap("Continue"); shows("Four permissions") }
                on("Four permissions") -> { tap("Start the mesh"); compose.waitUntil(30_000) { inside() } }
            }
        }
    }

    @Test
    fun everyScreenOpensAndItsControlsWork() {
        getIn()
        val c = MeshApp.container(compose.activity)

        // ---- Chats: status, add friend, create group, rooms end to end
        tab("Chats")
        tapIcon("Add a friend"); shows("Add a friend"); shows("Create a group")
        tap("Create a group"); shows("New group")
        // Without friends it explains why; with friends it offers them. Either way the name field is there.
        shows("Group name"); back()
        tab("Chats")

        tap("+ Join a room"); shows("Join a channel")
        typeInto(hasText("Channel name") and hasSetTextAction(), "walktest")
        typeInto(hasText("Passphrase", substring = true) and hasSetTextAction(), "sunrise42")
        tapInDialog("Join")
        shows("Message the room")
        typeInto(hasSetTextAction(), "tea at six")
        tapIcon("Send")
        shows("tea at six")
        tapNoScroll("Leave"); shows("Leave #walktest?"); tapInDialog("Leave")
        shows("+ Join a room")
        tab("Chats")

        // ---- People
        tab("People")
        shows("Let new people find me")
        // Only offered while scanning is duty-cycled.
        if (compose.onAllNodesWithText("Search harder", substring = true).fetchSemanticsNodes().isNotEmpty()) tap("Search harder for 10 min")

        // ---- Talk and the full-screen walkie
        tab("Talk")
        shows("Pick a friend")
        tap("Full-screen walkie")
        showsIcon("Push to talk"); showsIcon("Change channel")
        tapIcon("Change channel"); shows("Channel"); back()
        tapIcon("Close walkie")
        tab("Talk")

        // ---- Field: night mode both ways, radar, pin dialog, map
        tab("Field")
        shows("hold 2 s")
        tapIcon("Night mode"); tapIcon("Day colours"); showsIcon("Night mode")
        tap("RADAR"); shows("Radar")
        tapIcon("Drop a pin"); shows("Drop pin"); tapInDialog("Cancel")
        tapIcon("Open the map"); showsIcon("Import a map pack"); back()
        shows("Radar"); back()
        tab("Field")

        // ---- Settings: every switch flips and flips back; sub-screens open
        tab("Settings")
        shows("My code")
        val before = runBlocking { c.settings.current() }
        // Advanced is folded away; its exact label "Show" opens it.
        compose.onAllNodesWithText("Show").onFirst().performScrollTo().performClick(); compose.waitForIdle()
        shows("Keep running in the background")
        listOf(
            "Keep running in the background",
            "Let new people find me", "Share my position with friends", "Private notifications", "Block screenshots",
            "Night mode", "Listen for SOS calls", "Play voice notes from starred friends out loud", "Carry messages for others",
        ).forEach { title ->
            tap(title); compose.waitForIdle()
            tap(title); compose.waitForIdle()
        }
        val after = runBlocking { c.settings.current() }
        assertEquals("every setting back where it was", before, after)

        tap("How to use Farhop"); shows("Share the Farhop app with a friend"); back()
        tab("Settings")
        tap("Trip pack"); shows("Make the code"); back()
        tab("Settings")
    }

    @Test
    fun rotateOnRadar() {
        getIn(); tab("Field"); tap("RADAR"); shows("Radar")
        compose.activityRule.scenario.recreate(); shows("Radar")
    }

    @Test
    fun rotateOnHelp() {
        getIn(); tab("Settings"); tap("How to use Farhop"); shows("Share the Farhop app with a friend")
        compose.activityRule.scenario.recreate(); shows("Share the Farhop app with a friend")
    }

    @Test
    fun rotateOnRoomOpenedFromList() {
        getIn(); tab("Chats")
        tap("+ Join a room"); shows("Join a channel")
        typeInto(hasText("Channel name") and hasSetTextAction(), "listed")
        typeInto(hasText("Passphrase", substring = true) and hasSetTextAction(), "sunrise42")
        tapInDialog("Join"); shows("Message the room")
        tapIcon("Back"); shows("+ Join a room")
        Thread.sleep(600) // let the back transition finish before tapping the row
        tap("#listed"); shows("Message the room")
        compose.activityRule.scenario.recreate(); shows("Message the room")
    }

    /** Live state that changes several times a second redraws the screen non-stop and costs battery. */
    @Test
    fun liveStateIsQuietWhileNothingHappens() {
        getIn()
        val c = MeshApp.container(compose.activity)
        waitFor("the mesh to start", 30_000) { c.engine.running.value }
        Thread.sleep(3_000)
        val flows = mapOf(
            "links" to c.engine.links, "endpoints" to c.engine.endpoints, "transport" to c.engine.transportState,
            "powerTier" to c.engine.powerTier, "schedule" to c.engine.schedule, "discovering" to c.engine.discovering,
            "settings" to c.settings.settings, "unread" to c.messages.unreadCount(),
            "carried" to c.db.bundles().observeCarriedCount(), "own" to c.db.bundles().observeOwnQueuedCount(), "held" to c.db.bundles().observeHeldBytes(),
        )
        val counts = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
        flows.forEach { (k, f) -> scope.launch { f.collect { counts.merge(k, 1, Int::plus) } } }
        Thread.sleep(15_000)
        scope.cancel()
        val report = flows.keys.joinToString { "$it=${counts[it] ?: 0}" }
        android.util.Log.w("LIVESTATE", report)
        // One initial value each plus the odd real change; dozens in 15 s is a redraw loop.
        flows.keys.forEach { k -> assertTrue("$k changed ${counts[k]} times in 15 s ($report)", (counts[k] ?: 0) <= 10) }
    }

    /** Minimised, then with its window gone (swiped away): the mesh and its service keep going. */
    @Test
    fun zzMeshKeepsRunningWhenMinimisedAndClosed() {
        getIn()
        val c = MeshApp.container(compose.activity)
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        fun serviceUp(): Boolean {
            @Suppress("DEPRECATION")
            val list = (ctx.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getRunningServices(50)
            return list.any { it.service.className == app.farhop.service.MeshService::class.java.name && it.foreground }
        }
        waitFor("the mesh to start", 30_000) { c.engine.running.value && serviceUp() }

        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED) // Home button
        Thread.sleep(10_000)
        assertEquals("mesh running while minimised", true, c.engine.running.value)
        assertEquals("foreground service while minimised", true, serviceUp())

        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.DESTROYED) // window closed
        Thread.sleep(10_000)
        assertEquals("mesh running with the window closed", true, c.engine.running.value)
        assertEquals("foreground service with the window closed", true, serviceUp())
    }

    /** Turning the phone (or Android rebuilding the screen) while a room is open must not crash. */
    @Test
    fun aRoomSurvivesRotationAndClosing() {
        getIn()
        tab("Chats")
        tap("+ Join a room"); shows("Join a channel")
        typeInto(hasText("Channel name") and hasSetTextAction(), "spin")
        typeInto(hasText("Passphrase", substring = true) and hasSetTextAction(), "sunrise42")
        tapInDialog("Join")
        shows("Message the room")
        compose.activityRule.scenario.recreate()
        shows("Message the room")
        tapIcon("Back"); shows("+ Join a room")
        tap("#spin"); shows("Message the room")
        tapNoScroll("Leave"); shows("Leave #spin?"); tapInDialog("Leave")
        shows("+ Join a room")
    }

    @Test
    fun aSettingSurvivesLeavingTheScreen() {
        getIn()
        val c = MeshApp.container(compose.activity)
        tab("Settings")
        val was = runBlocking { c.settings.current().privateNotifications }
        tap("Private notifications")
        tab("Chats"); tab("Settings")
        compose.waitUntil(5_000) { runBlocking { c.settings.current().privateNotifications } != was }
        assertNotEquals(was, runBlocking { c.settings.current().privateNotifications })
        tap("Private notifications")
        compose.waitUntil(5_000) { runBlocking { c.settings.current().privateNotifications } == was }
    }
}
