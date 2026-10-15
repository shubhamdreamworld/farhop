package app.farhop.mesh

import app.farhop.identity.LocalIdentity
import app.farhop.protocol.HelloBody
import app.farhop.security.Crypto

/**
 * Mutual proof-of-possession on a fresh link (wire v2).
 *
 *   A ⇄ B : Probe(nonceA) / Probe(nonceB)                 — presence tags, no identity
 *   A ⇄ B : Hello(signPub, dhPub, kemPub, ephPub, …)       — clear (open mode) or sealed to the matched contact
 *   A → B : Auth( Ed25519_A( "farhop/auth/v3" ‖ nonceB ‖ nonceA ‖ SHA-256(CBOR(HelloA)) ‖ signPubB ) )
 *   B → A : Auth( Ed25519_B( "farhop/auth/v3" ‖ nonceA ‖ nonceB ‖ SHA-256(CBOR(HelloB)) ‖ signPubA ) )
 *
 * Each side signs the *peer's* nonce first, so a signature can never be
 * replayed onto another link or reflected back, and signs the hash of its
 * whole Hello, so every field in it — DH key, KEM key, ephemeral key, name,
 * relay flag, status — is authenticated, not just the signing key.
 *
 * Link secrets, identical on both sides:
 *   shared = X25519(ephA, ephB) ‖ X25519(staticA, staticB)
 *   salt   = nonce_low ‖ nonce_high (ordered by signing key)
 *   voice  = HKDF(shared, salt, "farhop/voice/v2")   — per-link PTT key
 *   root   = HKDF(shared, salt, "farhop/root/v2")    — seeds the per-contact forward-secret chain
 */
object LinkAuth {
    private val CTX = "farhop/auth/v3".toByteArray()

    fun sign(me: LocalIdentity, myNonce: ByteArray, myHelloBytes: ByteArray, peerNonce: ByteArray, peerSignPub: ByteArray): ByteArray =
        Crypto.sign(me.signPriv, CTX + peerNonce + myNonce + Crypto.sha256(myHelloBytes) + peerSignPub)

    fun verify(me: LocalIdentity, myNonce: ByteArray, peerNonce: ByteArray, peer: HelloBody, peerHelloBytes: ByteArray, sig: ByteArray): Boolean =
        Crypto.verify(peer.signPub, CTX + myNonce + peerNonce + Crypto.sha256(peerHelloBytes) + me.signPub, sig)

    class Secrets(val voiceKey: ByteArray, val root: ByteArray)

    /** Null when the peer sent an unusable X25519 key (the link is then dropped). */
    fun secrets(me: LocalIdentity, myNonce: ByteArray, myEphPriv: ByteArray, peerNonce: ByteArray, peer: HelloBody): Secrets? {
        val e = Crypto.dh(myEphPriv, peer.ephPub) ?: return null
        val s = Crypto.dh(me.dhPriv, peer.dhPub) ?: return null
        val shared = e + s
        val salt = if (Crypto.lexLess(me.signPub, peer.signPub)) myNonce + peerNonce else peerNonce + myNonce
        return Secrets(
            voiceKey = Crypto.hkdf(shared, salt, "farhop/voice/v2"),
            root = Crypto.hkdf(shared, salt, "farhop/root/v2"),
        )
    }

    /** Talk ids from the "lower" key use bit 31 = 0, the other side bit 31 = 1: no nonce collisions. */
    fun talkIdBase(me: LocalIdentity, peerSignPub: ByteArray): Int =
        if (Crypto.lexLess(me.signPub, peerSignPub)) 0 else Int.MIN_VALUE

    /** Stream id for the sealed Hello: 1 for the lower signing key, 2 for the other, so the two directions never share a nonce. */
    fun helloStream(senderSignPub: ByteArray, receiverSignPub: ByteArray): Int =
        if (Crypto.lexLess(senderSignPub, receiverSignPub)) 1 else 2
}
