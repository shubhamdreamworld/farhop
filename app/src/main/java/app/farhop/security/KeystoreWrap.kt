package app.farhop.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-256-GCM key living in Android Keystore, used to wrap secrets that must be
 * persisted on disk: the identity private keys and message bodies in Room.
 *
 * The Keystore key itself never leaves secure hardware where the phone has it;
 * [securityLevel] reports what this device actually provides so Settings can
 * show it honestly instead of claiming "hardware-backed" everywhere.
 */
class KeystoreWrap(private val alias: String) : SecretBox {

    enum class Level { STRONGBOX, TEE, SOFTWARE, UNKNOWN }

    private val keyStore: KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    @Synchronized
    private fun key(): SecretKey {
        (keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            .apply { init(spec) }
            .generateKey()
    }

    /** Output layout: 12-byte IV || ciphertext || 16-byte tag. */
    override fun wrap(plaintext: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        val iv = cipher.iv
        val ct = cipher.doFinal(plaintext)
        return iv + ct
    }

    override fun unwrap(blob: ByteArray, aad: ByteArray): ByteArray? {
        if (blob.size < IV_BYTES + 16) return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 0, IV_BYTES))
            if (aad.isNotEmpty()) cipher.updateAAD(aad)
            cipher.doFinal(blob, IV_BYTES, blob.size - IV_BYTES)
        } catch (_: Exception) {
            null
        }
    }

    fun securityLevel(): Level = try {
        val factory = SecretKeyFactory.getInstance(key().algorithm, ANDROID_KEYSTORE)
        val info = factory.getKeySpec(key(), KeyInfo::class.java) as KeyInfo
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            when (info.securityLevel) {
                KeyProperties.SECURITY_LEVEL_STRONGBOX -> Level.STRONGBOX
                KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> Level.TEE
                KeyProperties.SECURITY_LEVEL_SOFTWARE -> Level.SOFTWARE
                else -> Level.UNKNOWN
            }
        } else {
            @Suppress("DEPRECATION")
            if (info.isInsideSecureHardware) Level.TEE else Level.SOFTWARE
        }
    } catch (_: Exception) {
        Level.UNKNOWN
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private val EMPTY = ByteArray(0)

        const val ALIAS_IDENTITY = "farhop.identity.v1"
        const val ALIAS_STORAGE = "farhop.storage.v1"
        /** Wraps the vault's data key so it can only be unwrapped on this very phone. */
        const val ALIAS_VAULT = "farhop.vault.v1"
    }
}
