package app.farhop.mesh

import app.farhop.identity.LocalIdentity
import app.farhop.protocol.Hello
import app.farhop.security.Crypto

/**
 * Mutual proof-of-possession on a fresh link.
 *
 *   A → B : Hello(signPubA, dhPubA, nonceA)
 *   B → A : Hello(signPubB, dhPubB, nonceB)
 *   A → B : Auth( Ed25519_A( "farhop/auth/v1" || nonceB || nonceA || signPubA || signPubB ) )
 *   B → A : Auth( Ed25519_B( "farhop/auth/v1" || nonceA || nonceB || signPubB || signPubA ) )
 *
 * Each side signs the *peer's* nonce first, so a signature can never be
 * replayed onto another link or reflected back. Nothing about the transport
 * (endpoint name, Nearby auth digits) is trusted.
 *
 * The voice key for the link is derived from the static X25519 pair plus both
 * nonces, so it is unique per link even between the same two phones.
 */
object LinkAuth {
    private val CTX = "farhop/auth/v1".toByteArray()
    private const val VOICE_INFO = "farhop/voice/v1"

    fun sign(me: LocalIdentity, myNonce: ByteArray, peer: Hello): ByteArray =
        Crypto.sign(me.signPriv, CTX + peer.nonce + myNonce + me.signPub + peer.signPub)

    fun verify(me: LocalIdentity, myNonce: ByteArray, peer: Hello, sig: ByteArray): Boolean =
        Crypto.verify(peer.signPub, CTX + myNonce + peer.nonce + peer.signPub + me.signPub, sig)

    fun voiceKey(me: LocalIdentity, myNonce: ByteArray, peer: Hello): ByteArray {
        val shared = Crypto.dh(me.dhPriv, peer.dhPub)
        // Both sides must build the same salt: order the nonces by signing key.
        val salt = if (lexLess(me.signPub, peer.signPub)) myNonce + peer.nonce else peer.nonce + myNonce
        return Crypto.hkdf(shared, salt, VOICE_INFO)
    }

    /** Talk ids from the "lower" key use bit 31 = 0, the other side bit 31 = 1: no nonce collisions. */
    fun talkIdBase(me: LocalIdentity, peer: Hello): Int =
        if (lexLess(me.signPub, peer.signPub)) 0 else Int.MIN_VALUE

    private fun lexLess(a: ByteArray, b: ByteArray): Boolean {
        for (i in a.indices) {
            val x = a[i].toInt() and 0xFF
            val y = b[i].toInt() and 0xFF
            if (x != y) return x < y
        }
        return false
    }
}
