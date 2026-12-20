package com.jarvis.assistant.router

/**
 * Decides whether a request is only a question or small talk (answered by the chat model, which streams its reply) or
 * something to do on the phone. Phone control is the default, and only a plain question that mentions nothing on the
 * phone goes to chat.
 */
object TaskRouting {
    private val OPENERS = setOf(
        "what", "whats", "who", "whos", "why", "how", "when", "where", "which", "whose", "is", "are", "was", "were",
        "do", "does", "did", "can", "could", "should", "would", "will", "tell", "explain", "define", "describe",
        "calculate", "translate", "summarize", "summarise", "write", "hello", "hi", "thanks", "thank", "good",
        "kya", "kaun", "kyun", "kyon", "kaise", "kab", "kahan", "kitna", "kitne", "kitni", "batao", "samjhao",
        "que", "quien", "quienes", "por", "como", "cuando", "donde", "cual", "cuales", "cuanto", "cuantos", "cuanta",
        "cuantas", "es", "son", "era", "fue", "dime", "cuentame", "explica", "explicame", "define", "describe",
        "calcula", "traduce", "resume", "escribe", "redacta", "hola", "buenos", "buenas", "gracias", "sabes",
    )

    /** Words that point at something on the phone: such a request needs phone control even when phrased as a question. */
    private val PHONE_WORDS = setOf(
        "screen", "notification", "notifications", "message", "messages", "whatsapp", "telegram", "instagram", "facebook",
        "app", "apps", "settings", "setting", "youtube", "call", "calls", "contact", "contacts", "email", "emails", "mail",
        "gmail", "inbox", "photo", "photos", "picture", "pictures", "gallery", "camera", "alarm", "reminder", "calendar",
        "wifi", "bluetooth", "open", "play", "send", "text", "chat", "chats", "spotify", "maps", "chrome", "video",
        "videos", "song", "songs", "music", "download", "downloads", "install", "tap", "click", "scroll", "type",
        "phone", "volume", "brightness", "flashlight", "torch", "battery", "storage",
        // Current information is looked up on the phone (a search), not guessed by the chat model.
        "weather", "news", "score", "traffic", "price", "stock",
        // Spanish equivalents
        "pantalla", "notificacion", "notificaciones", "mensaje", "mensajes", "aplicacion", "aplicaciones",
        "configuracion", "ajustes", "llamada", "llamadas", "contacto", "contactos", "correo", "correos",
        "foto", "fotos", "galeria", "camara", "alarma", "recordatorio", "calendario", "abre", "abrir",
        "reproduce", "reproducir", "pon", "poner", "envia", "enviar", "manda", "mandar", "cancion", "canciones",
        "musica", "descarga", "descargar", "instala", "instalar", "toca", "presiona", "desliza", "celular",
        "telefono", "volumen", "brillo", "linterna", "bateria", "almacenamiento", "clima", "noticias",
        "resultado", "trafico", "precio", "dolar", "uf",
    )

    /** "messaged", "called", "playing": a phone word in any of its common forms. */
    private fun mentionsPhone(w: String) = w in PHONE_WORDS ||
        listOf("s", "d", "ed", "ing", "er").any { end -> w.endsWith(end) && w.dropLast(end.length) in PHONE_WORDS }

    /** True when [text] is a question or chat that needs nothing done on the phone. */
    fun isConversation(text: String): Boolean {
        val words = Lexicon.clean(text).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        if (words.any(::mentionsPhone)) return false
        return words.first() in OPENERS
    }
}
