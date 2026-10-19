package app.farhop.media

import android.content.Context
import app.farhop.security.SecretBox
import java.io.File

/**
 * Encrypted storage for photos and clips. Every file is sealed with the
 * vault's field key (random nonce, the media id as associated data) before it
 * touches disk, so the media directory is as unreadable as the database.
 * Playing a video needs a plain file for the system player; that lives in the
 * cache for the few seconds it is on screen and is deleted right after.
 */
class MediaFiles(context: Context, private val box: SecretBox, dirName: String = "media") {
    private val dir = File(context.filesDir, dirName)
    private val playDir = File(context.cacheDir, "play")

    fun write(id: String, bytes: ByteArray) {
        dir.mkdirs()
        val f = File(dir, "$id.bin")
        val tmp = File(dir, "$id.tmp")
        tmp.writeBytes(box.wrap(bytes, id.toByteArray()))
        if (!tmp.renameTo(f)) { f.writeBytes(tmp.readBytes()); tmp.delete() }
    }

    fun read(id: String): ByteArray? {
        val f = File(dir, "$id.bin")
        if (!f.exists()) return null
        return runCatching { box.unwrap(f.readBytes(), id.toByteArray()) }.getOrNull()
    }

    fun delete(id: String) {
        File(dir, "$id.bin").delete()
        File(dir, "$id.tmp").delete()
        File(playDir, "$id.mp4").delete()
    }

    /** A temporary plain copy for the video player; call [discardPlayable] when the viewer closes. */
    fun playable(id: String): File? {
        val bytes = read(id) ?: return null
        playDir.mkdirs()
        val f = File(playDir, "$id.mp4")
        f.writeBytes(bytes)
        return f
    }

    fun discardPlayable(id: String) { File(playDir, "$id.mp4").delete() }

    fun discardAllPlayables() { playDir.listFiles()?.forEach { it.delete() } }
}
