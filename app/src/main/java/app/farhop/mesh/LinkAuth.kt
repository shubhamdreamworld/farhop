package app.farhop.mesh

import app.farhop.identity.LocalIdentity
import app.farhop.protocol.HelloBody
import app.farhop.security.Crypto

/**
 * Mutual proof-of-possession on a fresh link (wire v2).
 *
 *   A ⇄ B : Probe(nonceA) / Probe(nonceB)                 — presence tags, no identity
 *   A ⇄ B : Hello(signPub, dhPub, kemPub, ephPub, …)       — clear (open mode) or sealed to the matched contact
 *   A → B : Auth( Ed25519_A( "farhop/auth/v2" ‖ nonceB ‖ nonceA ‖ signPubA ‖ signPubB ‖ ephPubA ) )
 *   B → A : Auth( Ed25519_B( "farhop/auth/v2" ‖ nonceA ‖ nonceB ‖ signPubB ‖ signPubA ‖ ephPubB ) )
 *
 * Each side signs the *peer's* nonce first, so a signature can never be
 * replayed onto another link or reflected back, and signs its own ephemeral
 * key so the forward-secret root below is bound to the authenticated identity.
 *
 * Link secrets, identical on both sides:
 *   shared = X25519(ephA, ephB) ‖ X25519(staticA, staticB)
 *   salt   = nonce_low ‖ nonce_high (ordered by signing key)
 *   voice  = HKDF(shared, salt, "farhop/voice/v2")   — per-link PTT key
 *   root   = HKDF(shared, salt, "farhop/root/v2")    — seeds the per-contact forward-secret chain
 */
object LinkAuth {
    private val CTX = "farhop/auth/v2".toByteArray()

    fun sign(me: LocalIdentity, myNonce: ByteArray, myEphPub: ByteArray, peerNonce: ByteArray, peerSignPub: ByteArray): ByteArray =
        Crypto.sign(me.signPriv, CTX + peerNonce + myNonce + me.signPub + peerSignPub + myEphPub)

    fun verify(me: LocalIdentity, myNonce: ByteArray, peerNonce: ByteArray, peer: HelloBody, sig: ByteArray): Boolean =
        Crypto.verify(peer.signPub, CTX + myNonce + peerNonce + peer.signPub + me.signPub + peer.ephPub, sig)

    class Secrets(val voiceKey: ByteArray, val root: ByteArray)

    fun secrets(me: LocalIdentity, myNonce: ByteArray, myEphPriv: ByteArray, peerNonce: ByteArray, peer: HelloBody): Secrets {
        val shared = Crypto.dh(myEphPriv, peer.ephPub) + Crypto.dh(me.dhPriv, peer.dhPub)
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
