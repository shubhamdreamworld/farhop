package app.farhop.protocol

import app.farhop.data.db.BundleState
import app.farhop.data.db.ReconcileRow
import app.farhop.util.hexToBytes
import app.farhop.util.toHex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

/**
 * The field bug "sketch undecodable; falling back to Bloom" between two phones on the same build.
 *
 * Alpha and Bravo exchanged many bundles on earlier days. Each bundle Bravo received stays a
 * DELIVERED row on Bravo for 15 days, while Alpha's own copy turned EXPIRED at its expiry and
 * left Alpha's summary. Counting those as a difference made it larger than the sketch can
 * decode, every time the two phones met. Summaries now describe only unexpired bundles.
 */
class SketchExpiryTest {
    private val rnd = Random(42)
    private val now = 1_800_000_000_000L
    private fun id() = ByteArray(16).also { rnd.nextBytes(it) }.toHex()
    private fun live(state: Int, id: String = id()) = ReconcileRow(id, state, now + 3_600_000)

    @Test
    fun expiredHistoryNoLongerSwampsTheSketch() {
        // Live today: 400 bundles both phones know, 12 only Alpha holds, 8 only Bravo holds.
        val common = (1..400).map { id() }
        val onlyAlpha = (1..12).map { id() }
        val onlyBravo = (1..8).map { id() }
        // Yesterday's traffic: 300 bundles Alpha sent Bravo (and Bravo's receipts), long expired.
        val yesterday = (1..300).map { id() }
        val alpha = common.map { live(BundleState.HELD, it) } + onlyAlpha.map { live(BundleState.HELD, it) } +
            yesterday.map { ReconcileRow(it, BundleState.EXPIRED, now - 3_600_000) }
        val bravo = common.map { live(BundleState.DELIVERED, it) } + onlyBravo.map { live(BundleState.HELD, it) } +
            // Delivered rows are kept for dedup long after the bundle expired.
            yesterday.map { ReconcileRow(it, BundleState.DELIVERED, now - 3_600_000) }

        fun sketch(ids: List<String>) = Sketch.of(ids.map { it.hexToBytes() })

        // Before: every held or delivered row, expired or not. 320 differences in 128 cells.
        val oldAlpha = alpha.filter { it.state == BundleState.HELD || it.state == BundleState.DELIVERED }.map { it.id }
        val oldBravo = bravo.filter { it.state == BundleState.HELD || it.state == BundleState.DELIVERED }.map { it.id }
        assertNull("reproduces the field log", sketch(oldAlpha).subtract(Sketch.fromBytes(sketch(oldBravo).toBytes())!!).decode())

        // Now: only what has not expired. The exact 20 differences come out.
        val a = Reconcile.live(alpha, now).all
        val b = Reconcile.live(bravo, now).all
        val d = sketch(a).subtract(Sketch.fromBytes(sketch(b).toBytes())!!).decode()
        assertNotNull(d)
        assertEquals(onlyAlpha.toSet(), d!!.onlyInThis.map { it.toHex() }.toSet())
        assertEquals(onlyBravo.toSet(), d.onlyInOther.map { it.toHex() }.toSet())
    }

    @Test
    fun liveSplitsHeldFromDeliveredAndDropsExpiredAndOtherStates() {
        val rows = listOf(
            live(BundleState.HELD, "aa"), live(BundleState.DELIVERED, "bb"),
            ReconcileRow("cc", BundleState.HELD, now), // expires right now: gone
            ReconcileRow("dd", BundleState.DELIVERED, now - 1),
            ReconcileRow("ee", BundleState.EXPIRED, now + 10_000),
        )
        val l = Reconcile.live(rows, now)
        assertEquals(listOf("aa"), l.held)
        assertEquals(listOf("bb"), l.delivered)
        assertEquals(listOf("aa", "bb"), l.all)
    }
}
