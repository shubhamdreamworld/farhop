package app.farhop.protocol

import app.farhop.data.db.BundleState
import app.farhop.data.db.ReconcileRow

/**
 * Which bundle ids a SUMMARY (Bloom filters and [Sketch]) describes: held and delivered
 * bundles that have NOT expired.
 *
 * Expiry is a header field, so two phones drop an id from their summaries at the same moment
 * (give or take their clock difference). Before, delivered ids stayed in the sketch for the
 * 15 days a delivered row is kept, while the sender's own copy left it at expiry (state
 * EXPIRED): every expired bundle the two phones once exchanged then counted as a difference,
 * and after a day of use the difference outgrew the 128-cell sketch for good ("sketch
 * undecodable; falling back to Bloom" between two phones on the same build). An expired
 * bundle can never be offered anyway, so leaving it out loses nothing.
 */
object Reconcile {
    class Live(val held: List<String>, val delivered: List<String>) {
        val all: List<String> get() = held + delivered
    }

    fun live(rows: List<ReconcileRow>, now: Long): Live {
        val held = ArrayList<String>()
        val delivered = ArrayList<String>()
        for (r in rows) {
            if (r.expiresAt <= now) continue
            when (r.state) {
                BundleState.HELD -> held += r.id
                BundleState.DELIVERED -> delivered += r.id
            }
        }
        return Live(held, delivered)
    }
}
