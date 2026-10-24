package app.farhop.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.store: DataStore<Preferences> by preferencesDataStore("settings")

object PowerMode {
    /** Adapt to battery, screen and foreground state. */
    const val AUTO = 0
    /** Scan continuously: fastest discovery, highest drain. */
    const val REACHABLE = 1
    /** Always behave as if the battery were low. */
    const val SAVER = 2
}

data class MeshSettings(
    /** Carry bundles for other people. Off = this phone only sends and receives its own. */
    val relayEnabled: Boolean = true,
    /** Keep the mesh service running after the app is backgrounded. */
    val meshAutoStart: Boolean = true,
    val privateNotifications: Boolean = true,
    val blockScreenshots: Boolean = false,
    val ttlHours: Int = 72,
    val maxHops: Int = 7,
    val storageQuotaMb: Int = 64,
    val onboarded: Boolean = false,
    /** BCP-47 tag for on-device voice-to-text, or "" for the device locale. */
    val voiceTextLanguage: String = "",
    /**
     * Introduce ourselves to phones that are not contacts yet. Off (default)
     * means strangers only ever see random presence tags; new contacts are made
     * by scanning codes. Relaying for strangers still works either way.
     */
    val discoverable: Boolean = false,
    val powerMode: Int = PowerMode.AUTO,
    /** Initial spray copies for binary Spray-and-Wait (1 = direct delivery only). */
    val sprayCopies: Int = 4,
    /** My status line, shown to friends ("Available", "Busy", anything short). */
    val statusText: String = "",
    /** Minutes in the background before the passcode is asked again (0 = every time). */
    val lockAfterMinutes: Int = 5,
    /** Night operations: true-black screens with red/amber light, for dark-adapted eyes and OLED battery. */
    val nightMode: Boolean = false,
    /** Send my position to friends every few minutes while the app runs (radar). */
    val shareLocation: Boolean = false,
    /** Voice notes from starred friends play out loud the moment they arrive. */
    val autoPlayNotes: Boolean = true,
    /** Listen for universal (unpaired) SOS beacons and relay them. */
    val sosListen: Boolean = true,
    /** Wi-Fi Aware data paths next to Nearby: faster links, no prompts, on phones that support it. */
    val fastWifi: Boolean = false,
    /** Learn how long to rest between scans in the background from when phones actually show up (beta). */
    val smartScan: Boolean = false,
    /** Answer friends' AI jobs (translate...) with this phone's on-device model, while Farhop is open. */
    val aiHelp: Boolean = false,
) {
    val ttlMillis: Long get() = ttlHours * 60L * 60L * 1000L
    val storageQuotaBytes: Long get() = storageQuotaMb * 1024L * 1024L
}

class SettingsRepository(private val context: Context) {
    private object K {
        val relay = booleanPreferencesKey("relay_enabled")
        val autoStart = booleanPreferencesKey("mesh_auto_start")
        val privateNotif = booleanPreferencesKey("private_notifications")
        val secure = booleanPreferencesKey("block_screenshots")
        val ttl = intPreferencesKey("ttl_hours")
        val hops = intPreferencesKey("max_hops")
        val quota = intPreferencesKey("storage_quota_mb")
        val onboarded = booleanPreferencesKey("onboarded")
        val voiceLang = stringPreferencesKey("voice_text_language")
        val discoverable = booleanPreferencesKey("discoverable")
        val powerMode = intPreferencesKey("power_mode")
        val spray = intPreferencesKey("spray_copies")
        val status = stringPreferencesKey("status_text")
        val lockAfter = intPreferencesKey("lock_after_minutes")
        val night = booleanPreferencesKey("night_mode")
        val shareLoc = booleanPreferencesKey("share_location")
        val autoPlay = booleanPreferencesKey("auto_play_notes")
        val sosListen = booleanPreferencesKey("sos_listen")
        val fastWifi = booleanPreferencesKey("fast_wifi")
        val smartScan = booleanPreferencesKey("smart_scan")
        val aiHelp = booleanPreferencesKey("ai_help")
    }

