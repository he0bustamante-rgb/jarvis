package com.jarvis.assistant.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import com.jarvis.assistant.router.AlternativePicker
import com.jarvis.assistant.router.FastCommandRouter
import com.jarvis.assistant.router.MemoryIntentParser
import com.jarvis.assistant.tasks.TaskControl

/** One-shot transcription of what the user says after the wake word. Must be used on the main thread. */
class CommandListener(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var timeout: Runnable? = null
    private var pendingRetry: Runnable? = null
    private var generation = 0

    /** Last Android SpeechRecognizer error code (0 when none or recognition succeeded). */
    @Volatile var lastErrorCode: Int = 0
        private set

    fun listen(onResult: (String?) -> Unit) = listen(null, onResult)

    /**
     * [language] is a BCP-47 tag such as "es-CL" or "hi-IN". When an explicit Spanish locale is
     * rejected by the device's speech service, falls back through Latin American Spanish and the
     * system default instead of failing silently.
     */
    fun listen(language: String?, onResult: (String?) -> Unit) {
        cancel()
        lastErrorCode = 0
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            Log.w(TAG, "SpeechRecognizer is not available on this device")
            lastErrorCode = ERROR_UNAVAILABLE
            onResult(null)
            return
        }
        val candidates = languageCandidates(language)
        startAttempt(generation, candidates, index = 0, busyRetried = false, onResult = onResult)
    }

    private fun startAttempt(
        ticket: Int,
        candidates: List<String?>,
        index: Int,
        busyRetried: Boolean,
        onResult: (String?) -> Unit,
    ) {
        if (ticket != generation) return
        val lang = candidates.getOrNull(index)
        val r = try {
            SpeechRecognizer.createSpeechRecognizer(context)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to create SpeechRecognizer", t)
            lastErrorCode = ERROR_UNAVAILABLE
            onResult(null)
            return
        }
        recognizer = r
        var delivered = false
        fun clearTimers() {
            timeout?.let { main.removeCallbacks(it) }
            timeout = null
        }
        fun teardown() {
            clearTimers()
            runCatching { r.destroy() }
            if (recognizer === r) recognizer = null
        }
        fun deliver(text: String?) {
            if (delivered || ticket != generation) return
            delivered = true
            teardown()
            onResult(text)
        }
        fun armWatchdog(ms: Long) {
            timeout?.let { main.removeCallbacks(it) }
            val task = Runnable {
                if (!delivered && ticket == generation) {
                    Log.w(TAG, "SpeechRecognizer timed out for lang=$lang after ${ms}ms")
                    lastErrorCode = SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                    deliver(null)
                }
            }
            timeout = task
            main.postDelayed(task, ms)
        }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                lastErrorCode = 0
                val alternatives = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                deliver(
                    AlternativePicker.pick(alternatives) { text ->
                        FastCommandRouter.parse(text) != null || MemoryIntentParser.parse(text) != null || TaskControl.parse(text) != null
                    },
                )
            }

            override fun onError(error: Int) {
                if (delivered || ticket != generation) return
                Log.w(TAG, "SpeechRecognizer error=$error lang=$lang index=$index")
                lastErrorCode = error
                // If an explicit locale is unsupported/unavailable on this device, retry with the next fallback locale.
                if (error in LOCALE_ERRORS && index + 1 < candidates.size) {
                    delivered = true
                    teardown()
                    startAttempt(ticket, candidates, index + 1, busyRetried = false, onResult = onResult)
                    return
                }
                // After releasing AudioRecord, Samsung/Android sometimes returns BUSY or AUDIO once; retry after a short pause.
                if ((error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_AUDIO) && !busyRetried) {
                    delivered = true
                    teardown()
                    val retry = Runnable { startAttempt(ticket, candidates, index, busyRetried = true, onResult = onResult) }
                    pendingRetry = retry
                    main.postDelayed(retry, 280L)
                    return
                }
                deliver(null)
            }

            override fun onReadyForSpeech(params: Bundle?) {
                armWatchdog(INITIAL_LISTEN_TIMEOUT_MS)
            }

            override fun onBeginningOfSpeech() {
                armWatchdog(ACTIVE_SPEECH_TIMEOUT_MS)
            }

            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() {
                armWatchdog(POST_SPEECH_TIMEOUT_MS)
            }

            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            // Give the user enough breathing room between clauses so Android doesn't cut off mid-sentence.
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 3_000L)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2_500L)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2_500L)
        if (lang != null) {
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)
        }
        armWatchdog(INITIAL_LISTEN_TIMEOUT_MS)
        try {
            r.startListening(intent)
        } catch (t: Throwable) {
            Log.w(TAG, "startListening failed for lang=$lang", t)
            lastErrorCode = SpeechRecognizer.ERROR_CLIENT
            deliver(null)
        }
    }

    /** Human-readable explanation for non-silence recognizer failures, or null when the user simply didn't speak. */
    fun lastErrorMessage(spanish: Boolean): String? = when (lastErrorCode) {
        ERROR_UNAVAILABLE -> if (spanish) {
            "Este celular no tiene reconocimiento de voz de Google/Android disponible."
        } else {
            "Speech recognition is not available on this phone."
        }
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> if (spanish) {
            "Sin conexión para reconocer tu voz en español."
        } else {
            "No internet connection for speech recognition."
        }
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> if (spanish) {
            "Falta permiso de micrófono para escuchar tu voz."
        } else {
            "Microphone permission is required for voice recognition."
        }
        SpeechRecognizer.ERROR_AUDIO, SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> if (spanish) {
            "El micrófono estuvo ocupado. Intenta hablar de nuevo."
        } else {
            "The microphone was busy. Please try speaking again."
        }
        else -> null
    }

    fun cancel() {
        generation++
        timeout?.let { main.removeCallbacks(it) }
        timeout = null
        pendingRetry?.let { main.removeCallbacks(it) }
        pendingRetry = null
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    companion object {
        private const val TAG = "JarvisASR"
        private const val ERROR_UNAVAILABLE = -1
        private const val INITIAL_LISTEN_TIMEOUT_MS = 12_000L
        private const val ACTIVE_SPEECH_TIMEOUT_MS = 15_000L
        private const val POST_SPEECH_TIMEOUT_MS = 6_000L
        private val LOCALE_ERRORS = setOf(
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
            SpeechRecognizer.ERROR_CLIENT,
        )

        internal fun languageCandidates(language: String?): List<String?> = when {
            language.isNullOrBlank() -> listOf(null)
            language.lowercase().startsWith("es") -> listOf(language, "es-419", "es-ES", null).distinct()
            else -> listOf(language, null).distinct()
        }
    }
}
