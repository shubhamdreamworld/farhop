package app.farhop.identity

import android.content.Context
import app.farhop.security.Crypto
import app.farhop.security.SecretBox
import app.farhop.util.MeshLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.cbor.Cbor
import java.io.File

/**
 * Persists the local identity as a CBOR blob sealed by the vault (passcode +
 * Keystore) in app-private storage. There is deliberately no export: identity
 * recovery is a separate, explicit flow (see docs/security.md).
 */
class IdentityStore(context: Context, private val box: SecretBox, private val fileName: String = "identity.bin") {

    @OptIn(ExperimentalSerializationApi::class)
    @Serializable
    private class Blob(
        val v: Int,
        val name: String,
        @ByteString val signPriv: ByteArray,
        @ByteString val signPub: ByteArray,
        @ByteString val dhPriv: ByteArray,
        @ByteString val dhPub: ByteArray,
        val createdAt: Long,
        /** Added in v2; a v1 blob gets a fresh KEM pair on first load. */
        @ByteString val kemPriv: ByteArray? = null,
        @ByteString val kemPub: ByteArray? = null,
    )

    private val file = File(context.filesDir, fileName)
    private val mutex = Mutex()
    private val cbor = Cbor { ignoreUnknownKeys = true }

    private val _identity = MutableStateFlow<LocalIdentity?>(null)
    val identity: StateFlow<LocalIdentity?> = _identity

    val current: LocalIdentity? get() = _identity.value
    val exists: Boolean get() = file.exists()

    suspend fun load(): LocalIdentity? = mutex.withLock {
        _identity.value?.let { return it }
        withContext(Dispatchers.IO) {
            if (!file.exists()) return@withContext null
            val plain = box.unwrap(file.readBytes(), AAD) ?: run {
                MeshLog.e("identity blob failed to unwrap")
                return@withContext null
            }
            decode(plain)?.also { if (it.second) persist(it.first) }?.first
        }.also { _identity.value = it }
    }

    /**
     * Re-seals an identity written by an earlier build under [old] (the
     * Keystore-only wrapper) with the vault. Returns false if nothing to migrate.
     */
    suspend fun migrateFrom(old: SecretBox): Boolean = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (!file.exists()) return@withContext false
            val bytes = file.readBytes()
            if (box.unwrap(bytes, AAD) != null) return@withContext true // already ours
            val plain = old.unwrap(bytes, AAD) ?: return@withContext false
            val (id, _) = decode(plain) ?: return@withContext false
            persist(id)
            _identity.value = id
            true
        }
    }

    suspend fun create(name: String): LocalIdentity = mutex.withLock {
        val sign = Crypto.generateSign()
        val dh = Crypto.generateDh()
        val kem = Crypto.Kem.generate()
        val id = LocalIdentity(name.trim(), sign.priv, sign.pub, dh.priv, dh.pub, kem.priv, kem.pub, System.currentTimeMillis())
        persist(id)
        _identity.value = id
        id
    }

    suspend fun rename(name: String) = mutex.withLock {
        val old = _identity.value ?: return@withLock
        val renamed = LocalIdentity(name.trim(), old.signPriv, old.signPub, old.dhPriv, old.dhPub, old.kemPriv, old.kemPub, old.createdAt)
        persist(renamed)
        _identity.value = renamed
    }

    /** Drops the in-memory identity (after a wipe). */
    fun clear() { _identity.value = null }

    /** Returns the identity and whether it was upgraded and should be re-persisted. */
    private fun decode(plain: ByteArray): Pair<LocalIdentity, Boolean>? {
        val blob = runCatching { cbor.decodeFromByteArray(Blob.serializer(), plain) }.getOrNull() ?: return null
        val upgraded = blob.kemPriv == null || blob.kemPub == null
        val (kemPriv, kemPub) = if (!upgraded) blob.kemPriv!! to blob.kemPub!! else Crypto.Kem.generate().let { it.priv to it.pub }
        return LocalIdentity(blob.name, blob.signPriv, blob.signPub, blob.dhPriv, blob.dhPub, kemPriv, kemPub, blob.createdAt) to upgraded
    }

    private suspend fun persist(id: LocalIdentity) = withContext(Dispatchers.IO) {
        val blob = Blob(2, id.name, id.signPriv, id.signPub, id.dhPriv, id.dhPub, id.createdAt, id.kemPriv, id.kemPub)
        val wrapped = box.wrap(cbor.encodeToByteArray(Blob.serializer(), blob), AAD)
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(wrapped)
        if (!tmp.renameTo(file)) {
            file.writeBytes(wrapped)
            tmp.delete()
        }
    }

    private companion object {
        val AAD = "farhop/identity/v1".toByteArray()
    }
}
