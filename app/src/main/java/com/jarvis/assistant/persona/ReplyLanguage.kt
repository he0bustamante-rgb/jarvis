package com.jarvis.assistant.persona

import java.util.Locale

/**
 * The language Jarvis listens and answers in.
 *
 * In Spanish mode ("es"), Jarvis listens with Android's Spanish recognizer (defaulting to es-CL),
 * asks models to reply in natural Chilean Spanish, and speaks using a Spanish-capable cloud voice
 * or Android's Spanish system voice (skipping English-only Kokoro).
 * In Hindi mode ("hi"), only listening changes to Google's Hindi recognizer while replies stay English.
 */
object ReplyLanguage {

    fun isSpanish(speechLanguage: String): Boolean = speechLanguage == "es"

    /** One line for the model, given with every request. [speechLanguage] is "es", "en" or "hi". */
    fun instruction(speechLanguage: String): String = when (speechLanguage) {
        "es" -> "Understand the user's request and always answer in natural, clear Chilean Spanish (es-CL), " +
            "concise and suitable for spoken audio, without forced slang."
        "hi" -> "The user may speak Hindi or Hinglish. Understand it, but always answer in English, in Latin letters, " +
            "because your voice speaks English only."
        else -> "Always answer in English, even when the request, the screen or earlier messages contain Hindi or another language."
    }

    /**
     * The language Google's recognizer listens for. Asking by name avoids mismatches when the phone's
     * system language differs from Jarvis's selected speech language.
     */
    fun recognizerTag(speechLanguage: String, phone: Locale = Locale.getDefault()): String = when (speechLanguage) {
        "es" -> spanishTag(phone)
        "hi" -> "hi-IN"
        else -> englishTag(phone)
    }

    /** Use the phone's Spanish locale when regional, otherwise Chilean Spanish (es-CL). */
    fun spanishTag(phone: Locale = Locale.getDefault()): String =
        if (phone.language == "es" && phone.country.isNotEmpty()) "es-${phone.country}" else "es-CL"

    /** BCP-47 tag for Android's built-in TTS voice. */
    fun systemVoiceTag(speechLanguage: String, phone: Locale = Locale.getDefault()): String =
        if (speechLanguage == "es") spanishTag(phone) else englishTag(phone)

    /** English for the phone's region where that is a common variant (India, UK...), otherwise US English. */
    fun englishTag(phone: Locale = Locale.getDefault()): String = when {
        phone.language == "en" && phone.country.isNotEmpty() -> "en-${phone.country}"
        phone.country == "IN" -> "en-IN"
        else -> "en-US"
    }
}
