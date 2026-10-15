package app.farhop.protocol

import app.farhop.security.Crypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaTest {

    private fun meta(total: Int, mime: String = Media.MIME_IMAGE, chunks: Int = Media.chunkCount(total), thumb: ByteArray? = ByteArray(100), duration: Int = 0) =
        MediaMeta(Crypto.randomBytes(16), mime, 640, 480, duration, total, Media.CHUNK_BYTES, chunks, ByteArray(32), thumb, null, Media.isVideo(mime))

    @Test
    fun slicesCoverTheFileExactly() {
        for (total in listOf(1, Media.CHUNK_BYTES - 1, Media.CHUNK_BYTES, Media.CHUNK_BYTES + 1, 100_000, Media.MAX_VIDEO_BYTES)) {
            val n = Media.chunkCount(total)
            val sum = (0 until n).sumOf { Media.sliceSize(it, total, Media.CHUNK_BYTES) }
            assertEquals("total $total", total, sum)
            for (i in 0 until n - 1) assertEquals(Media.CHUNK_BYTES, Media.sliceSize(i, total, Media.CHUNK_BYTES))
            assertTrue(Media.sliceSize(n - 1, total, Media.CHUNK_BYTES) in 1..Media.CHUNK_BYTES)
        }
    }

    @Test
    fun chunkPayloadFitsThePaddingBucket() {
        // A full slice plus the payload envelope must stay inside the 16 KiB bucket, so it never spills into 32 KiB.
        val p = Payload(senderSignPub = ByteArray(32), senderName = "x".repeat(32), chunk = MediaChunk(ByteArray(16), 170, ByteArray(Media.CHUNK_BYTES)))
        assertTrue(Wire.encodePayload(p).size + 8 <= 16384)
    }

    @Test
    fun metaSanity() {
        assertTrue(Media.isSane(meta(100_000)))
        assertTrue(Media.isSane(meta(2_000_000, Media.MIME_VIDEO, duration = 12_000)))
        assertFalse("photo over the limit", Media.isSane(meta(Media.MAX_IMAGE_BYTES + 1)))
        assertFalse("video over the limit", Media.isSane(meta(Media.MAX_VIDEO_BYTES + 1, Media.MIME_VIDEO)))
        assertFalse("too long", Media.isSane(meta(1000, Media.MIME_VIDEO, duration = Media.MAX_VIDEO_MS + 1)))
        assertFalse("wrong chunk count", Media.isSane(meta(100_000, chunks = 3)))
        assertFalse("huge thumb", Media.isSane(meta(1000, thumb = ByteArray(Media.MAX_THUMB_BYTES + 1))))
        assertFalse("odd mime", Media.isSane(MediaMeta(ByteArray(16), "application/x-sh", 1, 1, 0, 10, 10, 1, ByteArray(32))))
        assertFalse("empty", Media.isSane(meta(0, chunks = 0)))
    }

    @Test
    fun emojiNeverSplit() {
        val family = "👨‍👩‍👧‍👦"
        val text = "a".repeat(Wire.MAX_TEXT_CHARS - 1) + family
        val clipped = Wire.clip(text)
        assertTrue(clipped.length <= Wire.MAX_TEXT_CHARS)
        assertFalse(Character.isHighSurrogate(clipped.last()))
        assertEquals("🙂🇮🇳🏳️‍🌈", Wire.clip("🙂🇮🇳🏳️‍🌈"))
    }
}
