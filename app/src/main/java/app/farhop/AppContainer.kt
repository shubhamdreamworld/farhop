package app.farhop

import android.content.Context
import app.farhop.audio.PttEngine
import app.farhop.audio.Transcriber
import app.farhop.data.MessagesRepository
import app.farhop.data.SettingsRepository
import app.farhop.data.db.MeshDatabase
import app.farhop.identity.IdentityStore
import app.farhop.mesh.MeshEngine
import app.farhop.security.KeystoreWrap
import app.farhop.transport.NearbyTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Hand-wired dependency graph. Small enough that a DI framework would add more
 * build complexity than it removes; everything is a lazy singleton for the
 * process lifetime.
 */
class AppContainer(context: Context) {
    private val app = context.applicationContext

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** True while the activity is started; feeds the power policy. */
    val appForeground = MutableStateFlow(false)

    val identityKeystore by lazy { KeystoreWrap(KeystoreWrap.ALIAS_IDENTITY) }
    val storageKeystore by lazy { KeystoreWrap(KeystoreWrap.ALIAS_STORAGE) }
    val identityStore by lazy { IdentityStore(app, identityKeystore) }
    val settings by lazy { SettingsRepository(app) }
    val db by lazy { MeshDatabase.build(app) }
    val transport by lazy { NearbyTransport(app, scope) }
    val engine by lazy { MeshEngine(scope, identityStore, transport, db, settings, storageKeystore, localCaps = PttEngine.localCaps()) }
    val transcriber by lazy { Transcriber(app, settings) }
    val ptt by lazy { PttEngine(app, scope, engine, transcriber) }
    val messages by lazy { MessagesRepository(db, storageKeystore, engine) }
}
