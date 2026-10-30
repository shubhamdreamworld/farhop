package app.farhop.ui.qr

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.util.Base64
import app.farhop.protocol.ContactCard
import app.farhop.protocol.Wire
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.CompletableDeferred

/**
 * Contact cards travel as `farhop://c?d=<base64url(CBOR ContactCard)>`.
 * Codes are drawn and read with ZXing on the phone ([ScanActivity], [QrDecoder]); no Google
 * scanner module, no Play services, nothing leaves the device.
 */
object Qr {
    private const val PREFIX = "farhop://c?d="

    fun encodeCard(card: ContactCard): String =
        PREFIX + Base64.encodeToString(Wire.encodeContactCard(card), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    /** Trip packs travel as `farhop://trip?d=<base64url(deflate(CBOR TripPack))>`. */
    fun encodeTrip(p: app.farhop.protocol.TripPack): String? {
        val bytes = app.farhop.protocol.TripPack.encode(p)
        if (bytes.size > app.farhop.protocol.TripPack.MAX_BYTES) return null
        return app.farhop.protocol.TripPack.PREFIX + Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    fun decodeTrip(text: String): app.farhop.protocol.TripPack? {
        if (!text.startsWith(app.farhop.protocol.TripPack.PREFIX)) return null
        val bytes = try { Base64.decode(text.removePrefix(app.farhop.protocol.TripPack.PREFIX), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING) } catch (_: IllegalArgumentException) { return null }
        return app.farhop.protocol.TripPack.decode(bytes)
    }

    fun decodeCard(text: String): ContactCard? {
        if (!text.startsWith(PREFIX)) return null
        val bytes = try {
            Base64.decode(text.removePrefix(PREFIX), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (bytes.size > 512) return null
        return Wire.decodeContactCard(bytes)
    }

    fun bitmap(text: String, sizePx: Int, dark: Int, light: Int): Bitmap {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 1,
            EncodeHintType.CHARACTER_SET to "UTF-8",
        )
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val pixels = IntArray(sizePx * sizePx)
        for (y in 0 until sizePx) {
            val row = y * sizePx
            for (x in 0 until sizePx) pixels[row + x] = if (matrix[x, y]) dark else light
        }
        return Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888)
    }

    sealed interface ScanResult {
        class Scanned(val text: String) : ScanResult
        data object Cancelled : ScanResult
        /** The user refused the camera permission; the callers say how to allow it. */
        data object CameraDenied : ScanResult
        /** No camera on this phone, or it could not be opened. */
        class Unavailable(val reason: String) : ScanResult
    }

    /**
     * Opens Farhop's scanner screen and waits for one code. The result tells cancel, a refused
     * camera permission and "cannot scan here" apart so the UI can say so.
     */
    suspend fun scan(context: Context): ScanResult {
        app.farhop.MeshApp.container(context).ownActivityInFront = true
        ScanActivity.pending?.complete(ScanResult.Cancelled)
        val deferred = CompletableDeferred<ScanResult>()
        ScanActivity.pending = deferred
        context.startActivity(Intent(context, ScanActivity::class.java))
        return deferred.await()
    }
}
