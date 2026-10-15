package app.farhop.mesh

import app.farhop.data.PowerMode
import app.farhop.security.Crypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerAndChainTest {

    private fun inputs(pct: Int = 80, charging: Boolean = false, screen: Boolean = true, fg: Boolean = true, mode: Int = PowerMode.AUTO) =
        PowerPolicy.Inputs(batteryPercent = pct, charging = charging, screenOn = screen, foreground = fg, mode = mode, now = 1_000_000)

    @Test
    fun tiersFollowBatteryScreenAndForeground() {
        assertEquals(PowerPolicy.Tier.ACTIVE, PowerPolicy.tier(inputs()))
        assertEquals(PowerPolicy.Tier.BALANCED, PowerPolicy.tier(inputs(fg = false)))
        assertEquals(PowerPolicy.Tier.BACKGROUND, PowerPolicy.tier(inputs(screen = false, fg = false)))
        assertEquals(PowerPolicy.Tier.SAVER, PowerPolicy.tier(inputs(pct = 15, screen = false, fg = false)))
        assertEquals(PowerPolicy.Tier.ULTRA, PowerPolicy.tier(inputs(pct = 5)))
        // Charging or an explicit "reachable" mode always scans; a boost does too.
        assertEquals(PowerPolicy.Tier.ACTIVE, PowerPolicy.tier(inputs(pct = 5, charging = true)))
        assertEquals(PowerPolicy.Tier.ACTIVE, PowerPolicy.tier(inputs(pct = 15, screen = false, fg = false, mode = PowerMode.REACHABLE)))
        assertEquals(PowerPolicy.Tier.ACTIVE, PowerPolicy.tier(inputs(screen = false, fg = false).copy(boostUntil = 2_000_000)))
        assertEquals(PowerPolicy.Tier.SAVER, PowerPolicy.tier(inputs(mode = PowerMode.SAVER)))
    }

    @Test
    fun scheduleStretchesWhileAloneAndCaps() {
        val base = PowerPolicy.schedule(PowerPolicy.Tier.BACKGROUND, 0)
        assertEquals(3_000L, base.onMs)
        assertEquals(27_000L, base.offMs)
        assertEquals(27_000L, PowerPolicy.schedule(PowerPolicy.Tier.BACKGROUND, 1).offMs)
        assertTrue(PowerPolicy.schedule(PowerPolicy.Tier.BACKGROUND, 2).offMs > 27_000L)
        assertEquals(120_000L, PowerPolicy.schedule(PowerPolicy.Tier.BACKGROUND, 20).offMs)
        assertEquals(300_000L, PowerPolicy.schedule(PowerPolicy.Tier.SAVER, 20).offMs)
        assertTrue(PowerPolicy.schedule(PowerPolicy.Tier.ACTIVE, 9).continuous)
        assertTrue(PowerPolicy.schedule(PowerPolicy.Tier.ULTRA, 0).advertiseOnly)
        val j = PowerPolicy.jitter(10_000, 0.5)
        assertTrue(j in 9_000..11_000)
    }

    @Test
    fun chainDerivesForwardOnlyAndBothSidesAgree() {
        val root = Crypto.randomBytes(32)
        val k0 = Crypto.hkdf(root, ByteArray(0), "farhop/chain/v1")
        val k3 = SessionChains.deriveForward(k0, 10, 13)!!
        assertArrayEquals(SessionChains.next(SessionChains.next(SessionChains.next(k0))), k3)
        assertArrayEquals(k0, SessionChains.deriveForward(k0, 10, 10))
        assertNull(SessionChains.deriveForward(k3, 13, 12)) // never backwards
        assertNull(SessionChains.deriveForward(k0, 0, 10_000)) // absurd gap
        assertFalse(k0.contentEquals(k3))
        assertEquals(24L * 60 * 60 * 1000, SessionChains.PERIOD_MS)
    }
}
