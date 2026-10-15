package app.farhop.security

import android.content.Context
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
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.io.File

/**
 * The passcode-protected root of all local secrets.
 *
 *   kek  = Argon2id(passcode, salt, 64 MiB, 3 passes)           — slow on purpose
 *   dek  = random 32 bytes, generated once
 *   file = Keystore_AES-GCM( ChaCha20-Poly1305(kek, dek) )      — two locks, both needed
 *
 * The Keystore layer binds the file to this phone's secure hardware, so the
 * passcode cannot be brute-forced on another computer; the Argon2 layer means
 * that even on this phone, without the passcode, the data key is unreachable.
 * Everything else (the SQLCipher database, the identity file, forward-secret
 * chain keys, message bodies) is encrypted under keys derived from [dek].
 *
 * Five wrong passcodes in a row erase the app's data. Attempt counting is
 * persisted so killing the app does not reset it, and a delay kicks in after
 * the third miss so a child's taps do not wipe a phone in two seconds.
 *
 * The data key stays in memory while the process lives (the mesh keeps
 * receiving while the screen is locked — that is a UI lock, see [uiLocked]);
 * after a reboot the passcode is required before anything can run.
 */
class Vault(private val context: Context, private val keystore: KeystoreWrap) : SecretBox {

    enum class State { NONE, LOCKED, UNLOCKED }

    sealed interface Attempt {
        data object Success : Attempt
        data class Wrong(val remaining: Int, val waitMs: Long) : Attempt
        data class Wait(val waitMs: Long) : Attempt
        data object Wiped : Attempt
    }

    @OptIn(ExperimentalSerializationApi::class)
    @Serializable
    private class Header(
        val v: Int,
        @ByteString val salt: ByteArray,
        val memKb: Int,
        val iters: Int,
        val par: Int,
        @ByteString val wrapped: ByteArray,
        val createdAt: Long,
    )

    private val cbor = Cbor { ignoreUnknownKeys = true }
    private val file = File(context.filesDir, "vault.bin")
    private val attemptsFile = File(context.filesDir, "vault.attempts")
    private val mutex = Mutex()

    @Volatile private var dek: ByteArray? = null
    @Volatile private var fieldKey: ByteArray? = null

    private val _state = MutableStateFlow(if (file.exists()) State.LOCKED else State.NONE)
    val state: StateFlow<State> = _state

    private val _uiLocked = MutableStateFlow(true)
    /** True when the lock screen should cover the app (keys may still be in memory). */
    val uiLocked: StateFlow<Boolean> = _uiLocked

    val exists: Boolean get() = file.exists()
    val isUnlocked: Boolean get() = dek != null

    // ---- lifecycle ----------------------------------------------------------

    suspend fun create(passcode: String): Boolean = mutex.withLock {
        withContext(Dispatchers.Default) {
            val salt = Crypto.randomBytes(16)
            val kek = derive(passcode, salt, MEM_KB, ITERS, PAR)
            val newDek = Crypto.randomBytes(32)
            val inner = sealWith(kek, newDek, AAD_DEK)
            val header = Header(1, salt, MEM_KB, ITERS, PAR, keystore.wrap(inner, AAD_FILE), System.currentTimeMillis())
            writeAtomically(file, cbor.encodeToByteArray(Header.serializer(), header))
            attemptsFile.delete()
            install(newDek)
            true
        }
    }

    suspend fun unlock(passcode: String): Attempt = mutex.withLock {
        withContext(Dispatchers.Default) {
            val (count, lastAt) = readAttempts()
            val wait = waitFor(count, lastAt)
            if (wait > 0) return@withContext Attempt.Wait(wait)
            val header = runCatching { cbor.decodeFromByteArray(Header.serializer(), file.readBytes()) }.getOrNull()
                ?: return@withContext Attempt.Wrong(0, 0)
            val kek = derive(passcode, header.salt, header.memKb, header.iters, header.par)
            val inner = keystore.unwrap(header.wrapped, AAD_FILE)
            val got = inner?.let { openWith(kek, it, AAD_DEK) }
            if (got == null || got.size != 32) {
                val n = count + 1
                writeAttempts(n, System.currentTimeMillis())
                if (n >= MAX_ATTEMPTS) {
                    MeshLog.w("vault: too many wrong passcodes, wiping")
                    wipeFiles()
                    return@withContext Attempt.Wiped
                }
                return@withContext Attempt.Wrong(MAX_ATTEMPTS - n, waitFor(n, System.currentTimeMillis()))
            }
            attemptsFile.delete()
            install(got)
            Attempt.Success
        }
    }

    suspend fun changePasscode(old: String, new: String): Boolean = mutex.withLock {
        withContext(Dispatchers.Default) {
            val current = dek ?: return@withContext false
            val header = runCatching { cbor.decodeFromByteArray(Header.serializer(), file.readBytes()) }.getOrNull() ?: return@withContext false
            val oldKek = derive(old, header.salt, header.memKb, header.iters, header.par)
            val inner = keystore.unwrap(header.wrapped, AAD_FILE) ?: return@withContext false
            val check = openWith(oldKek, inner, AAD_DEK) ?: return@withContext false
            if (!check.contentEquals(current)) return@withContext false
            val salt = Crypto.randomBytes(16)
            val kek = derive(new, salt, MEM_KB, ITERS, PAR)
            val fresh = Header(1, salt, MEM_KB, ITERS, PAR, keystore.wrap(sealWith(kek, current, AAD_DEK), AAD_FILE), header.createdAt)
            writeAtomically(file, cbor.encodeToByteArray(Header.serializer(), fresh))
            true
        }
    }

