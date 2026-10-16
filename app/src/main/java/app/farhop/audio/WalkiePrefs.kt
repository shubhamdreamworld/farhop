package app.farhop.audio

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

private val Context.walkieStore: DataStore<Preferences> by preferencesDataStore("walkie")

/** Which hardware key is the talk key while the app is in front. */
object TalkKey {
    const val VOLUME_DOWN = 0
    const val VOLUME_UP = 1
}

/** Where received voice comes out. */
object AudioOutput {
    const val SPEAKER = 0
    const val EARPIECE = 1
}

/**
 * Everything the walkie layer remembers. Its own DataStore file so the main
 * settings store (data/) stays untouched. [channel] is "c:<nodeId>" for one
 * friend or "g:<groupId>" for a group; empty = pick the first friend.
 */
data class WalkieSettings(
    val enabled: Boolean = false,
    val talkKey: Int = TalkKey.VOLUME_DOWN,
    val rogerBeep: Boolean = true,
    val voxEnabled: Boolean = false,
    val voxSensitivity: Int = VoxGate.DEFAULT_SENSITIVITY,
    val output: Int = AudioOutput.SPEAKER,
    val loud: Boolean = false,
    val channel: String = "",
)

class WalkiePrefs(private val context: Context) {
    private object K {
        val enabled = booleanPreferencesKey("enabled")
        val key = intPreferencesKey("talk_key")
        val roger = booleanPreferencesKey("roger_beep")
        val vox = booleanPreferencesKey("vox")
        val voxLevel = intPreferencesKey("vox_sensitivity")
        val output = intPreferencesKey("output")
        val loud = booleanPreferencesKey("loud")
        val channel = stringPreferencesKey("channel")
    }

    val settings: Flow<WalkieSettings> = context.walkieStore.data.map { p ->
        val d = WalkieSettings()
        WalkieSettings(
            enabled = p[K.enabled] ?: d.enabled,
            talkKey = p[K.key] ?: d.talkKey,
            rogerBeep = p[K.roger] ?: d.rogerBeep,
            voxEnabled = p[K.vox] ?: d.voxEnabled,
            voxSensitivity = p[K.voxLevel] ?: d.voxSensitivity,
            output = p[K.output] ?: d.output,
            loud = p[K.loud] ?: d.loud,
            channel = p[K.channel] ?: d.channel,
        )
    }

    suspend fun current(): WalkieSettings = settings.first()

    suspend fun setEnabled(v: Boolean) = context.walkieStore.edit { it[K.enabled] = v }
    suspend fun setTalkKey(v: Int) = context.walkieStore.edit { it[K.key] = v.coerceIn(0, 1) }
    suspend fun setRogerBeep(v: Boolean) = context.walkieStore.edit { it[K.roger] = v }
    suspend fun setVoxEnabled(v: Boolean) = context.walkieStore.edit { it[K.vox] = v }
    suspend fun setVoxSensitivity(v: Int) = context.walkieStore.edit { it[K.voxLevel] = v.coerceIn(0, 100) }
    suspend fun setOutput(v: Int) = context.walkieStore.edit { it[K.output] = v.coerceIn(0, 1) }
    suspend fun setLoud(v: Boolean) = context.walkieStore.edit { it[K.loud] = v }
    suspend fun setChannel(v: String) = context.walkieStore.edit { it[K.channel] = v.take(40) }
}
