package app.farhop.security

/** Something that can seal bytes for storage on this phone and open them again. */
interface SecretBox {
    fun wrap(plaintext: ByteArray, aad: ByteArray = EMPTY): ByteArray
    fun unwrap(blob: ByteArray, aad: ByteArray = EMPTY): ByteArray?

    companion object {
        val EMPTY = ByteArray(0)
    }
}