    val settings: Flow<MeshSettings> = context.store.data.map { p ->
        val d = MeshSettings()
        MeshSettings(
            relayEnabled = p[K.relay] ?: d.relayEnabled,
            meshAutoStart = p[K.autoStart] ?: d.meshAutoStart,
            privateNotifications = p[K.privateNotif] ?: d.privateNotifications,
            blockScreenshots = p[K.secure] ?: d.blockScreenshots,
            ttlHours = p[K.ttl] ?: d.ttlHours,
            maxHops = p[K.hops] ?: d.maxHops,
            storageQuotaMb = p[K.quota] ?: d.storageQuotaMb,
            onboarded = p[K.onboarded] ?: d.onboarded,
            voiceTextLanguage = p[K.voiceLang] ?: d.voiceTextLanguage,
            discoverable = p[K.discoverable] ?: d.discoverable,
            powerMode = p[K.powerMode] ?: d.powerMode,
            sprayCopies = p[K.spray] ?: d.sprayCopies,
            statusText = p[K.status] ?: d.statusText,
            lockAfterMinutes = p[K.lockAfter] ?: d.lockAfterMinutes,
            nightMode = p[K.night] ?: d.nightMode,
            shareLocation = p[K.shareLoc] ?: d.shareLocation,
            autoPlayNotes = p[K.autoPlay] ?: d.autoPlayNotes,
            sosListen = p[K.sosListen] ?: d.sosListen,
            fastWifi = p[K.fastWifi] ?: d.fastWifi,
            smartScan = p[K.smartScan] ?: d.smartScan,
            aiHelp = p[K.aiHelp] ?: d.aiHelp,
        )
    }

    suspend fun current(): MeshSettings = settings.first()

    suspend fun setRelayEnabled(v: Boolean) = context.store.edit { it[K.relay] = v }
    suspend fun setMeshAutoStart(v: Boolean) = context.store.edit { it[K.autoStart] = v }
    suspend fun setPrivateNotifications(v: Boolean) = context.store.edit { it[K.privateNotif] = v }
    suspend fun setBlockScreenshots(v: Boolean) = context.store.edit { it[K.secure] = v }
    suspend fun setTtlHours(v: Int) = context.store.edit { it[K.ttl] = v.coerceIn(1, 24 * 14) }
    suspend fun setMaxHops(v: Int) = context.store.edit { it[K.hops] = v.coerceIn(0, 16) }
    suspend fun setStorageQuotaMb(v: Int) = context.store.edit { it[K.quota] = v.coerceIn(8, 1024) }
    suspend fun setOnboarded(v: Boolean) = context.store.edit { it[K.onboarded] = v }
    suspend fun setVoiceTextLanguage(v: String) = context.store.edit { it[K.voiceLang] = v.trim().take(35) }
    suspend fun setDiscoverable(v: Boolean) = context.store.edit { it[K.discoverable] = v }
    suspend fun setPowerMode(v: Int) = context.store.edit { it[K.powerMode] = v.coerceIn(0, 2) }
    suspend fun setSprayCopies(v: Int) = context.store.edit { it[K.spray] = v.coerceIn(1, 8) }
    suspend fun setStatusText(v: String) = context.store.edit { it[K.status] = v.trim().take(MAX_STATUS_CHARS) }
    suspend fun setLockAfterMinutes(v: Int) = context.store.edit { it[K.lockAfter] = v.coerceIn(0, 24 * 60) }
    suspend fun setNightMode(v: Boolean) = context.store.edit { it[K.night] = v }
    suspend fun setShareLocation(v: Boolean) = context.store.edit { it[K.shareLoc] = v }
    suspend fun setAutoPlayNotes(v: Boolean) = context.store.edit { it[K.autoPlay] = v }
    suspend fun setSosListen(v: Boolean) = context.store.edit { it[K.sosListen] = v }
    suspend fun setFastWifi(v: Boolean) = context.store.edit { it[K.fastWifi] = v }
    suspend fun setSmartScan(v: Boolean) = context.store.edit { it[K.smartScan] = v }
    suspend fun setAiHelp(v: Boolean) = context.store.edit { it[K.aiHelp] = v }

    companion object {
        const val MAX_STATUS_CHARS = 60
    }
}
