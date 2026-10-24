package app.farhop

import app.farhop.mesh.ScanLearner
import app.farhop.research.ResearchLog
import android.content.Context
import app.farhop.audio.PttEngine
import app.farhop.audio.Transcriber
import app.farhop.audio.WalkieController
import app.farhop.audio.WalkiePrefs
import app.farhop.data.MessagesRepository
import app.farhop.data.SettingsRepository
import app.farhop.data.db.MeshDatabase
import app.farhop.identity.IdentityStore
import app.farhop.media.MediaFiles
import app.farhop.mesh.MeshEngine
import app.farhop.security.KeystoreWrap
import app.farhop.sos.SosController
import app.farhop.security.Vault
import app.farhop.sideload.SideloadServer
import app.farhop.transport.MultiTransport
import app.farhop.transport.NearbyTransport
import app.farhop.transport.WifiAwareTransport
import kotlinx.coroutines.launch
import app.farhop.transport.NetworkDoctor
import app.farhop.util.MeshLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Hand-wired dependency graph. Small enough that a DI framework would add more
 * build complexity than it removes; everything is a lazy singleton for the
 * process lifetime. Anything that touches stored data ([db], [identityStore])
 * only works once the [vault] has been unlocked with the passcode.
 */
class AppContainer(context: Context) {
    private val app = context.applicationContext

    /**
     * Everything long-lived runs here. A bug in one background task must not take the whole app
     * down: a crash kills the process, the keys go with it, and the mesh stays off until the
     * passcode is entered again. Log it and keep the mesh up.
     */
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            kotlinx.coroutines.CoroutineExceptionHandler { _, e -> MeshLog.e("background task failed", e) },
    )

    /** True while the activity is started; feeds the power policy and the auto-lock. */
    val appForeground = MutableStateFlow(false)

    /** The 1:1 chat on screen right now, so its messages do not also raise a notification. */
    val currentChatId = MutableStateFlow<String?>(null)

    /** True while an activity Farhop itself launched (camera, picker, scanner) is in front; the auto-lock ignores that trip. */
    @Volatile var ownActivityInFront = false

    /** True once MeshService runs with the microphone foreground type, so Walkie mode can capture with the screen off. */
    val micServiceReady = MutableStateFlow(false)

    val identityKeystore by lazy { KeystoreWrap(KeystoreWrap.ALIAS_IDENTITY) } // pre-passcode builds sealed the identity with this
    val vaultKeystore by lazy { KeystoreWrap(KeystoreWrap.ALIAS_VAULT) }
    val vault by lazy { Vault(app, vaultKeystore) }
    val identityStore by lazy { IdentityStore(app, vault) }
    val settings by lazy { SettingsRepository(app) }
    val db by lazy { MeshDatabase.build(app, vault.databaseKey()) }
    val nearby by lazy { NearbyTransport(app, scope) }
    private val transportLazy = lazy {
        MultiTransport(scope, nearby) { if (fastWifi && WifiAwareTransport.supported(app)) WifiAwareTransport(app, scope) else null }
    }
    /** Nearby Connections always; Wi-Fi Aware beside it when the setting is on and the phone can. */
    val transport: MultiTransport by transportLazy
    @Volatile private var fastWifi = false
    /** Hands this phone's own APK to neighbours over a local hotspot. */
    val sideload by lazy { SideloadServer(app, scope) }

    init {
        scope.launch {
            settings.settings.collect { s ->
                fastWifi = s.fastWifi
                if (transportLazy.isInitialized()) transport.setSecondaryEnabled(s.fastWifi && WifiAwareTransport.supported(app))
            }
        }
    }
    /** Watches radios, permissions and Nearby failures; restarts the radio by itself where it can. */
    val doctor by lazy { NetworkDoctor(app, scope, transport, wantsBackground = { settings.current().meshAutoStart }) }
    val mediaFiles by lazy { MediaFiles(app, vault) }
    /** Opt-in research log (Settings → Research mode). */
    val research by lazy { ResearchLog(app, scope) }
    /** Smart scanning state: a few dozen numbers, kept in plain preferences (no personal data). */
    private val learnerPrefs by lazy { app.getSharedPreferences("scan_learner", android.content.Context.MODE_PRIVATE) }
    val scanLearner by lazy { ScanLearner(learnerPrefs.getString("state", null)) }
    val engine by lazy {
        MeshEngine(
            scope, identityStore, transport, db, settings, vault, mediaFiles, localCaps = PttEngine.localCaps(), research = research,
            scanLearner = scanLearner, saveScanLearner = { learnerPrefs.edit().putString("state", it).apply() },
        )
    }
    val transcriber by lazy { Transcriber(app, settings) }
    val ptt by lazy { PttEngine(app, scope, engine, transcriber) }
    val walkiePrefs by lazy { WalkiePrefs(app) }
    /** Distress: sealed parcels to friends plus a raw Bluetooth beacon anyone hears; alarms for incoming ones. */
    val sos by lazy { SosController(app, scope, engine, db = { db }, identity = identityStore, settings = settings) }
    /** Hardware-key / headset / notification push-to-talk, channels, VOX and the radio sounds. */
    val walkie by lazy {
        WalkieController(app, scope, walkiePrefs, ptt, engine, db = { db }, identity = identityStore).also { w ->
            w.micAllowed = { appForeground.value || micServiceReady.value }
        }
    }
    val messages by lazy { MessagesRepository(db, vault, engine) }

    /** Keystore level shown in Settings; the vault key is the one that matters now. */
    fun keystoreLevel() = vaultKeystore.securityLevel()

    /**
     * First passcode. On an install that predates the passcode, the identity
     * is re-sealed under the vault and the old, unencrypted database is thrown
     * away (it cannot be opened by SQLCipher); contacts have to be re-added.
     */
    suspend fun createVault(passcode: String): Boolean {
        // The old plaintext database must go *before* the vault flips to UNLOCKED, because the UI
        // starts observing the (lazily built, SQLCipher) database the moment it does.
        if (app.getDatabasePath(MeshDatabase.NAME).exists()) {
            MeshLog.w("replacing pre-passcode database with an encrypted one")
            app.deleteDatabase(MeshDatabase.NAME)
        }
        if (!vault.create(passcode)) return false
        onUnlocked()
        return true
    }

    /** After every successful unlock: make sure the identity is ours and loaded. */
    suspend fun onUnlocked() {
        identityStore.migrateFrom(identityKeystore)
        identityStore.load()
        mediaFiles.discardAllPlayables() // a clip left in the cache by a viewer the system killed
    }

    /** Wipes everything and leaves the process in a state where exiting is the only sane next step. */
    suspend fun eraseEverything() {
        runCatching { engine.stop() }
        vault.wipeAll()
        identityStore.clear()
    }
}
