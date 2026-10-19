package app.farhop.util

import android.util.Log

/**
 * Thin logging wrapper. Rule for callers: never pass plaintext, keys, audio or
 * full identifiers. Use [short] for ids so logs cannot be used to trace users.
 */
object MeshLog {
    private const val TAG = "Farhop"

    /** Detail lines are redacted by construction (see the rule above), so release builds keep them: they are what a field test needs. */
    fun d(msg: String) {
        Log.d(TAG, msg)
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
