package app.farhop.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.farhop.AppContainer
import app.farhop.audio.Transcriber
import app.farhop.data.MeshSettings
import app.farhop.identity.LocalIdentity
import app.farhop.mesh.LinkInfo
import app.farhop.mesh.PowerPolicy
import app.farhop.security.Vault
import app.farhop.transport.Endpoint
import app.farhop.transport.TransportState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Everything the shell (lock gate, header, bottom bar, onboarding gate) needs, in one state. */
data class MeshUiState(
    val vault: Vault.State = Vault.State.LOCKED,
    val uiLocked: Boolean = true,
    val identity: LocalIdentity? = null,
    val identityLoaded: Boolean = false,
    val identityFileExists: Boolean = false,
    val settings: MeshSettings = MeshSettings(),
    val running: Boolean = false,
    val transport: TransportState = TransportState.STOPPED,
    val links: Map<String, LinkInfo> = emptyMap(),
    val endpoints: Map<String, Endpoint> = emptyMap(),
    val unread: Int = 0,
    val carried: Int = 0,
    val ownQueued: Int = 0,
    val heldBytes: Long = 0,
    val powerTier: PowerPolicy.Tier = PowerPolicy.Tier.ACTIVE,
    val schedule: PowerPolicy.Schedule = PowerPolicy.schedule(PowerPolicy.Tier.ACTIVE, 0),
    val scanning: Boolean = false,
) {
    val authenticatedLinks: List<LinkInfo> get() = links.values.filter { it.authenticated }.sortedBy { it.connectedAt }
    val anonymousLinks: List<LinkInfo> get() = links.values.filter { it.anonymous }.sortedBy { it.connectedAt }
    val discovering: Int get() = endpoints.values.count { it.id !in links }
}

@OptIn(ExperimentalCoroutinesApi::class)
class MeshViewModel(private val c: AppContainer) : ViewModel() {

    private val loaded = MutableStateFlow(false)

    private data class Base(val id: LocalIdentity?, val loaded: Boolean, val settings: MeshSettings, val running: Boolean, val transport: TransportState)
    private data class Live(val links: Map<String, LinkInfo>, val endpoints: Map<String, Endpoint>, val unread: Int)
    private data class Dtn(val carried: Int, val own: Int, val held: Long)
    private data class Power(val tier: PowerPolicy.Tier, val schedule: PowerPolicy.Schedule, val scanning: Boolean)

    /** Nothing that touches the database is subscribed to until the vault is open. */
    val state: StateFlow<MeshUiState> = combine(c.vault.state, c.vault.uiLocked) { vs, ul -> vs to ul }
        .flatMapLatest { (vs, ul) ->
            if (vs != Vault.State.UNLOCKED) {
                flowOf(MeshUiState(vault = vs, uiLocked = ul, identityLoaded = true, identityFileExists = c.identityStore.exists))
            } else {
                combine(
                    combine(c.identityStore.identity, loaded, c.settings.settings, c.engine.running, c.engine.transportState) { id, l, s, r, t -> Base(id, l, s, r, t) },
                    combine(c.engine.links, c.engine.endpoints, c.messages.unreadCount()) { l, e, u -> Live(l, e, u) },
                    combine(c.db.bundles().observeCarriedCount(), c.db.bundles().observeOwnQueuedCount(), c.db.bundles().observeHeldBytes()) { a, b, h -> Dtn(a, b, h) },
                    combine(c.engine.powerTier, c.engine.schedule, c.engine.discovering) { t, s, d -> Power(t, s, d) },
                ) { base, live, dtn, power ->
                    MeshUiState(
                        vault = vs,
                        uiLocked = ul,
                        identity = base.id,
                        identityLoaded = base.loaded,
                        identityFileExists = c.identityStore.exists,
                        settings = base.settings,
                        running = base.running,
                        transport = base.transport,
                        links = live.links,
                        endpoints = live.endpoints,
                        unread = live.unread,
                        carried = dtn.carried,
                        ownQueued = dtn.own,
                        heldBytes = dtn.held,
                        powerTier = power.tier,
                        schedule = power.schedule,
                        scanning = power.scanning,
                    )
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MeshUiState(vault = c.vault.state.value, uiLocked = c.vault.uiLocked.value))

    init {
        viewModelScope.launch {
            c.vault.state.collect { vs ->
                if (vs == Vault.State.UNLOCKED && !loaded.value) {
                    c.onUnlocked()
                    loaded.value = true
                } else if (vs != Vault.State.UNLOCKED) {
                    loaded.value = false
                }
            }
        }
    }

    suspend fun createVault(passcode: String): Boolean = c.createVault(passcode)
    suspend fun unlock(passcode: String): Vault.Attempt = c.vault.unlock(passcode)
    suspend fun changePasscode(old: String, new: String): Boolean = c.vault.changePasscode(old, new)
    suspend fun eraseEverything() = c.eraseEverything()
    fun lockNow() = c.vault.lockUi()

    suspend fun createIdentity(name: String): LocalIdentity = c.identityStore.create(name)
    fun finishOnboarding() = viewModelScope.launch { c.settings.setOnboarded(true) }
    fun rename(name: String) = viewModelScope.launch { c.identityStore.rename(name) }
    fun setRelay(v: Boolean) = viewModelScope.launch { c.settings.setRelayEnabled(v) }
    fun setAutoStart(v: Boolean) = viewModelScope.launch { c.settings.setMeshAutoStart(v) }
    fun setPrivateNotifications(v: Boolean) = viewModelScope.launch { c.settings.setPrivateNotifications(v) }
    fun setBlockScreenshots(v: Boolean) = viewModelScope.launch { c.settings.setBlockScreenshots(v) }
    fun setTtlHours(v: Int) = viewModelScope.launch { c.settings.setTtlHours(v) }
    fun setMaxHops(v: Int) = viewModelScope.launch { c.settings.setMaxHops(v) }
    fun setQuotaMb(v: Int) = viewModelScope.launch { c.settings.setStorageQuotaMb(v) }
    fun setVoiceTextLanguage(v: String) = viewModelScope.launch { c.settings.setVoiceTextLanguage(v) }
    fun setDiscoverable(v: Boolean) = viewModelScope.launch { c.settings.setDiscoverable(v) }
    fun setPowerMode(v: Int) = viewModelScope.launch { c.settings.setPowerMode(v) }
    fun setSprayCopies(v: Int) = viewModelScope.launch { c.settings.setSprayCopies(v) }
    fun setLockAfterMinutes(v: Int) = viewModelScope.launch { c.settings.setLockAfterMinutes(v) }
    fun setNightMode(v: Boolean) = viewModelScope.launch { c.settings.setNightMode(v) }
    fun setShareLocation(v: Boolean) = viewModelScope.launch { c.settings.setShareLocation(v) }
    fun setAutoPlayNotes(v: Boolean) = viewModelScope.launch { c.settings.setAutoPlayNotes(v) }
    fun setSosListen(v: Boolean) = viewModelScope.launch { c.settings.setSosListen(v) }
    fun setFastWifi(v: Boolean) = viewModelScope.launch { c.settings.setFastWifi(v) }
    fun setSmartScan(v: Boolean) = viewModelScope.launch { c.settings.setSmartScan(v) }
    fun setAiHelp(v: Boolean) = viewModelScope.launch { c.settings.setAiHelp(v) } // the capability change goes out by itself (AppContainer)
    fun boost() = c.engine.boost()

    fun keystoreLevel() = c.keystoreLevel()

    /** On-device speech-to-text, for the Settings status row. */
    val transcriber: Transcriber get() = c.transcriber
}
