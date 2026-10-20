package app.farhop.sos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SosBeaconTest {
    private val id = byteArrayOf(1, 2, 3, 4, 5, 6)

    /** The bug that closed the app on every SOS: the payload did not fit its buffer. */
    @Test
    fun everyFieldFitsAndRoundTrips() {
        val bytes = SosBeacon.encode(id, cancel = false, hops = 2, battery = 47, lat = 27.988123, lon = 86.925012, ttlMin = 60)
        assertEquals(SosBeacon.SIZE, bytes.size)
        val h = SosBeacon.decode(bytes, rssi = -70)!!
        assertEquals("010203040506", h.id)
        assertEquals(false, h.cancel)
        assertEquals(2, h.hops)
        assertEquals(47, h.battery)
        assertEquals(27.988123, h.lat!!, 1e-6)
        assertEquals(86.925012, h.lon!!, 1e-6)
    }

    @Test
    fun allClearWithoutPositionOrBattery() {
        val h = SosBeacon.decode(SosBeacon.encode(id, cancel = true, hops = 0, battery = null, lat = null, lon = null, ttlMin = 2), rssi = -50)!!
        assertTrue(h.cancel)
        assertNull(h.battery); assertNull(h.lat); assertNull(h.lon)
    }

    @Test
    fun extremeValuesStayInRange() {
        val bytes = SosBeacon.encode(id, cancel = false, hops = 9, battery = 300, lat = -89.999999, lon = -179.999999, ttlMin = 999)
        val h = SosBeacon.decode(bytes, rssi = -90)!!
        assertEquals(3, h.hops)
        assertEquals(255.let { null }, h.battery) // 300 clamps to 255, which means "unknown"
        assertNotNull(h.lat)
    }

    /** Fits a legacy BLE advertisement: 31 bytes minus flags (3) and the manufacturer header (4). */
    @Test
    fun fitsALegacyAdvertisement() = assertTrue(SosBeacon.SIZE <= 31 - 3 - 4)

    @Test
    fun foreignDataIsIgnored() {
        assertNull(SosBeacon.decode(ByteArray(21), rssi = 0))
        assertNull(SosBeacon.decode("FHS1".toByteArray(), rssi = 0))
    }
}
