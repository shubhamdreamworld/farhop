package app.farhop.transport

import app.farhop.transport.NetworkHealth.Fix
import app.farhop.transport.NetworkHealth.Severity
import app.farhop.transport.NetworkHealth.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkHealthTest {

    // ---- backoff ------------------------------------------------------------

    @Test
    fun backoffGrowsThenCaps() {
        val p = NetworkHealth.RecoveryPlanner()
        assertEquals(1_000L, p.nextDelayMs())
        assertEquals(5_000L, p.nextDelayMs())
        assertEquals(30_000L, p.nextDelayMs())
        assertEquals(120_000L, p.nextDelayMs())
        assertEquals(120_000L, p.nextDelayMs())
        assertEquals(5, p.attempts)
    }

    @Test
    fun backoffResetsWhenRadioIsHealthy() {
        val p = NetworkHealth.RecoveryPlanner()
        repeat(3) { p.nextDelayMs() }
        p.onHealthy(now = 10_000)
        assertEquals(0, p.attempts)
        assertEquals(1_000L, p.nextDelayMs())
    }

    // ---- stuck detection ----------------------------------------------------

    private fun planner() = NetworkHealth.RecoveryPlanner(windowMs = 60_000, stuckWindows = 4, stuckAfterMs = 5 * 60_000)

    @Test
    fun dutyCycledWindowsThatFindNobodyCountAsEmpty() {
        val p = planner()
        var t = 0L
        p.onRestarted(t)
        repeat(3) {
            p.onDiscovering(true, t); t += 3_000
            p.onDiscovering(false, t); t += 27_000
        }
        assertEquals(3, p.emptyWindows)
        assertFalse(p.tick(t, anyLinks = false))
        p.onDiscovering(true, t); t += 3_000
        p.onDiscovering(false, t)
        assertEquals(4, p.emptyWindows)
        // Four empty windows but only two minutes in: not stuck yet.
        assertFalse(p.tick(t, anyLinks = false))
        t += 5 * 60_000
        assertTrue(p.tick(t, anyLinks = false))
    }

    @Test
    fun aFoundPeerResetsTheEmptyCount() {
        val p = planner()
        var t = 0L
        p.onRestarted(t)
        repeat(3) {
            p.onDiscovering(true, t); t += 3_000
            p.onDiscovering(false, t); t += 27_000
        }
        p.onDiscovering(true, t)
        p.onFound()
        t += 3_000
        p.onDiscovering(false, t)
        assertEquals(0, p.emptyWindows)
        t += 10 * 60_000
        assertFalse(p.tick(t, anyLinks = false))
    }

    @Test
    fun continuousScanIsSplitIntoWindowsByTick() {
        val p = planner()
        var t = 0L
        p.onRestarted(t)
        p.onDiscovering(true, t)
        // Every 15 s tick, like the doctor; windows close every 60 s.
        while (t < 4 * 60_000) {
            t += 15_000
            assertFalse("not stuck at $t", p.tick(t, anyLinks = false))
        }
        assertEquals(4, p.emptyWindows)
        while (t < 5 * 60_000) { t += 15_000; p.tick(t, anyLinks = false) }
        assertTrue(p.tick(t, anyLinks = false))
    }

    @Test
    fun liveLinksMeanNeverStuck() {
        val p = planner()
        var t = 0L
        p.onRestarted(t)
        p.onDiscovering(true, t)
        while (t < 20 * 60_000) {
            t += 15_000
            assertFalse(p.tick(t, anyLinks = true))
        }
        assertEquals(0, p.emptyWindows)
        // The clock restarts from the last moment a link was up.
        assertFalse(p.tick(t + 4 * 60_000, anyLinks = false))
    }

    @Test
    fun restartStartsCountingAfresh() {
        val p = planner()
        var t = 0L
        p.onRestarted(t)
        p.onDiscovering(true, t)
        var stuck = false
        while (t < 6 * 60_000) { t += 15_000; stuck = p.tick(t, anyLinks = false) }
        assertTrue(stuck)
        p.onRestarted(t)
        assertEquals(0, p.emptyWindows)
        assertFalse(p.tick(t + 60_000, anyLinks = false))
    }

    // ---- flapping -----------------------------------------------------------

    @Test
    fun repeatedLinkFailuresWithoutASuccessAreFlapping() {
        val f = NetworkHealth.FlapDetector(windowMs = 120_000, threshold = 6)
        var t = 1_000_000L
        repeat(5) { f.onConnectFailed(t); t += 1_000 }
        assertFalse(f.flapping(t))
        f.onConnectFailed(t)
        assertTrue(f.flapping(t))
        // Failures older than the window fall out.
        assertFalse(f.flapping(t + 121_000))
        // A success clears the slate.
        repeat(6) { f.onConnectFailed(t) }
        f.onConnected(t)
        assertFalse(f.flapping(t))
    }

    // ---- diagnosis ----------------------------------------------------------

    private val fine = Snapshot(sdk = 34, transportStarted = true)

    @Test
    fun healthyPhoneHasNoProblems() {
        assertTrue(NetworkHealth.diagnose(fine).isEmpty())
    }

    @Test
    fun bluetoothOffIsBlockingWithAOneTapFix() {
        val ps = NetworkHealth.diagnose(fine.copy(bluetoothOn = false))
        assertEquals(listOf("bluetooth-off"), ps.map { it.id })
        assertEquals(Severity.BLOCKING, ps[0].severity)
        assertEquals(Fix.TurnOnBluetooth, ps[0].fix)
        assertFalse(ps[0].selfHealing)
        assertFalse(ps[0].dismissible)
    }

    @Test
    fun missingPermissionComesFirstAndCarriesTheList() {
        val ps = NetworkHealth.diagnose(fine.copy(bluetoothOn = false, missingPermissions = listOf("android.permission.BLUETOOTH_SCAN")))
        assertEquals(listOf("permissions", "bluetooth-off"), ps.map { it.id })
        assertEquals(Fix.GrantPermissions(listOf("android.permission.BLUETOOTH_SCAN")), ps[0].fix)
    }

    @Test
    fun locationOnlyMattersOnAndroid10And11() {
        assertTrue(NetworkHealth.diagnose(fine.copy(sdk = 34, locationOn = false)).isEmpty())
        val ps = NetworkHealth.diagnose(fine.copy(sdk = 30, locationOn = false))
        assertEquals(listOf("location-off"), ps.map { it.id })
        assertEquals(Fix.TurnOnLocation, ps[0].fix)
    }

    @Test
    fun radioFailureIsSelfHealingUntilItKeepsFailing() {
        val early = NetworkHealth.diagnose(fine.copy(lastFailure = "Bluetooth stumbled.", retryInMs = 4_600, attempts = 1)).single()
        assertEquals("radio", early.id)
        assertEquals(Severity.DEGRADED, early.severity)
        assertTrue(early.selfHealing)
        assertEquals(Fix.Automatic, early.fix)
        assertTrue(early.detail.startsWith("Restarting in 5 s (try 2)."))

        val stubborn = NetworkHealth.diagnose(fine.copy(lastFailure = "Bluetooth stumbled.", retryInMs = 120_000, attempts = 4)).single()
        assertEquals(Fix.RetryNow, stubborn.fix)
        assertTrue(stubborn.selfHealing)
        assertTrue(stubborn.detail.contains("turn Bluetooth off and on"))
    }

    @Test
    fun radioFailureIsHiddenBehindABlockingProblem() {
        val ps = NetworkHealth.diagnose(fine.copy(bluetoothOn = false, lastFailure = "x", attempts = 2))
        assertEquals(listOf("bluetooth-off"), ps.map { it.id })
        assertNull(ps.find { it.id == "radio" })
    }

    @Test
    fun radioFailureIsIgnoredWhileTheMeshIsOff() {
        assertTrue(NetworkHealth.diagnose(fine.copy(transportStarted = false, lastFailure = "x")).isEmpty())
    }

    @Test
    fun wifiAndBatteryAreDismissibleAdvice() {
        val ps = NetworkHealth.diagnose(fine.copy(wifiOn = false, batteryExempt = false))
        assertEquals(listOf("wifi-off", "battery"), ps.map { it.id })
        assertTrue(ps.all { it.severity == Severity.INFO && it.dismissible })
        // Battery advice is pointless when the user never asked for background running.
        assertEquals(listOf("wifi-off"), NetworkHealth.diagnose(fine.copy(wifiOn = false, batteryExempt = false, wantsBackground = false)).map { it.id })
    }

    @Test
    fun noBluetoothHardwareIsTheOnlyThingReported() {
        val ps = NetworkHealth.diagnose(fine.copy(bluetoothSupported = false, bluetoothOn = false, wifiOn = false))
        assertEquals(listOf("no-bluetooth"), ps.map { it.id })
        assertFalse(ps[0].selfHealing)
    }
}
