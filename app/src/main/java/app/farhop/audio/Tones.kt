package app.farhop.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import app.farhop.util.MeshLog
import kotlin.math.PI
import kotlin.math.sin

/**
 * The radio sounds, generated on the fly so there are no audio assets:
 * [roger] (two quick falling notes when you let go), [chime] (a rising note
 * when someone starts talking), [busy] (two low buzzes when the channel is
 * taken). Short, quiet-ish, with 5 ms ramps so they never click. Each call
 * plays on its own static AudioTrack and releases it.
 */
object Tones {
    private const val RATE = 16_000

    fun roger(attrs: AudioAttributes) = play(attrs, seq(1_320f to 70, 990f to 90), gain = 0.35f)
    fun chime(attrs: AudioAttributes) = play(attrs, seq(660f to 60, 1_046f to 110), gain = 0.3f)
    fun busy(attrs: AudioAttributes) = play(attrs, seq(330f to 90, 0f to 60, 330f to 90), gain = 0.35f)
    /** Short tick on key down. */
    fun key(attrs: AudioAttributes) = play(attrs, seq(1_760f to 25), gain = 0.2f)
    /** SOS: three rising two-tone bursts, loud enough to hear through a pocket. */
    fun alarm(attrs: AudioAttributes) = play(attrs, seq(880f to 160, 1_320f to 160, 0f to 90, 880f to 160, 1_320f to 160, 0f to 90, 880f to 160, 1_760f to 320), gain = 0.9f)

    private fun seq(vararg notes: Pair<Float, Int>): ShortArray {
        val total = notes.sumOf { it.second } * RATE / 1000
        val out = ShortArray(total)
        var pos = 0
        for ((hz, ms) in notes) {
            val n = ms * RATE / 1000
            val ramp = (RATE * 5 / 1000).coerceAtMost(n / 2)
            for (i in 0 until n) {
                val env = when {
                    i < ramp -> i.toFloat() / ramp
                    i > n - ramp -> (n - i).toFloat() / ramp
                    else -> 1f
                }
                val v = if (hz == 0f) 0.0 else sin(2.0 * PI * hz * i / RATE)
                out[pos + i] = (v * env * Short.MAX_VALUE).toInt().toShort()
            }
            pos += n
        }
        return out
    }

    private fun play(attrs: AudioAttributes, pcm: ShortArray, gain: Float) {
        try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(
                    AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
                )
                .setBufferSizeInBytes(pcm.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(pcm, 0, pcm.size)
            track.setVolume(gain)
            track.setNotificationMarkerPosition(pcm.size)
            track.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
                override fun onMarkerReached(t: AudioTrack) { runCatching { t.release() } }
                override fun onPeriodicNotification(t: AudioTrack) {}
            })
            track.play()
        } catch (e: Exception) {
            MeshLog.w("tone failed", e)
        }
    }
}
