package app.farhop.identity

import android.content.Context
import app.farhop.security.Crypto
import app.farhop.security.KeystoreWrap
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
 * Persists the local identity as a Keystore-wrapped CBOR blob in app-private
 * storage. There is deliberately no export: identity recovery is a separate,
 * explicit flow (see docs/security.md, "Device replacement").
 */
class IdentityStore(context: Context, private val keystore: KeystoreWrap) {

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
    )

    private val file = File(context.filesDir, "identity.bin")
    private val mutex = Mutex()
    private val cbor = Cbor { ignoreUnknownKeys = true }

    private val _identity = MutableStateFlow<LocalIdentity?>(null)
    val identity: StateFlow<LocalIdentity?> = _identity

    val current: LocalIdentity? get() = _identity.value

    suspend fun load(): LocalIdentity? = mutex.withLock {
        _identity.value?.let { return it }
        withContext(Dispatchers.IO) {
            if (!file.exists()) return@withContext null
            val plain = keystore.unwrap(file.readBytes(), AAD) ?: run {
                MeshLog.e("identity blob failed to unwrap; keystore key may have been reset")
                return@withContext null
            }
            val blob = cbor.decodeFromByteArray(Blob.serializer(), plain)
            LocalIdentity(blob.name, blob.signPriv, blob.signPub, blob.dhPriv, blob.dhPub, blob.createdAt)
        }.also { _identity.value = it }
    }

    suspend fun create(name: String): LocalIdentity = mutex.withLock {
        val sign = Crypto.generateSign()
        val dh = Crypto.generateDh()
        val id = LocalIdentity(name.trim(), sign.priv, sign.pub, dh.priv, dh.pub, System.currentTimeMillis())
        persist(id)
        _identity.value = id
        id
    }

    suspend fun rename(name: String) = mutex.withLock {
        val old = _identity.value ?: return@withLock
        val renamed = LocalIdentity(name.trim(), old.signPriv, old.signPub, old.dhPriv, old.dhPub, old.createdAt)
        persist(renamed)
        _identity.value = renamed
    }

    private suspend fun persist(id: LocalIdentity) = withContext(Dispatchers.IO) {
        val blob = Blob(1, id.name, id.signPriv, id.signPub, id.dhPriv, id.dhPub, id.createdAt)
        val wrapped = keystore.wrap(cbor.encodeToByteArray(Blob.serializer(), blob), AAD)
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
