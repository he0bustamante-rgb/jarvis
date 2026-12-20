package com.jarvis.assistant.router

/**
 * Tells a request with several actions ("abre YouTube, busca un curso y abre el primer video") from a
 * single command. Such requests go to phone control as a whole, so every step is done in order, instead of the fast
 * path running only the first one.
 */
object MultiStep {
    /** A comma between words; not one inside a number such as 1,000. */
    private val COMMA = Regex(""",(?!\d)""")
    private val CONNECTORS = Regex(
        """\s+(?:(?:and then|and also|after that|uske baad|y luego|y despues|y tambien|despues|luego|entonces|and|then|also|aur|phir|fir|y)\s+)+""",
    )

    /** Verbs that start an English or Spanish step. */
    private val VERBS = setOf(
        "open", "launch", "start", "close", "exit", "search", "find", "look", "google", "play", "watch", "pause", "stop",
        "skip", "tap", "click", "press", "select", "choose", "type", "enter", "send", "text", "message", "call", "dial",
        "set", "turn", "switch", "enable", "disable", "increase", "decrease", "raise", "lower", "reduce", "mute",
        "unmute", "go", "scroll", "swipe", "take", "show", "read", "check", "subscribe", "like", "share", "download",
        "install", "add", "remove", "delete", "copy", "paste", "reply", "navigate", "put", "make", "create", "write",
        "record", "lock", "unlock", "save", "book", "order", "move", "change", "pick",
        "abre", "abrir", "inicia", "iniciar", "cierra", "cerrar", "busca", "buscar", "encuentra", "pon", "poner",
        "reproduce", "reproducir", "pausa", "pausar", "deten", "para", "salta", "toca", "presiona", "pulsa",
        "selecciona", "elige", "escribe", "envia", "enviar", "manda", "mandar", "llama", "llamar", "marca",
        "activa", "activar", "desactiva", "desactivar", "prende", "enciende", "apaga", "sube", "baja", "silencia",
        "ve", "desliza", "toma", "saca", "muestra", "lee", "revisa", "comparte", "descarga", "instala",
        "agrega", "quita", "elimina", "borra", "copia", "pega", "responde", "crea", "bloquea", "guarda", "cambia",
    )

    /** Verbs that end a Hinglish step ("youtube kholo", "ccna course search karo"). */
    private val HI_VERBS = setOf(
        "kholo", "karo", "chalao", "bajao", "lagao", "dhundo", "dhoondo", "khojo", "bhejo", "dabao", "badhao", "ghatao",
        "band", "dikhao", "likho", "suno", "rakho", "hatao",
    )
    private val HI_ENDINGS = listOf("kar do", "khol do", "chala do", "laga do", "bhej do", "dikha do", "badha do", "kam karo")

    /** The steps in what the user said, or a single step when it is one command. A comma separates steps like "and". */
    fun steps(raw: String): List<String> {
        val cleaned = Lexicon.clean(raw.replace(COMMA, " and ")).removePrefix("and ")
        val parts = cleaned.split(CONNECTORS).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return listOf(cleaned)
        // "turn on wifi and bluetooth", "busca tom y jerry": a part with no verb belongs to the one before.
        val steps = mutableListOf<String>()
        for (part in parts) {
            if (steps.isEmpty() || isAction(part)) steps += part else steps[steps.lastIndex] = steps.last() + " and " + part
        }
        return steps
    }

    fun count(raw: String): Int = steps(raw).size

    private fun isAction(part: String): Boolean {
        val words = part.split(' ')
        return words.first() in VERBS || words.last() in HI_VERBS || HI_ENDINGS.any { part.endsWith(it) }
    }
}
