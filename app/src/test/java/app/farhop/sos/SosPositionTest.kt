@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package app.farhop.sos

import app.farhop.protocol.Payload
import app.farhop.protocol.SosBody
import app.farhop.protocol.Wire
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.Cbor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a distress call carries about position, and how the receiving phone shows it. */
class SosPositionTest {
    @Serializable
    class OldSosBody(val lat: Double? = null, val lon: Double? = null, val accuracyM: Int? = null, val battery: Int? = null, val note: String? = null, val at: Long, val cancel: Boolean = false)

    @Test
    fun positionAndFixTimeTravelInThePayload() {
        val body = SosBody(30.976512, 76.533118, 12, 80, "fell near the bridge", at = 1_000_000, fixAt = 820_000)
        val p = Wire.decodePayload(Wire.encodePayload(Payload(senderSignPub = ByteArray(32), senderName = "Bravo", sos = body)))!!.sos!!
        assertEquals(30.976512, p.lat!!, 1e-9)
        assertEquals(76.533118, p.lon!!, 1e-9)
        assertEquals(12, p.accuracyM)
        assertEquals(820_000L, p.fixAt)
        // Builds before fixAt read the same position and ignore the new key.
        val old = Cbor { ignoreUnknownKeys = true }.decodeFromByteArray(OldSosBody.serializer(), Cbor.encodeToByteArray(SosBody.serializer(), body))
        assertEquals(30.976512, old.lat!!, 1e-9)
        assertEquals(12, old.accuracyM)
    }

    @Test
    fun onlySanePositionsAreShown() {
        assertNotNull(SosPosition.sane(30.9, 76.5, 12))
        assertNull(SosPosition.sane(30.9, null, 12))
        assertNull(SosPosition.sane(null, 76.5, 12))
        assertNull(SosPosition.sane(91.0, 76.5, 12))
        assertNull(SosPosition.sane(30.0, -181.0, 12))
        assertNull(SosPosition.sane(Double.NaN, 76.5, 12))
        assertNull("absurd accuracy is dropped, not the fix", SosPosition.sane(30.9, 76.5, -5)!!.accuracyM)
    }

    @Test
    fun theReceiverReadsNumbersAccuracyAndAge() {
        val now = 10_000_000L
        assertEquals("30.97651, 76.53312 · ±12 m · fix 3 min old", SosPosition.describe(30.976512, 76.533118, 12, now - 3 * 60_000 - 5_000, now))
        assertEquals("-33.85680, 151.21530", SosPosition.describe(-33.8568, 151.2153, null, null, now))
        assertEquals("just now", SosPosition.age(20_000))
        assertEquals("2 h old", SosPosition.age(2 * 3600_000L + 10))
        assertEquals("3 days old", SosPosition.age(3 * 86_400_000L))
    }

    @Test
    fun openInMapsIsAGeoLinkThatNeedsNoInternet() {
        val u = SosPosition.geoUri(30.976512, 76.533118, "SOS Bravo")
        assertEquals("geo:30.976512,76.533118?q=30.976512,76.533118(SOS%20Bravo)", u)
        assertTrue(SosPosition.geoUri(1.0, 2.0, "<&>").endsWith("(SOS)"))
    }
}
