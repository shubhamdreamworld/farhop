package app.farhop.identity

import app.farhop.security.Crypto
import app.farhop.util.toHex

/**
 * The phone's own identity: an Ed25519 signing key and an X25519 agreement key.
 * The node id is the first 16 bytes of SHA-256(signing public key) and is what
 * appears in bundle headers; the full public keys travel inside Hello frames,
 * QR codes and encrypted payloads.
 */
class LocalIdentity(
    val name: String,
    val signPriv: ByteArray,
    val signPub: ByteArray,
    val dhPriv: ByteArray,
    val dhPub: ByteArray,
    val createdAt: Long,
) {
    val nodeId: ByteArray = NodeId.of(signPub)
    val nodeIdHex: String = nodeId.toHex()
    val fingerprint: String = NodeId.fingerprint(signPub)

    fun public(): PublicIdentity = PublicIdentity(name, signPub, dhPub)
}

/** What other phones know about us (and what we know about them). */
class PublicIdentity(
    val name: String,
    val signPub: ByteArray,
    val dhPub: ByteArray,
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
}
