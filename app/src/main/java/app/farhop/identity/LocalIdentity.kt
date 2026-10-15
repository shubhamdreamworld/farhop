package app.farhop.identity

import app.farhop.security.Crypto
import app.farhop.util.hexToBytes
import app.farhop.util.toHex

/**
 * The phone's own identity: an Ed25519 signing key, an X25519 agreement key
 * and an ML-KEM-768 encapsulation key for hybrid post-quantum sealing.
 * The node id is the first 16 bytes of SHA-256(signing public key) and is what
 * appears in bundle headers; the public keys travel inside Hello frames and
 * encrypted payloads, and the QR card carries the two small ones plus a hash
 * of the KEM key.
 */
class LocalIdentity(
    val name: String,
    val signPriv: ByteArray,
    val signPub: ByteArray,
    val dhPriv: ByteArray,
    val dhPub: ByteArray,
    val kemPriv: ByteArray,
    val kemPub: ByteArray,
    val createdAt: Long,
) {
    val nodeId: ByteArray = NodeId.of(signPub)
    val nodeIdHex: String = nodeId.toHex()
    val fingerprint: String = NodeId.fingerprint(signPub)
    val kemHash: ByteArray = Crypto.sha256(kemPub)

    fun public(): PublicIdentity = PublicIdentity(name, signPub, dhPub, kemPub)
}

/** What other phones know about us (and what we know about them). */
class PublicIdentity(
    val name: String,
    val signPub: ByteArray,
    val dhPub: ByteArray,
    val kemPub: ByteArray?,
) {
    val nodeId: ByteArray get() = NodeId.of(signPub)
    val nodeIdHex: String get() = nodeId.toHex()
    val fingerprint: String get() = NodeId.fingerprint(signPub)
}

object NodeId {
    const val BYTES = 16

    fun of(signPub: ByteArray): ByteArray = Crypto.sha256(signPub).copyOf(BYTES)

    /** 64 hex chars of SHA-256(signing key): what users compare in person. */
    fun fingerprint(signPub: ByteArray): String = Crypto.sha256(signPub).toHex()

    /**
     * Short handle such as `#7K3P`: 20 bits of the node id in Crockford base32
     * (no I/L/O/U, so it reads unambiguously aloud). Two people with the same
     * display name are told apart by it; it is derived from the key, so it
     * cannot be chosen or faked. ~1 in a million collisions among strangers;
     * the full fingerprint remains the real identity.
     */
    fun handle(nodeId: ByteArray): String {
        val bits = ((nodeId[0].toInt() and 0xFF) shl 12) or ((nodeId[1].toInt() and 0xFF) shl 4) or ((nodeId[2].toInt() and 0xFF) ushr 4)
        val sb = StringBuilder("#")
        for (i in 3 downTo 0) sb.append(CROCKFORD[(bits ushr (i * 5)) and 31])
        return sb.toString()
    }

    fun handleOfHex(nodeIdHex: String): String = if (nodeIdHex.length >= 6) handle(nodeIdHex.take(6).hexToBytes() + ByteArray(13)) else "#????"

    private const val CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
}
