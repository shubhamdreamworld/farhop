package app.farhop.util

private const val HEX = "0123456789abcdef"

fun ByteArray.toHex(): String {
    val out = CharArray(size * 2)
    forEachIndexed { i, b ->
        val v = b.toInt() and 0xFF
        out[i * 2] = HEX[v ushr 4]
        out[i * 2 + 1] = HEX[v and 0x0F]
    }
    return String(out)
}

fun String.hexToBytes(): ByteArray {
    require(length % 2 == 0) { "odd hex length" }
    return ByteArray(length / 2) { i ->
        ((Character.digit(this[i * 2], 16) shl 4) or Character.digit(this[i * 2 + 1], 16)).toByte()
    }
}

/** Groups a hex fingerprint into readable blocks: `3fa2 91cc 0b77 …`. */
fun String.groupedFingerprint(group: Int = 4): String =
    chunked(group).joinToString(" ")

fun Long.toBytesBE(): ByteArray = ByteArray(8) { i -> (this ushr (56 - 8 * i)).toByte() }
fun Int.toBytesBE(): ByteArray = ByteArray(4) { i -> (this ushr (24 - 8 * i)).toByte() }

fun ByteArray.constantTimeEquals(other: ByteArray): Boolean {
    if (size != other.size) return false
    var diff = 0
    for (i in indices) diff = diff or (this[i].toInt() xor other[i].toInt())
    return diff == 0
}
