package app.farhop.util

import android.util.Log
import app.farhop.BuildConfig

/**
 * Thin logging wrapper. Rule for callers: never pass plaintext, keys, audio or
 * full identifiers. Use [short] for ids so logs cannot be used to trace users.
 */
object MeshLog {
    private const val TAG = "Farhop"

    fun d(msg: String) {
        if (BuildConfig.DEBUG) Log.d(TAG, msg)
    }

    fun w(msg: String, t: Throwable? = null) {
        Log.w(TAG, msg, t)
    }

    fun e(msg: String, t: Throwable? = null) {
        Log.e(TAG, msg, t)
    }

    /** First 6 hex chars of an id: enough to correlate, not enough to identify. */
    fun short(id: String): String = id.take(6)
    fun short(id: ByteArray): String = id.toHex().take(6)
}
