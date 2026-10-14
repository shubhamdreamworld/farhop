package app.farhop.mesh

import app.farhop.identity.LocalIdentity
import app.farhop.protocol.Hello
import app.farhop.security.Crypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkAuthTest {

    private fun identity(name: String): LocalIdentity {
        val s = Crypto.generateSign()
        val d = Crypto.generateDh()
        return LocalIdentity(name, s.priv, s.pub, d.priv, d.pub, 0L)
    }

    private val a = identity("A")
    private val b = identity("B")
    private val nonceA = Crypto.randomBytes(32)
    private val nonceB = Crypto.randomBytes(32)
    private val helloA = Hello(a.signPub, a.dhPub, "A", nonceA, relay = true)
    private val helloB = Hello(b.signPub, b.dhPub, "B", nonceB, relay = true)

    @Test
    fun mutualAuthVerifies() {
        val sigA = LinkAuth.sign(a, nonceA, helloB)
        val sigB = LinkAuth.sign(b, nonceB, helloA)
        assertTrue(LinkAuth.verify(b, nonceB, helloA, sigA))
        assertTrue(LinkAuth.verify(a, nonceA, helloB, sigB))
    }

    @Test
    fun signatureCannotBeReplayedOnAnotherLink() {
        val sigA = LinkAuth.sign(a, nonceA, helloB)
        val freshNonceB = Crypto.randomBytes(32)
        assertFalse(LinkAuth.verify(b, freshNonceB, helloA, sigA))
    }

    @Test
    fun signatureCannotBeReflected() {
        val sigA = LinkAuth.sign(a, nonceA, helloB)
        // B tries to present A's signature back to A as if it were B's.
        assertFalse(LinkAuth.verify(a, nonceA, helloB, sigA))
    }

    @Test
    fun bothSidesDeriveTheSameVoiceKey() {
        assertArrayEquals(LinkAuth.voiceKey(a, nonceA, helloB), LinkAuth.voiceKey(b, nonceB, helloA))
        assertTrue(LinkAuth.talkIdBase(a, helloB) != LinkAuth.talkIdBase(b, helloA))
    }

    @Test
    fun aeadRejectsNonceReuseAcrossFlags() {
        val key = LinkAuth.voiceKey(a, nonceA, helloB)
        val nonce = Crypto.counterNonce(7, 3)
        val ct = Crypto.seal(key, nonce, byteArrayOf(1), byteArrayOf(9, 9, 9))
        assertTrue(Crypto.open(key, nonce, byteArrayOf(1), ct) != null)
        assertTrue(Crypto.open(key, nonce, byteArrayOf(2), ct) == null)
    }
}
