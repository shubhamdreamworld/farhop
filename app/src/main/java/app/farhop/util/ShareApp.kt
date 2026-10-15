package app.farhop.util

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/**
 * "Share Farhop with a friend": hands this phone's own installed APK to the
 * system share sheet, so it can go over Bluetooth, Quick Share / Nearby Share
 * or any file-transfer app — with no internet and no app store. The receiving
 * phone taps the file to install it.
 */
object ShareApp {
    fun share(context: Context): Boolean = try {
        val src = File(context.applicationInfo.sourceDir)
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val dst = File(dir, "Farhop.apk")
        src.copyTo(dst, overwrite = true)
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", dst)
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/vnd.android.package-archive")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "Farhop")
            .putExtra(Intent.EXTRA_TEXT, "Farhop — talk and message phone to phone without a network. Open this file to install, then open Farhop and scan my code.")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Share Farhop").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) {
        MeshLog.w("share app failed", e)
        false
    }
}
