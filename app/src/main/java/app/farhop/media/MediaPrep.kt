package app.farhop.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import app.farhop.protocol.Media
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** A photo or clip shrunk to Farhop's limits and ready to seal. */
class PreparedMedia(
    val bytes: ByteArray,
    val mime: String,
    val width: Int,
    val height: Int,
    val durationMs: Int,
    val thumb: ByteArray,
    /** Videos: slices only cross a direct link. */
    val direct: Boolean,
)

sealed interface PrepResult {
    class Ready(val media: PreparedMedia) : PrepResult
    /** Plain-English reason shown to the user. */
    class Refused(val reason: String) : PrepResult
}

/**
 * Turns whatever the picker or camera returned into something small enough
 * for the mesh. Photos: longest edge 640 px, WebP, shrunk until they fit
 * [Media.MAX_IMAGE_BYTES]. Videos are not re-encoded (that would take a long
 * time on a phone), so a clip must already be short and small; the camera is
 * asked to record at low quality with a 15-second limit.
 */
object MediaPrep {
    private const val IMAGE_EDGE = 640
    private const val THUMB_EDGE = 128

    suspend fun image(context: Context, uri: Uri): PrepResult = withContext(Dispatchers.IO) {
        val full = runCatching { decodeScaled(context, uri, IMAGE_EDGE) }.getOrNull()
            ?: return@withContext PrepResult.Refused("That picture could not be read.")
        var edge = IMAGE_EDGE
        var bitmap = full
        var bytes: ByteArray? = null
        // Lower quality first, then size, until it fits.
        outer@ while (true) {
            for (q in intArrayOf(80, 70, 60, 50)) {
                val out = webp(bitmap, q)
                if (out.size <= Media.MAX_IMAGE_BYTES) { bytes = out; break@outer }
            }
            if (edge <= 320) break
            edge -= 160
            bitmap = scaleTo(full, edge)
        }
        val data = bytes ?: return@withContext PrepResult.Refused("That picture is too detailed to shrink enough.")
        val thumb = webp(scaleTo(full, THUMB_EDGE), 55)
        PrepResult.Ready(PreparedMedia(data, Media.MIME_IMAGE, bitmap.width, bitmap.height, 0, thumb, direct = false))
    }

    suspend fun video(context: Context, uri: Uri): PrepResult = withContext(Dispatchers.IO) {
        val size = runCatching { context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull() ?: -1L
        if (size <= 0) return@withContext PrepResult.Refused("That clip could not be read.")
        if (size > Media.MAX_VIDEO_BYTES) {
            return@withContext PrepResult.Refused("Clips must be under ${Media.MAX_VIDEO_BYTES / 1_000_000} MB. Record a short one with Farhop's camera button instead.")
        }
        val r = MediaMetadataRetriever()
        val (durationMs, w, h, frame) = try {
            r.setDataSource(context, uri)
            val d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toIntOrNull() ?: 0
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val f = r.getFrameAtTime(0)
            val (rw, rh) = if (rot == 90 || rot == 270) h to w else w to h
            Quad(d, rw, rh, f)
        } catch (e: Exception) {
            return@withContext PrepResult.Refused("That clip could not be read.")
        } finally {
            runCatching { r.release() }
        }
        if (durationMs > Media.MAX_VIDEO_MS) return@withContext PrepResult.Refused("Clips must be ${Media.MAX_VIDEO_MS / 1000} seconds or shorter.")
        val bytes = runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            ?: return@withContext PrepResult.Refused("That clip could not be read.")
        if (bytes.size > Media.MAX_VIDEO_BYTES) return@withContext PrepResult.Refused("That clip is too large.")
        val thumb = frame?.let { webp(scaleTo(it, THUMB_EDGE), 55) } ?: ByteArray(0)
        PrepResult.Ready(PreparedMedia(bytes, Media.MIME_VIDEO, w.coerceAtLeast(1), h.coerceAtLeast(1), durationMs, thumb, direct = true))
    }

    private data class Quad(val d: Int, val w: Int, val h: Int, val f: Bitmap?)

    /** Decodes with EXIF rotation applied and the longest edge at most [edge]. */
    private fun decodeScaled(context: Context, uri: Uri, edge: Int): Bitmap {
        val src = ImageDecoder.createSource(context.contentResolver, uri)
        return ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            val longest = maxOf(info.size.width, info.size.height)
            if (longest > edge) {
                val scale = edge.toFloat() / longest
                decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false
        }
    }

    private fun scaleTo(b: Bitmap, edge: Int): Bitmap {
        val longest = maxOf(b.width, b.height)
        if (longest <= edge) return b
        val scale = edge.toFloat() / longest
        return Bitmap.createScaledBitmap(b, (b.width * scale).toInt().coerceAtLeast(1), (b.height * scale).toInt().coerceAtLeast(1), true)
    }

    private fun webp(b: Bitmap, quality: Int): ByteArray {
        val out = ByteArrayOutputStream()
        @Suppress("DEPRECATION")
        val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        b.compress(format, quality, out)
        return out.toByteArray()
    }
}
