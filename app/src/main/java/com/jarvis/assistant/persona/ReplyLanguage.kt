package com.jarvis.assistant.persona

import java.util.Locale

/**
 * The language Jarvis answers in. Its voices speak English, so answers are always English: in Hindi mode only the
 * listening changes (Google's Hindi recognizer), never the reply. Models are told so explicitly, because a request,
 * a remembered note or the screen (Hindi video titles, say) containing Hindi otherwise makes them switch.
 */
object ReplyLanguage {

    /** One line for the model, given with every request. [speechLanguage] is "en" or "hi" (see Settings). */
    fun instruction(speechLanguage: String): String =
        if (speechLanguage == "es") {
            "Understand the user's Spanish request and respond in natural Spanish (es-CL)."
        } else if (speechLanguage == "hi") {
            "The user may speak Hindi or Hinglish. Understand it, but always answer in English, in Latin letters, " +
                "because your voice speaks English only."
        } else {
            "Always answer in English, even when the request, the screen or earlier messages contain Hindi or another language."
        }

    /**
     * The language Google's recognizer listens for. English is asked for by name: left unset, the recognizer uses the
     * phone's language, so a phone set to Hindi heard English commands as Hindi.
     */
    fun recognizerTag(speechLanguage: String, phone: Locale = Locale.getDefault()): String = when {
        speechLanguage == "es" -> spanishTag(phone)
        speechLanguage == "hi" -> "hi-IN"
        else -> englishTag(phone)
    }

    /** Use the phone's Spanish locale, or Chilean Spanish as the fallback. */
    fun spanishTag(phone: Locale = Locale.getDefault()): String =
        if (phone.language == "es" && phone.country.isNotEmpty()) "es-${phone.country}" else "es-CL"

    fun systemVoiceTag(speechLanguage: String, phone: Locale = Locale.getDefault()): String =
        if (speechLanguage == "es") spanishTag(phone) else englishTag(phone)

    /** English for the phone's region where that is a common variant (India, UK...), otherwise US English. */
    fun englishTag(phone: Locale = Locale.getDefault()): String = when {
        phone.language == "en" && phone.country.isNotEmpty() -> "en-${phone.country}"
        phone.country == "IN" -> "en-IN"
        else -> "en-US"
    }
}
