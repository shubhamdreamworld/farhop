package app.farhop.ui.qr

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import app.farhop.protocol.ContactCard
import app.farhop.protocol.Wire
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Contact cards travel as `farhop://c?d=<base64url(CBOR ContactCard)>`.
 * Scanning uses Google's code scanner so the app needs no camera permission
 * and ships no camera UI of its own.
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
        /** No scanner on this phone (no Google Play services / scanner module) or it failed. */
        class Unavailable(val reason: String) : ScanResult
    }

    /** Opens the system scanner. The result tells cancel and "cannot scan here" apart so the UI can say so. */
    suspend fun scan(context: Context): ScanResult = suspendCancellableCoroutine { cont ->
        app.farhop.MeshApp.container(context).ownActivityInFront = true
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        GmsBarcodeScanning.getClient(context, options).startScan()
            .addOnSuccessListener { if (cont.isActive) cont.resume(it.rawValue?.let { t -> ScanResult.Scanned(t) } ?: ScanResult.Cancelled) }
            .addOnCanceledListener { if (cont.isActive) cont.resume(ScanResult.Cancelled) }
            .addOnFailureListener { e -> if (cont.isActive) cont.resume(ScanResult.Unavailable(e.message ?: "scanner unavailable")) }
    }
}
