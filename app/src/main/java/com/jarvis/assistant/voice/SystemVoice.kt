package com.jarvis.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Android's built-in text-to-speech. Completion callbacks run on the main thread. */
class SystemVoice(context: Context) : VoiceEngine {
    private val main = Handler(Looper.getMainLooper())
    private val pending = ConcurrentHashMap<String, () -> Unit>()
    private val watchdogs = ConcurrentHashMap<String, Runnable>()
    private var initDone = false
    private var ready = false
    private var generation = 0
    var playbackFailed = false
        private set
    private val queued = mutableListOf<Pair<String, () -> Unit>>()

    /** The language to speak in. Left unset, Android uses its default voice, which on a phone set to Hindi is a Hindi voice. */
    @Volatile var locale: Locale? = null
    private var appliedLocale: Locale? = null

    private val initTimeout = Runnable {
        if (!initDone) {
            Log.w(TAG, "TextToSpeech init timed out after ${INIT_TIMEOUT_MS}ms")
            initDone = true
            ready = false
            flushQueued(failed = true)
        }
    }

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        main.post {
            main.removeCallbacks(initTimeout)
            initDone = true
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                runCatching {
                    tts.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    )
                }
            }
            flushQueued(failed = !ready)
        }
    }

    init {
        main.postDelayed(initTimeout, INIT_TIMEOUT_MS)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) = finish(utteranceId)
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = finish(utteranceId, failed = true)
            override fun onError(utteranceId: String?, errorCode: Int) = finish(utteranceId, failed = true)
        })
    }

    private fun flushQueued(failed: Boolean) {
        val items = queued.toList()
        queued.clear()
        items.forEach { (t, cb) ->
            if (!failed && ready) speak(t, cb) else { playbackFailed = true; cb() }
        }
    }

    private fun finish(id: String?, failed: Boolean = false) {
        if (id == null) return
        watchdogs.remove(id)?.let { main.removeCallbacks(it) }
        val cb = pending.remove(id) ?: return
        main.post { playbackFailed = failed; cb() }
    }

    override fun speak(text: String, onDone: () -> Unit) {
        val ticket = generation
        main.post {
            if (generation != ticket) return@post
            playbackFailed = false
            if (!initDone) { queued += text to onDone; return@post }
            if (!ready) { playbackFailed = true; onDone(); return@post }
            locale?.takeIf { it != appliedLocale }?.let { wanted ->
                appliedLocale = wanted
                pickAvailableLocale(wanted)?.let { tts.language = it }
            }
            val id = UUID.randomUUID().toString()
            pending[id] = onDone
            val guard = Runnable {
                if (pending.containsKey(id)) {
                    Log.w(TAG, "TTS utterance $id timed out; releasing callback")
                    finish(id, failed = true)
                }
            }
            watchdogs[id] = guard
            main.postDelayed(guard, utteranceTimeoutMs(text))
            if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.ERROR) finish(id, failed = true)
        }
    }

    /** Stops speaking. Callbacks for the interrupted speech are dropped. */
    fun stop() {
        generation++
        watchdogs.values.forEach { main.removeCallbacks(it) }
        watchdogs.clear()
        pending.clear()
        queued.clear()
        tts.stop()
    }

    private fun pickAvailableLocale(wanted: Locale): Locale? {
        val candidates = if (wanted.language == "es") {
            listOf(wanted, Locale("es", "CL"), Locale("es", "419"), Locale("es", "US"), Locale("es", "ES"), Locale("es"))
        } else {
            listOf(wanted)
        }
        return candidates.distinct().firstOrNull { tts.isLanguageAvailable(it) >= TextToSpeech.LANG_AVAILABLE }
    }

    override fun shutdown() {
        main.removeCallbacks(initTimeout)
        stop()
        tts.shutdown()
    }

    companion object {
        private const val TAG = "JarvisTTS"
        private const val INIT_TIMEOUT_MS = 3_500L
        private fun utteranceTimeoutMs(text: String): Long = maxOf(4_500L, text.length * 140L + 3_500L)
    }
}
