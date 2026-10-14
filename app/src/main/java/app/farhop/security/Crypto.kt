package app.farhop.security

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * All cryptographic primitives used by the app, in one place, on top of the
 * Bouncy Castle lightweight API. Nothing here is a custom algorithm:
 *
 *  - X25519 for key agreement
 *  - Ed25519 for signatures
 *  - HKDF-SHA256 for key derivation
 *  - ChaCha20-Poly1305 for authenticated encryption
 *
 * Protocol-level composition lives in [app.farhop.protocol.BundleCodec]
 * and [app.farhop.mesh.LinkAuth]; see docs/security.md for the review notes.
 */
object Crypto {
    const val KEY_BYTES = 32
    const val NONCE_BYTES = 12
    const val TAG_BYTES = 16
    const val SIG_BYTES = 64

    private val rng = SecureRandom()

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { rng.nextBytes(it) }

    // ---- X25519 -------------------------------------------------------------

    class DhKeyPair(val priv: ByteArray, val pub: ByteArray)

    fun generateDh(): DhKeyPair {
        val priv = X25519PrivateKeyParameters(rng)
        return DhKeyPair(priv.encoded, priv.generatePublicKey().encoded)
    }

    fun dh(priv: ByteArray, peerPub: ByteArray): ByteArray {
        val agreement = X25519Agreement()
        agreement.init(X25519PrivateKeyParameters(priv, 0))
        val out = ByteArray(agreement.agreementSize)
        agreement.calculateAgreement(X25519PublicKeyParameters(peerPub, 0), out, 0)
        return out
    }

    // ---- Ed25519 ------------------------------------------------------------

    class SignKeyPair(val priv: ByteArray, val pub: ByteArray)

    fun generateSign(): SignKeyPair {
        val priv = Ed25519PrivateKeyParameters(rng)
        return SignKeyPair(priv.encoded, priv.generatePublicKey().encoded)
    }

    fun sign(priv: ByteArray, message: ByteArray): ByteArray {
        val signer = Ed25519Signer()
        signer.init(true, Ed25519PrivateKeyParameters(priv, 0))
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    fun verify(pub: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (pub.size != KEY_BYTES || signature.size != SIG_BYTES) return false
        return try {
            val verifier = Ed25519Signer()
            verifier.init(false, Ed25519PublicKeyParameters(pub, 0))
            verifier.update(message, 0, message.size)
            verifier.verifySignature(signature)
        } catch (_: Exception) {
            false
        }
    }

    // ---- HKDF ---------------------------------------------------------------

    fun hkdf(ikm: ByteArray, salt: ByteArray, info: String, length: Int = KEY_BYTES): ByteArray {
        val gen = HKDFBytesGenerator(SHA256Digest())
        gen.init(HKDFParameters(ikm, salt, info.toByteArray(Charsets.UTF_8)))
        return ByteArray(length).also { gen.generateBytes(it, 0, length) }
    }

    // ---- AEAD ---------------------------------------------------------------

    fun seal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray {
        require(key.size == KEY_BYTES && nonce.size == NONCE_BYTES)
        val cipher = ChaCha20Poly1305()
        cipher.init(true, AEADParameters(KeyParameter(key), TAG_BYTES * 8, nonce, aad))
        val out = ByteArray(cipher.getOutputSize(plaintext.size))
        val n = cipher.processBytes(plaintext, 0, plaintext.size, out, 0)
        cipher.doFinal(out, n)
        return out
    }

    /** Returns null when the tag does not verify; never throws on bad input. */
    fun open(key: ByteArray, nonce: ByteArray, aad: ByteArray, ciphertext: ByteArray): ByteArray? {
        if (key.size != KEY_BYTES || nonce.size != NONCE_BYTES || ciphertext.size < TAG_BYTES) return null
        return try {
            val cipher = ChaCha20Poly1305()
            cipher.init(false, AEADParameters(KeyParameter(key), TAG_BYTES * 8, nonce, aad))
            val out = ByteArray(cipher.getOutputSize(ciphertext.size))
            val n = cipher.processBytes(ciphertext, 0, ciphertext.size, out, 0)
            val total = n + cipher.doFinal(out, n)
            if (total == out.size) out else out.copyOf(total)
        } catch (_: InvalidCipherTextException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    // ---- Hashing ------------------------------------------------------------

    fun sha256(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        parts.forEach { md.update(it) }
        return md.digest()
    }

    /** Builds a 96-bit nonce from a 32-bit stream id and a 64-bit counter. */
    fun counterNonce(streamId: Int, counter: Long): ByteArray {
        val n = ByteArray(NONCE_BYTES)
        for (i in 0 until 4) n[i] = (streamId ushr (24 - 8 * i)).toByte()
        for (i in 0 until 8) n[4 + i] = (counter ushr (56 - 8 * i)).toByte()
        return n
    }
}
