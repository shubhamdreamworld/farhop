package app.farhop.mesh

import app.farhop.identity.LocalIdentity
import app.farhop.protocol.HelloBody
import app.farhop.security.Crypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkAuthTest {

    private fun identity(name: String): LocalIdentity {
        val s = Crypto.generateSign()
        val d = Crypto.generateDh()
        val k = Crypto.Kem.generate()
        return LocalIdentity(name, s.priv, s.pub, d.priv, d.pub, k.priv, k.pub, 0L)
    }

    private val a = identity("A")
    private val b = identity("B")
    private val ephA = Crypto.generateDh()
    private val ephB = Crypto.generateDh()
    private val nonceA = Crypto.randomBytes(32)
    private val nonceB = Crypto.randomBytes(32)
    private val helloA = HelloBody(a.signPub, a.dhPub, a.kemPub, ephA.pub, "A", relay = true)
    private val helloB = HelloBody(b.signPub, b.dhPub, b.kemPub, ephB.pub, "B", relay = true)

    @Test
    fun mutualAuthVerifies() {
        val sigA = LinkAuth.sign(a, nonceA, ephA.pub, nonceB, b.signPub)
        val sigB = LinkAuth.sign(b, nonceB, ephB.pub, nonceA, a.signPub)
        assertTrue(LinkAuth.verify(b, nonceB, nonceA, helloA, sigA))
        assertTrue(LinkAuth.verify(a, nonceA, nonceB, helloB, sigB))
    }

    @Test
    fun signatureCannotBeReplayedOnAnotherLink() {
        val sigA = LinkAuth.sign(a, nonceA, ephA.pub, nonceB, b.signPub)
        assertFalse(LinkAuth.verify(b, Crypto.randomBytes(32), nonceA, helloA, sigA))
    }

    @Test
    fun signatureCannotBeReflected() {
        val sigA = LinkAuth.sign(a, nonceA, ephA.pub, nonceB, b.signPub)
        assertFalse(LinkAuth.verify(a, nonceA, nonceB, helloB, sigA))
    }

    @Test
    fun substitutedEphemeralKeyIsDetected() {
        val sigA = LinkAuth.sign(a, nonceA, ephA.pub, nonceB, b.signPub)
        val swapped = HelloBody(a.signPub, a.dhPub, a.kemPub, Crypto.generateDh().pub, "A", relay = true)
        assertFalse(LinkAuth.verify(b, nonceB, nonceA, swapped, sigA))
    }

    @Test
    fun bothSidesDeriveTheSameSecrets() {
        val sa = LinkAuth.secrets(a, nonceA, ephA.priv, nonceB, helloB)
        val sb = LinkAuth.secrets(b, nonceB, ephB.priv, nonceA, helloA)
        assertArrayEquals(sa.voiceKey, sb.voiceKey)
        assertArrayEquals(sa.root, sb.root)
        assertFalse(sa.voiceKey.contentEquals(sa.root))
        assertTrue(LinkAuth.talkIdBase(a, b.signPub) != LinkAuth.talkIdBase(b, a.signPub))
        assertTrue(LinkAuth.helloStream(a.signPub, b.signPub) != LinkAuth.helloStream(b.signPub, a.signPub))
    }

    @Test
    fun aeadRejectsNonceReuseAcrossFlags() {
        val key = LinkAuth.secrets(a, nonceA, ephA.priv, nonceB, helloB).voiceKey
        val nonce = Crypto.counterNonce(7, 3)
        val ct = Crypto.seal(key, nonce, byteArrayOf(1), byteArrayOf(9, 9, 9))
        assertTrue(Crypto.open(key, nonce, byteArrayOf(1), ct) != null)
        assertTrue(Crypto.open(key, nonce, byteArrayOf(2), ct) == null)
    }
}
