package app.farhop.ui.qr

import com.google.zxing.BinaryBitmap
import com.google.zxing.ChecksumException
import com.google.zxing.DecodeHintType
import com.google.zxing.FormatException
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/**
 * Reads a QR code out of one grey (luminance) frame with ZXing, entirely on the phone.
 * Pure Kotlin + ZXing core, so it is unit-tested on a generated code without a device.
 */
object QrDecoder {
    private val hints = mapOf(DecodeHintType.ALSO_INVERTED to true)

    /**
     * [luma] is one byte per pixel, row-major, [width] × [height] (the Y plane of a camera frame
     * with its row padding removed, or the grey rendering of an image). Returns the text of the
     * first QR code found, or null when the frame holds none.
     */
    fun decode(luma: ByteArray, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 || luma.size < width * height) return null
        val source = PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false)
        val reader = QRCodeReader()
        return try {
            reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text
        } catch (_: NotFoundException) {
            null
        } catch (_: ChecksumException) {
            null
        } catch (_: FormatException) {
            null
        } finally {
            reader.reset()
        }
    }
}
