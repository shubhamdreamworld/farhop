package app.farhop.mesh

import app.farhop.identity.LocalIdentity
import app.farhop.protocol.HelloBody
import app.farhop.protocol.Wire
import app.farhop.security.Crypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    private val helloABytes = Wire.encodeHello(helloA)
    private val helloBBytes = Wire.encodeHello(helloB)

    @Test
    fun mutualAuthVerifies() {
        val sigA = LinkAuth.sign(a, nonceA, helloABytes, nonceB, b.signPub)
        val sigB = LinkAuth.sign(b, nonceB, helloBBytes, nonceA, a.signPub)
        assertTrue(LinkAuth.verify(b, nonceB, nonceA, helloA, helloABytes, sigA))
        assertTrue(LinkAuth.verify(a, nonceA, nonceB, helloB, helloBBytes, sigB))
    }

    @Test
    fun signatureCannotBeReplayedOnAnotherLink() {
        val sigA = LinkAuth.sign(a, nonceA, helloABytes, nonceB, b.signPub)
        assertFalse(LinkAuth.verify(b, Crypto.randomBytes(32), nonceA, helloA, helloABytes, sigA))
    }

    @Test
    fun signatureCannotBeReflected() {
        val sigA = LinkAuth.sign(a, nonceA, helloABytes, nonceB, b.signPub)
        assertFalse(LinkAuth.verify(a, nonceA, nonceB, helloB, helloBBytes, sigA))
    }

    @Test
    fun everyHelloFieldIsAuthenticated() {
        val sigA = LinkAuth.sign(a, nonceA, helloABytes, nonceB, b.signPub)
        val swappedEph = HelloBody(a.signPub, a.dhPub, a.kemPub, Crypto.generateDh().pub, "A", relay = true)
        assertFalse(LinkAuth.verify(b, nonceB, nonceA, swappedEph, Wire.encodeHello(swappedEph), sigA))
        val swappedDh = HelloBody(a.signPub, Crypto.generateDh().pub, a.kemPub, ephA.pub, "A", relay = true)
        assertFalse(LinkAuth.verify(b, nonceB, nonceA, swappedDh, Wire.encodeHello(swappedDh), sigA))
        val swappedKem = HelloBody(a.signPub, a.dhPub, Crypto.Kem.generate().pub, ephA.pub, "A", relay = true)
        assertFalse(LinkAuth.verify(b, nonceB, nonceA, swappedKem, Wire.encodeHello(swappedKem), sigA))
        val renamed = HelloBody(a.signPub, a.dhPub, a.kemPub, ephA.pub, "Not A", relay = true)
        assertFalse(LinkAuth.verify(b, nonceB, nonceA, renamed, Wire.encodeHello(renamed), sigA))
    }

    @Test
    fun bothSidesDeriveTheSameSecrets() {
        val sa = LinkAuth.secrets(a, nonceA, ephA.priv, nonceB, helloB)!!
        val sb = LinkAuth.secrets(b, nonceB, ephB.priv, nonceA, helloA)!!
        assertArrayEquals(sa.voiceKey, sb.voiceKey)
        assertArrayEquals(sa.root, sb.root)
        assertFalse(sa.voiceKey.contentEquals(sa.root))
        assertTrue(LinkAuth.talkIdBase(a, b.signPub) != LinkAuth.talkIdBase(b, a.signPub))
        assertTrue(LinkAuth.helloStream(a.signPub, b.signPub) != LinkAuth.helloStream(b.signPub, a.signPub))
    }

    @Test
    fun smallOrderKeysYieldNoSecretsInsteadOfCrashing() {
        val zeroEph = HelloBody(b.signPub, b.dhPub, b.kemPub, ByteArray(32), "B", relay = true)
        assertNull(LinkAuth.secrets(a, nonceA, ephA.priv, nonceB, zeroEph))
        val zeroDh = HelloBody(b.signPub, ByteArray(32), b.kemPub, ephB.pub, "B", relay = true)
        assertNull(LinkAuth.secrets(a, nonceA, ephA.priv, nonceB, zeroDh))
        val shortKey = HelloBody(b.signPub, b.dhPub, b.kemPub, ByteArray(5), "B", relay = true)
        assertNull(LinkAuth.secrets(a, nonceA, ephA.priv, nonceB, shortKey))
        assertFalse(Crypto.isUsableX25519(ByteArray(32)))
        assertTrue(Crypto.isUsableX25519(b.dhPub))
    }

    @Test
    fun aeadRejectsNonceReuseAcrossFlags() {
        val key = LinkAuth.secrets(a, nonceA, ephA.priv, nonceB, helloB)!!.voiceKey
        val nonce = Crypto.counterNonce(7, 3)
        val ct = Crypto.seal(key, nonce, byteArrayOf(1), byteArrayOf(9, 9, 9))
        assertTrue(Crypto.open(key, nonce, byteArrayOf(1), ct) != null)
        assertTrue(Crypto.open(key, nonce, byteArrayOf(2), ct) == null)
    }
}
