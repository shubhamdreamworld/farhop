package app.farhop.security

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.pqc.crypto.mlkem.MLKEMExtractor
import org.bouncycastle.pqc.crypto.mlkem.MLKEMGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyGenerationParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyPairGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPrivateKeyParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPublicKeyParameters
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * All cryptographic primitives used by the app, in one place, on top of the
 * Bouncy Castle lightweight API. Nothing here is a custom algorithm:
 *
 *  - X25519 for key agreement
 *  - ML-KEM-768 (FIPS 203) for post-quantum key encapsulation, hybrid with X25519
 *  - Ed25519 for signatures
 *  - HKDF-SHA256 / HMAC-SHA256 for key derivation and tags
 *  - ChaCha20-Poly1305 for authenticated encryption
 *
 * Protocol-level composition lives in [app.farhop.protocol.BundleCodec],
 * [app.farhop.protocol.Presence] and [app.farhop.mesh.LinkAuth]; see
 * docs/security.md for the review notes.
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

    /**
     * X25519 shared secret, or null for a malformed / small-order peer key
     * (all-zero result). Never throws: peer keys come from the network.
     */
    fun dh(priv: ByteArray, peerPub: ByteArray): ByteArray? {
        if (priv.size != KEY_BYTES || peerPub.size != KEY_BYTES) return null
        return try {
            val agreement = X25519Agreement()
            agreement.init(X25519PrivateKeyParameters(priv, 0))
            val out = ByteArray(agreement.agreementSize)
            agreement.calculateAgreement(X25519PublicKeyParameters(peerPub, 0), out, 0)
            if (out.all { it == 0.toByte() }) null else out
        } catch (_: Exception) {
            null
        }
    }

    /** Rejects the small-order / identity points that would make every agreement all-zero. */
    fun isUsableX25519(pub: ByteArray): Boolean = dh(X25519PrivateKeyParameters(rng).encoded, pub) != null

    // ---- ML-KEM-768 ---------------------------------------------------------

    /** Hybrid post-quantum KEM. Public key 1184 B, ciphertext 1088 B, shared secret 32 B. */
    object Kem {
        const val PUB_BYTES = 1184
        const val CT_BYTES = 1088
        private val params: MLKEMParameters = MLKEMParameters.ml_kem_768

        class KeyPair(val priv: ByteArray, val pub: ByteArray)
        class Encapsulated(val secret: ByteArray, val ciphertext: ByteArray)

        fun generate(): KeyPair {
            val gen = MLKEMKeyPairGenerator()
            gen.init(MLKEMKeyGenerationParameters(rng, params))
            val kp = gen.generateKeyPair()
            val priv = kp.private as MLKEMPrivateKeyParameters
            val pub = kp.public as MLKEMPublicKeyParameters
            return KeyPair(priv.encoded, pub.encoded)
        }

        fun encapsulate(pub: ByteArray): Encapsulated? {
            if (pub.size != PUB_BYTES) return null
            return try {
                val swe = MLKEMGenerator(rng).generateEncapsulated(MLKEMPublicKeyParameters(params, pub))
                Encapsulated(swe.secret, swe.encapsulation)
            } catch (_: Exception) {
                null
            }
        }

        fun decapsulate(priv: ByteArray, ciphertext: ByteArray): ByteArray? {
            if (ciphertext.size != CT_BYTES) return null
            return try {
                MLKEMExtractor(MLKEMPrivateKeyParameters(params, priv)).extractSecret(ciphertext)
            } catch (_: Exception) {
                null
            }
        }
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

    // ---- HKDF / HMAC --------------------------------------------------------

    fun hkdf(ikm: ByteArray, salt: ByteArray, info: String, length: Int = KEY_BYTES): ByteArray {
        val gen = HKDFBytesGenerator(SHA256Digest())
        gen.init(HKDFParameters(ikm, salt, info.toByteArray(Charsets.UTF_8)))
        return ByteArray(length).also { gen.generateBytes(it, 0, length) }
    }

    fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = HMac(SHA256Digest())
        mac.init(KeyParameter(key))
        mac.update(data, 0, data.size)
        return ByteArray(mac.macSize).also { mac.doFinal(it, 0) }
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

    /** True when [a] sorts before [b] as unsigned bytes; used to order two peers deterministically. */
    fun lexLess(a: ByteArray, b: ByteArray): Boolean {
        for (i in 0 until minOf(a.size, b.size)) {
            val x = a[i].toInt() and 0xFF
            val y = b[i].toInt() and 0xFF
            if (x != y) return x < y
        }
        return a.size < b.size
    }
}
