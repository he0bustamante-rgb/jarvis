package com.jarvis.assistant.memory

import com.jarvis.assistant.persona.ReplyLanguage

/**
 * Keeps secrets out of Jarvis's memory. Passwords, one-time codes, card and ID numbers are never saved, even if the
 * user says "remember". Pure logic.
 */
object SensitiveFilter {
    private val WORDS = Regex(
        """\b(password|passcode|pass word|pin|otp|one time (?:password|code)|cvv|cvc|card number|credit card|debit card|aadhaar|aadhar|""" +
            """pan card|ssn|social security|bank account|account number|ifsc|upi pin|secret key|private key|api key|access token|login code|recovery code|""" +
            """contrase[nñ]a|clave(?: secreta| bancaria| de acceso)?|n[uú]mero de tarjeta|tarjeta de cr[eé]dito|tarjeta de d[eé]bito|""" +
            """cuenta bancaria|n[uú]mero de cuenta|c[oó]digo de verificaci[oó]n|c[oó]digo de acceso|c[oó]digo de recuperaci[oó]n|rut)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val LONG_NUMBER = Regex("""(?:\d[ -]?){12,}""")

    fun isSensitive(text: String): Boolean = WORDS.containsMatchIn(text) || LONG_NUMBER.containsMatchIn(text)

    const val REFUSAL = "I won't store that, because it looks like a password or a private number."
    const val REFUSAL_ES = "No voy a guardar eso, porque parece una contraseña o un dato privado."

    fun refusal(speechLanguage: String = "en"): String =
        if (ReplyLanguage.isSpanish(speechLanguage)) REFUSAL_ES else REFUSAL
}
