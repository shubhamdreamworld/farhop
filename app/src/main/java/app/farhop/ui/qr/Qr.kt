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

    /** Opens the system scanner; null when cancelled or unavailable. */
    suspend fun scan(context: Context): String? = suspendCancellableCoroutine { cont ->
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        GmsBarcodeScanning.getClient(context, options).startScan()
            .addOnSuccessListener { if (cont.isActive) cont.resume(it.rawValue) }
            .addOnCanceledListener { if (cont.isActive) cont.resume(null) }
            .addOnFailureListener { if (cont.isActive) cont.resume(null) }
    }
}