    /** UI lock only; the mesh keeps running with keys in memory. */
    fun lockUi() { _uiLocked.value = true }

    /** Erases every byte Farhop stored on this phone. The process should exit afterwards. */
    suspend fun wipeAll() = mutex.withLock { withContext(Dispatchers.IO) { wipeFiles() } }

    /** Passphrase bytes for SQLCipher: a key derived from the DEK, never the DEK itself. */
    fun databaseKey(): ByteArray = Crypto.hkdf(requireDek(), ByteArray(0), "farhop/vault/db/v1")

    fun attemptsLeft(): Int = MAX_ATTEMPTS - readAttempts().first

    // ---- SecretBox: per-field encryption under the field key -----------------

    override fun wrap(plaintext: ByteArray, aad: ByteArray): ByteArray {
        val key = fieldKey ?: throw IllegalStateException("vault locked")
        val nonce = Crypto.randomBytes(Crypto.NONCE_BYTES)
        return nonce + Crypto.seal(key, nonce, aad, plaintext)
    }

    override fun unwrap(blob: ByteArray, aad: ByteArray): ByteArray? {
        val key = fieldKey ?: return null
        if (blob.size < Crypto.NONCE_BYTES + Crypto.TAG_BYTES) return null
        return Crypto.open(key, blob.copyOfRange(0, Crypto.NONCE_BYTES), aad, blob.copyOfRange(Crypto.NONCE_BYTES, blob.size))
    }

    // ---- internals ----------------------------------------------------------

    private fun install(key: ByteArray) {
        dek = key
        fieldKey = Crypto.hkdf(key, ByteArray(0), "farhop/vault/field/v1")
        _state.value = State.UNLOCKED
        _uiLocked.value = false
    }

    private fun requireDek(): ByteArray = dek ?: throw IllegalStateException("vault locked")

    private fun derive(passcode: String, salt: ByteArray, memKb: Int, iters: Int, par: Int): ByteArray {
        val gen = Argon2BytesGenerator()
        gen.init(
            Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withSalt(salt)
                .withMemoryAsKB(memKb)
                .withIterations(iters)
                .withParallelism(par)
                .build(),
        )
        return ByteArray(32).also { gen.generateBytes(passcode.toByteArray(Charsets.UTF_8), it, 0, it.size) }
    }

    private fun sealWith(key: ByteArray, plain: ByteArray, aad: ByteArray): ByteArray {
        val nonce = Crypto.randomBytes(Crypto.NONCE_BYTES)
        return nonce + Crypto.seal(key, nonce, aad, plain)
    }

    private fun openWith(key: ByteArray, blob: ByteArray, aad: ByteArray): ByteArray? {
        if (blob.size < Crypto.NONCE_BYTES + Crypto.TAG_BYTES) return null
        return Crypto.open(key, blob.copyOfRange(0, Crypto.NONCE_BYTES), aad, blob.copyOfRange(Crypto.NONCE_BYTES, blob.size))
    }

    private fun readAttempts(): Pair<Int, Long> = runCatching {
        val t = attemptsFile.readText().split(' ')
        t[0].toInt() to t[1].toLong()
    }.getOrDefault(0 to 0L)

    private fun writeAttempts(n: Int, at: Long) = runCatching { attemptsFile.writeText("$n $at") }

    /** 0 ms for the first three misses, then 30 s, then 60 s. */
    private fun waitFor(count: Int, lastAt: Long): Long {
        val required = when {
            count >= 4 -> 60_000L
            count >= 3 -> 30_000L
            else -> 0L
        }
        return (lastAt + required - System.currentTimeMillis()).coerceAtLeast(0)
    }

    private fun wipeFiles() {
        dek = null; fieldKey = null
        runCatching { File(context.filesDir, "identity.bin").delete() }
        runCatching { File(context.filesDir, "identity.bin.tmp").delete() }
        runCatching { context.getDatabasePath("mesh.db").parentFile?.listFiles()?.forEach { it.delete() } }
        runCatching { File(context.filesDir, "datastore").deleteRecursively() }
        runCatching { context.cacheDir.deleteRecursively() }
        runCatching { attemptsFile.delete() }
        runCatching { file.delete() }
        _state.value = State.NONE
        _uiLocked.value = true
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) { target.writeBytes(bytes); tmp.delete() }
    }

    companion object {
        const val MAX_ATTEMPTS = 5
        const val PASSCODE_LENGTH = 6
        private const val MEM_KB = 64 * 1024
        private const val ITERS = 3
        private const val PAR = 2
        private val AAD_DEK = "farhop/vault/dek/v1".toByteArray()
        private val AAD_FILE = "farhop/vault/file/v1".toByteArray()
    }
}
