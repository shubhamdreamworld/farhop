package app.farhop.audio

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import app.farhop.data.SettingsRepository
import app.farhop.util.MeshLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.Locale
import kotlin.coroutines.resume

/**
 * Offline speech-to-text over Android's own on-device recogniser
 * ([SpeechRecognizer.createOnDeviceSpeechRecognizer]). Nothing is bundled with
 * the app and nothing leaves the phone: `EXTRA_PREFER_OFFLINE` is set and the
 * recogniser is the on-device one, which has no network path at all.
 *
 * Feeding already-captured PCM (rather than the microphone) needs the
 * `EXTRA_AUDIO_SOURCE` pipe that arrived in Android 13 (API 33). On Android
 * 10–12 the class reports itself unavailable and [transcribe] returns null;
 * the UI explains that instead of recording.
 *
 * Whether a phone has the recogniser at all is up to the vendor: Pixels and
 * most phones with "Speech Services by Google" do, many Play-less or heavily
 * skinned phones do not, and a language model may have to be downloaded once
 * (see [support] and [downloadModel]).
 */
class Transcriber(
    private val context: Context,
    private val settings: SettingsRepository,
) {
    enum class Status {
        /** Android 13+ is needed to transcribe a captured burst. */
        NEEDS_ANDROID_13,
        /** This phone has no on-device recogniser. */
        NOT_ON_THIS_PHONE,
        /** The chosen language is installed and ready. */
        INSTALLED,
        /** The recogniser can do the language but its model is not downloaded yet. */
        DOWNLOADABLE,
        /** The recogniser exists but cannot do this language offline. */
        LANGUAGE_UNSUPPORTED,
        /** The recogniser did not answer the support query. */
        UNKNOWN,
    }

    data class Support(
        val status: Status,
        val language: String,
        /** Languages whose on-device model is installed. */
        val installed: List<String> = emptyList(),
        /** Languages the recogniser can download a model for. */
        val supported: List<String> = emptyList(),
    )

    /** True when a captured burst can be transcribed on this phone at all. */
    fun available(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)

    /** The BCP-47 tag that will be used: the setting, or the device locale when unset. */
    suspend fun language(): String = resolveLanguage(settings.current().voiceTextLanguage)

    /**
     * Transcribes PCM16 mono at [sampleRate]. Returns the best hypothesis, ""
     * when the recogniser heard no words, or null when on-device recognition is
     * unavailable or failed. Never throws.
     */
    suspend fun transcribe(pcm16: ByteArray, sampleRate: Int): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            MeshLog.w("voice-to-text needs Android 13+ (API ${Build.VERSION.SDK_INT})")
            return null
        }
        if (!available()) return null
        if (pcm16.isEmpty()) return ""
        val lang = language()
        return try {
            transcribeOnDevice(pcm16, sampleRate, lang)
        } catch (e: Exception) {
            MeshLog.e("voice-to-text failed", e)
            null
        }
    }

    /** Asks the recogniser what it can do for [language] (default: the configured one). */
    suspend fun support(language: String? = null): Support {
        val lang = language ?: language()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return Support(Status.NEEDS_ANDROID_13, lang)
        if (!available()) return Support(Status.NOT_ON_THIS_PHONE, lang)
        return try {
            querySupport(lang)
        } catch (e: Exception) {
            MeshLog.w("recognition support query failed", e)
            Support(Status.UNKNOWN, lang)
        }
    }

    /** Asks the system to fetch the on-device model for [language]. Fire-and-forget; re-run [support] later. */
    suspend fun downloadModel(language: String? = null): Boolean {
        val lang = language ?: language()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !available()) return false
        return withContext(Dispatchers.Main.immediate) {
            val r = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull() ?: return@withContext false
            try {
                r.triggerModelDownload(recognitionIntent(lang))
                true
            } catch (e: Exception) {
                MeshLog.w("model download request failed", e); false
            } finally {
                // The download is owned by the system service; destroying our handle does not cancel it.
                runCatching { r.destroy() }
            }
        }
    }

    // ---- API 33+ -------------------------------------------------------------

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun transcribeOnDevice(pcm: ByteArray, sampleRate: Int, lang: String): String? = coroutineScope {
        val durationMs = pcm.size / 2L * 1000L / sampleRate
        val pipe = ParcelFileDescriptor.createPipe() // [read, write]
        val readEnd = pipe[0]
        val writeEnd = pipe[1]

        // The recogniser reads the pipe at its own pace; a 60 s burst is ~2 MB and
        // a pipe holds 64 KB, so the writer must run on its own thread.
        val writer = launch(Dispatchers.IO) {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { out ->
                    var off = 0
                    while (off < pcm.size && isActive) {
                        val n = minOf(WRITE_CHUNK, pcm.size - off)
                        out.write(pcm, off, n)
                        off += n
                    }
                }
            } catch (e: IOException) {
                // Recogniser closed its end early (error or cancel): nothing to do.
            }
        }

        val result = withTimeoutOrNull(BASE_TIMEOUT_MS + 2 * durationMs) {
            withContext(Dispatchers.Main.immediate) {
                val recognizer = try {
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                } catch (e: Exception) {
                    MeshLog.e("on-device recogniser could not be created", e)
                    return@withContext null
                }
                try {
                    suspendCancellableCoroutine<String?> { cont ->
                        recognizer.setRecognitionListener(object : RecognitionListener {
                            override fun onResults(results: Bundle?) {
                                val best = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                                if (cont.isActive) cont.resume(best?.trim() ?: "")
                            }

                            override fun onError(error: Int) {
                                if (!cont.isActive) return
                                when (error) {
                                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> cont.resume("")
                                    else -> {
                                        MeshLog.w("voice-to-text error $error")
                                        cont.resume(null)
                                    }
                                }
                            }

                            override fun onReadyForSpeech(params: Bundle?) = Unit
                            override fun onBeginningOfSpeech() = Unit
                            override fun onRmsChanged(rmsdB: Float) = Unit
                            override fun onBufferReceived(buffer: ByteArray?) = Unit
                            override fun onEndOfSpeech() = Unit
                            override fun onPartialResults(partialResults: Bundle?) = Unit
                            override fun onEvent(eventType: Int, params: Bundle?) = Unit
                        })
                        val intent = recognitionIntent(lang).apply {
                            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readEnd)
                            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, sampleRate)
                            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                        }
                        recognizer.startListening(intent)
                        cont.invokeOnCancellation { runCatching { recognizer.cancel() } }
                    }
                } finally {
                    runCatching { recognizer.destroy() }
                }
            }
        }
        if (result == null) MeshLog.w("voice-to-text gave no result for ${durationMs} ms of audio")
        // Our copies of both ends: the service got its own dup over Binder when the intent was sent.
        runCatching { readEnd.close() }
        writer.cancel()
        runCatching { writeEnd.close() }
        result
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun querySupport(lang: String): Support = withContext(Dispatchers.Main.immediate) {
        val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        try {
            withTimeoutOrNull(SUPPORT_TIMEOUT_MS) {
                suspendCancellableCoroutine<Support> { cont ->
                    recognizer.checkRecognitionSupport(
                        recognitionIntent(lang),
                        context.mainExecutor,
                        object : RecognitionSupportCallback {
                            override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                                if (cont.isActive) cont.resume(classify(lang, recognitionSupport))
                            }

                            override fun onError(error: Int) {
                                MeshLog.w("recognition support error $error")
                                if (cont.isActive) cont.resume(Support(Status.UNKNOWN, lang))
                            }
                        },
                    )
                }
            } ?: Support(Status.UNKNOWN, lang)
        } finally {
            runCatching { recognizer.destroy() }
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun classify(lang: String, s: RecognitionSupport): Support {
        val installed = s.installedOnDeviceLanguages
        val supported = s.supportedOnDeviceLanguages
        val pending = s.pendingOnDeviceLanguages
        val status = when {
            matchTag(installed, lang) != null -> Status.INSTALLED
            matchTag(pending, lang) != null || matchTag(supported, lang) != null -> Status.DOWNLOADABLE
            else -> Status.LANGUAGE_UNSUPPORTED
        }
        return Support(status, lang, installed = installed, supported = (supported + installed).distinct())
    }

    private fun recognitionIntent(lang: String): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }

    companion object {
        /** Longest burst that is kept for transcription. */
        const val MAX_BURST_MS = 60_000
        private const val BASE_TIMEOUT_MS = 15_000L
        private const val SUPPORT_TIMEOUT_MS = 6_000L
        private const val WRITE_CHUNK = 16 * 1024

        /** "" or blank means the device locale. */
        fun resolveLanguage(setting: String?): String {
            val s = setting?.trim().orEmpty()
            return if (s.isEmpty()) Locale.getDefault().toLanguageTag() else s
        }

        /**
         * Finds [tag] in [tags]: exact match first (case-insensitive), else the
         * first entry with the same language subtag, so "en-IN" accepts "en-US"
         * when the vendor only ships one English model. Null when nothing fits.
         */
        fun matchTag(tags: List<String>, tag: String): String? {
            if (tags.isEmpty()) return null
            tags.firstOrNull { it.equals(tag, ignoreCase = true) }?.let { return it }
            val lang = tag.substringBefore('-').lowercase()
            if (lang.isEmpty()) return null
            return tags.firstOrNull { it.substringBefore('-').equals(lang, ignoreCase = true) }
        }
    }
}
