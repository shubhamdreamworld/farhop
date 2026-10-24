package app.farhop.ai

import android.util.Log
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.farhop.MainActivity
import app.farhop.MeshApp
import app.farhop.protocol.AiJob
import app.farhop.security.Vault
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Tier B on a phone without Gemini Nano (log tag AIBENCH):
 *  - `-e ai download -e model QWEN_1_5B`: taps Settings → On-device AI → Download, as a person would,
 *    and waits for the model file (minutes over Wi-Fi);
 *  - `-e ai bench`: translates ten short field messages with every downloaded model and logs the
 *    time of each (the first includes loading the model) and the text, to choose the default.
 * Skipped without `-e ai`.
 */
@RunWith(AndroidJUnit4::class)
class AiModelTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val pin = "258036"

    /** Unlocks in this process before the activity starts, so no passcode is typed on the screen. */
    private val unlock = object : org.junit.rules.ExternalResource() {
        override fun before() = runBlocking {
            val c = MeshApp.container(ins.targetContext)
            when (c.vault.state.value) {
                Vault.State.LOCKED -> { val r = c.vault.unlock(pin); check(r == Vault.Attempt.Success) { "unlock: $r (never retried: wrong tries erase the app)" }; c.onUnlocked() }
                Vault.State.UNLOCKED -> c.onUnlocked()
                Vault.State.NONE -> error("set up Farhop first (TwoPhoneTest)")
            }
        }
    }
    private val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(unlock).around(compose)

    private fun log(msg: String) = Log.w("AIBENCH", msg)

    /** A model only runs on screen; some phones turn the screen off after 30 s whatever "stay on" says. */
    private fun keepScreenOn() = compose.activity.runOnUiThread { compose.activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }

    @Test
    fun downloadFromSettings() {
        assumeTrue(args.getString("ai") == "download")
        keepScreenOn()
        val spec = LocalModelSpec.valueOf(args.getString("model") ?: LocalModelSpec.DEFAULT.name)
        val c = MeshApp.container(compose.activity)
        fun has(t: String) = compose.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty()
        fun tap(t: String) { compose.waitUntil(20_000) { has(t) }; runCatching { compose.onAllNodesWithText(t, substring = true).onFirst().performScrollTo() }; compose.onAllNodesWithText(t, substring = true).onFirst().performClick(); compose.waitForIdle() }
        compose.waitUntil(60_000) { compose.onAllNodesWithContentDescription("Settings").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithContentDescription("Settings").onFirst().performClick(); compose.waitForIdle()
        tap("Built-in AI")
        tap(spec.label)
        compose.waitUntil(10_000) { c.localModel.spec.value == spec }
        if (!c.localModel.downloaded(spec)) {
            if (c.localModel.status.value != AiStatus.DOWNLOADING) tap("Download (${spec.mb} MB)")
            val t0 = System.currentTimeMillis()
            log("downloading ${spec.label} (${spec.mb} MB) from Settings")
            // Watch the model, not the screen: a 1.5 GB download outlasts many screen redraws.
            var lastPct = -1
            val deadline = System.currentTimeMillis() + 60 * 60_000L
            while (!c.localModel.downloaded(spec)) {
                check(System.currentTimeMillis() < deadline) { "download not finished in an hour" }
                check(c.localModel.status.value == AiStatus.DOWNLOADING || c.localModel.downloaded(spec)) { "download stopped: ${c.localModel.status.value}" }
                val pct = (c.localModel.progress.value * 100).toInt()
                if (pct / 10 != lastPct / 10) { lastPct = pct; log("download $pct %") }
                Thread.sleep(2_000)
            }
            log("downloaded ${spec.label} in ${(System.currentTimeMillis() - t0) / 1000} s, ${c.localModel.sizeMb(spec)} MB on the phone")
        } else log("${spec.label} already downloaded (${c.localModel.sizeMb(spec)} MB)")
        compose.waitUntil(30_000) { has("Downloaded ·") }
        log("Settings shows: Downloaded · ${c.localModel.sizeMb(spec)} MB")
    }

    /** `-e ai cancel`: stops a running model download (what the Cancel button under the progress bar does). */
    @Test
    fun cancelDownload() {
        assumeTrue(args.getString("ai") == "cancel")
        val c = MeshApp.container(compose.activity)
        log("status before: ${c.localModel.status.value}")
        c.localModel.cancelDownload()
        Thread.sleep(2_000)
        log("status after cancel: ${c.localModel.status.value}; ${c.localModel.spec.value.label} downloaded=${c.localModel.downloaded(c.localModel.spec.value)}")
    }

    @Test
    fun bench() = runBlocking {
        assumeTrue(args.getString("ai") == "bench")
        keepScreenOn()
        val c = MeshApp.container(compose.activity)
        val toHindi = listOf(
            "Meet at the col at 4 pm, bring the rope.",
            "Water is finished, meet at the lower camp.",
            "Rahul twisted his ankle, we need help near the bridge.",
            "Storm coming from the west, go down now.",
            "I am fine, battery 20%, will message at 6.",
        )
        val toEnglish = listOf(
            "पानी खत्म हो गया है, नीचे वाले कैंप पर मिलो।",
            "बारिश तेज़ है, हम पुल के पास रुके हैं।",
            "मेरा फोन बंद होने वाला है, सुबह 7 बजे मिलते हैं।",
            "रास्ता बंद है, दूसरी तरफ से आओ।",
            "सब ठीक है, चिंता मत करो।",
        )
        val before = c.localModel.spec.value
        log("nano status ${c.nano.status.value}")
        for (spec in LocalModelSpec.entries.filter { c.localModel.downloaded(it) }) {
            c.localModel.setEnabled(true)
            c.localModel.choose(spec)
            withTimeout(20_000) { while (c.localModel.spec.value != spec || c.localModel.status.value != AiStatus.READY) delay(100) }
            if (c.nano.status.value == AiStatus.READY) { log("SKIP: this phone answers with Gemini Nano"); return@runBlocking }
            val times = ArrayList<Long>()
            for ((i, text) in (toHindi.map { it to "Hindi" } + toEnglish.map { it to "English" }).withIndex()) {
                val t = System.currentTimeMillis()
                val a = c.meshAi.runLocal(AiJob(ByteArray(8) { i.toByte() }, AiJob.TRANSLATE, text.first, text.second))
                val ms = System.currentTimeMillis() - t
                if (i > 0) times += ms
                log("${spec.name} #$i → ${text.second} ${ms} ms${if (i == 0) " (with model load)" else ""} tier=${a.tier} | ${text.first} | ${a.result ?: "ERROR " + a.error}")
            }
            times.sort()
            log("${spec.name} SUMMARY median ${times[times.size / 2]} ms, max ${times.last()} ms (warm, n=${times.size})")
        }
        c.localModel.choose(before)
    }
}
