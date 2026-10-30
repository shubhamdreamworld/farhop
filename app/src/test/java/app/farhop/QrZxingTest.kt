package app.farhop

import app.farhop.protocol.ContactCard
import app.farhop.protocol.MemberCard
import app.farhop.protocol.TripPack
import app.farhop.protocol.Wire
import app.farhop.security.Crypto
import app.farhop.ui.qr.QrDecoder
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * The scanner's decoder (ZXing, on the phone) reads back what `Qr.bitmap` draws: a contact card and
 * a trip pack, generated here, rendered to a grey frame as the camera would deliver it, and
 * parsed again. `android.util.Base64` is not available off the phone, so the URL-safe base64 is
 * done with `java.util.Base64`, which produces the same alphabet.
 */
class QrZxingTest {
    private fun b64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private fun unb64(s: String) = Base64.getUrlDecoder().decode(s)

    /** What `Qr.bitmap` does, minus the Android Bitmap: the module matrix as one luminance byte per pixel. */
    private fun frame(text: String, size: Int, margin: Int = 1): Triple<ByteArray, Int, Int> {
        val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to margin, EncodeHintType.CHARACTER_SET to "UTF-8")
        val m: BitMatrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
        val luma = ByteArray(size * size)
        for (y in 0 until size) for (x in 0 until size) luma[y * size + x] = if (m[x, y]) 0x10 else 0xF0.toByte()
        return Triple(luma, size, size)
    }

    @Test
    fun contactCardSurvivesDrawAndScan() {
        val card = ContactCard(name = "Alpha", signPub = Crypto.generateSign().pub, dhPub = Crypto.generateDh().pub, kemHash = Crypto.randomBytes(32))
        val text = "farhop://c?d=" + b64(Wire.encodeContactCard(card))
        val (luma, w, h) = frame(text, 480)
        val read = QrDecoder.decode(luma, w, h)
        assertEquals(text, read)
        val back = Wire.decodeContactCard(unb64(read!!.removePrefix("farhop://c?d=")))
        assertNotNull(back)
        assertEquals("Alpha", back!!.name)
        assertEquals(card.signPub.toList(), back.signPub.toList())
        assertEquals(card.dhPub.toList(), back.dhPub.toList())
        assertEquals(card.kemHash!!.toList(), back.kemHash!!.toList())
    }

    @Test
    fun tripPackSurvivesDrawAndScanAtPhoneLikeResolution() {
        val pack = TripPack(
            name = "Annapurna base camp",
            channels = listOf(TripPack.Channel("basecamp", "sunrise-2026", 72)),
            groups = listOf(TripPack.Group(Crypto.randomBytes(16), "Team A", Crypto.randomBytes(16), List(6) { MemberCard("Member $it", Crypto.generateSign().pub, Crypto.generateDh().pub, Crypto.randomBytes(32)) })),
            star = listOf(Crypto.randomBytes(16).joinToString("") { "%02x".format(it) }),
            shareLocation = true, sosListen = true,
        )
        val bytes = TripPack.encode(pack)
        assertTrue(bytes.size <= TripPack.MAX_BYTES)
        val text = TripPack.PREFIX + b64(bytes)
        // A dense code, in a 720-pixel frame with the camera's usual 4:3 padding around it.
        val (code, s, _) = frame(text, 720, margin = 4)
        val w = 960; val h = 720
        val luma = ByteArray(w * h) { 0xF0.toByte() }
        for (y in 0 until s) System.arraycopy(code, y * s, luma, y * w + (w - s) / 2, s)
        val read = QrDecoder.decode(luma, w, h)
        assertEquals(text, read)
        val back = TripPack.decode(unb64(read!!.removePrefix(TripPack.PREFIX)))
        assertNotNull(back)
        assertEquals("Annapurna base camp", back!!.name)
        assertEquals(6, back.groups[0].members.size)
    }

    @Test
    fun emptyFrameAndNoiseGiveNull() {
        assertNull(QrDecoder.decode(ByteArray(640 * 480) { 0x80.toByte() }, 640, 480))
        val rnd = java.util.Random(7)
        assertNull(QrDecoder.decode(ByteArray(320 * 240).also { rnd.nextBytes(it) }, 320, 240))
        assertNull(QrDecoder.decode(ByteArray(10), 100, 100)) // too small for its claimed size
    }
}
