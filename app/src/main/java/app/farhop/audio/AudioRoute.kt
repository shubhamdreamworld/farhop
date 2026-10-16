package app.farhop.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import app.farhop.util.MeshLog

/**
 * Speaker vs earpiece and "loud" (speaker at full volume, restored afterwards).
 *
 * Earpiece playback goes through the voice-call path (usage
 * VOICE_COMMUNICATION + MODE_IN_COMMUNICATION), which is the only way Android
 * routes to the earpiece; speaker playback stays on the media path so a wired
 * or Bluetooth headset keeps working. [attributes] gives the AudioTrack
 * attributes to use for the current route; [apply] must be called before a
 * track is created with them.
 */
class AudioRoute(context: Context) {
    private val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    @Volatile private var output = AudioOutput.SPEAKER
    @Volatile private var loud = false
    private var savedVolume = -1
    private var savedMode = AudioManager.MODE_NORMAL

    val isEarpiece: Boolean get() = output == AudioOutput.EARPIECE

    /** Playback attributes for the current route (voice path for the earpiece, media otherwise). */
    fun attributes(): AudioAttributes =
        if (output == AudioOutput.EARPIECE) {
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        } else {
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        }

    /** True when the phone has an earpiece at all (tablets often do not). */
    fun hasEarpiece(): Boolean = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }

    @Synchronized
    fun apply(output: Int, loud: Boolean) {
        val out = if (output == AudioOutput.EARPIECE && !hasEarpiece()) AudioOutput.SPEAKER else output
        if (this.output != out) {
            this.output = out
            runCatching {
                if (out == AudioOutput.EARPIECE) {
                    savedMode = am.mode
                    am.mode = AudioManager.MODE_IN_COMMUNICATION
                    if (Build.VERSION.SDK_INT >= 31) {
                        am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }?.let { am.setCommunicationDevice(it) }
                    } else {
                        @Suppress("DEPRECATION")
                        am.isSpeakerphoneOn = false
                    }
                } else {
                    if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
                    am.mode = savedMode
                }
            }.onFailure { MeshLog.w("audio route failed", it) }
        }
        setLoud(loud && out == AudioOutput.SPEAKER)
    }

    private fun setLoud(on: Boolean) {
        if (loud == on) return
        loud = on
        runCatching {
            if (on) {
                savedVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0)
            } else if (savedVolume >= 0) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, savedVolume, 0)
                savedVolume = -1
            }
        }.onFailure { MeshLog.w("volume change failed", it) }
    }

    /** Back to normal: speaker route, previous volume. */
    fun release() = apply(AudioOutput.SPEAKER, loud = false)
}
