package com.jarvis.assistant.router

import com.jarvis.assistant.ai.AiMode

/**
 * The fast path: recognises simple phone commands in Spanish, English, Hinglish and Devanagari Hindi so they run in
 * milliseconds without a language model. Anything it does not recognise returns null and goes to the model as before.
 */
object FastCommandRouter {
    private const val MAX_WORDS = 12

    private val MODE = Regex(
        """^(?:go |switch to |switch |use |set |turn on |cambia a |cambiar a |pon |poner |usa |usar |activa |activar |pasa a )?(?:modo )?(offline|online|auto|automatic|sin conexion|en linea|automatico)(?: mode)?(?: on| karo| kar do| kar de| chalu karo)?$""",
    )
    private val LANG_VERBS = setOf(
        "speak", "listen", "talk", "understand", "reply", "bolo", "suno", "samjho",
        "habla", "hablar", "escucha", "escuchar", "responde", "responder", "cambia", "cambiar", "pon", "poner", "usa", "usar",
    )
    private val LANG = Regex(
        """^(?:please )?(?:(?:speak|listen|talk|understand|reply|bolo|suno|samjho|habla|hablar|escucha|escuchar|responde|responder|cambia|cambiar|pon|poner|usa|usar)(?: to me| conmigo)?(?: in| me| mein| en| a)? )?(?:modo )?(hindi|hinglish|english|ingles|espanol|castellano)(?: mode)?(?: me| mein| on| karo| kar do| suno| samjho| bolo)*$""",
    )

    private val BACK = Regex(
        """^(?:go |press |navigate |take me )?back(?: button| karo| kar do| jao| chalo| ja)?$|^(?:peeche|piche|wapas|vapas)(?: jao| ja| chalo| karo| kar do)?$|^(?:ir |volver |ve |presiona |toca )?(?:el boton )?(?:atras|volver|volver atras|retroceder|regresar)$""",
    )
    private val HOME = Regex(
        """^(?:go |press |take me |navigate |show )?(?:to )?(?:the )?home(?: screen| button| page)?(?: par| pe)?(?: jao| ja| chalo| karo| kar do| dikhao)?$|^(?:ir |ve |volver |mostrar |muestra )?(?:a |al |a la )?(?:inicio|pantalla de inicio|pantalla principal|escritorio)$""",
    )
    private val RECENTS = Regex(
        """^(?:open |show |go to )?(?:the )?(?:recent apps?|recents?|app switcher)(?: kholo| dikhao| karo)?$|^(?:abre |abrir |muestra |mostrar |ver )?(?:las )?(?:aplicaciones recientes|apps recientes|recientes)$""",
    )
    private val NOTIFICATIONS = Regex(
        """^(?:open |show |pull down |check )?(?:the )?(?:my )?notifications?(?: panel| shade| bar| drawer)?(?: kholo| dikhao| dikha do| karo)?$|^(?:abre |abrir |muestra |mostrar |ver |baja |bajar |revisa |revisar )?(?:el panel de |la barra de )?(?:las |mis )?notificaciones$""",
    )
    private val QUICK_SETTINGS = Regex(
        """^(?:open |show |pull down )?(?:the )?quick settings?(?: panel)?(?: kholo| dikhao)?$|^(?:abre |abrir |muestra |mostrar |baja )?(?:los |la |el )?(?:ajustes rapidos|configuracion rapida|panel rapido)$""",
    )
    private val SCREENSHOT = Regex(
        """^(?:take |capture |grab )?(?:a )?(?:screenshot|screen shot|screen capture)(?: lo| le| karo| kar do| lena)?$|^(?:toma |tomar |saca |sacar |haz |hacer )?(?:una |un )?(?:captura de pantalla|captura|pantallazo)$""",
    )
    private val LOCK = Regex(
        """^lock(?: the)?(?: phone| screen| device| mobile)?(?: karo| kar do)?$|^(?:phone|screen) lock(?: karo| kar do)?$|^(?:bloquea|bloquear)(?: el| la)?(?: celular| telefono| pantalla| equipo| dispositivo)?$""",
    )

    private val SCROLL_OK = setOf(
        "scroll", "swipe", "down", "up", "left", "right", "neeche", "niche", "upar", "oopar", "karo", "kar", "do",
        "the", "page", "screen", "a", "little", "bit", "thoda", "aur", "more", "ko",
        "desliza", "deslizar", "baja", "bajar", "sube", "subir", "abajo", "arriba", "izquierda", "derecha",
        "hacia", "para", "la", "el", "pantalla", "pagina", "un", "poco", "mas",
    )

    private val VOLUME_WORDS = setOf("volume", "awaaz", "sound", "aawaz", "awaz", "volumen", "sonido", "audio")
    private val UP_WORDS = setOf(
        "up", "increase", "raise", "louder", "higher", "badhao", "badha", "zyada", "jyada", "full", "max", "maximum",
        "sube", "subir", "subele", "aumenta", "aumentar", "mas", "alto", "fuerte", "maximo",
    )
    private val DOWN_WORDS = setOf(
        "down", "decrease", "lower", "reduce", "quieter", "softer", "kam", "ghatao", "ghata", "low", "min", "minimum",
        "baja", "bajar", "bajale", "disminuye", "disminuir", "reducir", "menos", "bajo", "despacio", "suave", "minimo",
    )

    private val TORCH_WORDS = setOf("flashlight", "torch", "flash", "tourch", "tarch", "flashlite", "linterna")
    private val ON_WORDS = setOf(
        "on", "enable", "jalao", "jala", "chalu", "start", "shuru", "laga", "lagao", "activate",
        "prende", "prender", "enciende", "encender", "activa", "activar", "pon", "poner",
    )
    private val OFF_WORDS = setOf(
        "off", "disable", "band", "bujhao", "bujha", "stop", "shut", "deactivate",
        "apaga", "apagar", "desactiva", "desactivar", "quita", "quitar",
    )

    private val MUSIC_WORDS = setOf("music", "song", "songs", "gaana", "gana", "gaane", "audio", "track", "tune", "musica", "cancion", "canciones", "pista", "reproduccion")
    private val MEDIA_FILLER = setOf("the", "some", "my", "karo", "kar", "do", "de", "ek", "ko", "la", "el", "mi", "un", "una")
    private val PLAY_WORDS = setOf("play", "resume", "start", "bajao", "baja", "chalao", "chala", "laga", "lagao", "shuru", "pon", "poner", "reproduce", "reproducir", "reanuda", "reanudar", "continua", "continuar", "sigue")
    private val PAUSE_WORDS = setOf("pause", "stop", "roko", "ruko", "band", "rok", "pausa", "pausar", "deten", "detener", "para", "parar")
    private val NEXT_WORDS = setOf("next", "skip", "agla", "agle", "aage", "siguiente", "salta", "saltar", "proxima", "cambia", "adelanta")
    private val PREV_WORDS = setOf("previous", "prev", "pichla", "pichle", "pichhla", "last", "anterior", "previa")

    private val TIME = Regex(
        """^(?:what(?: s|s| is)? the time(?: now| right now)?|what time is it(?: now| right now)?|tell me the time|current time|time kya hai|time kya hua hai|time kitna hua hai|kitne baje hain?|time batao|time bata do|que hora es|que hora son|dime la hora|me dices la hora|cual es la hora|hora actual)$""",
    )
    private val DATE = Regex(
        """^(?:what(?: s|s| is)? (?:the )?(?:date|day)(?: today| is it)?|what day is it(?: today)?|today s date|todays date|aaj (?:ki )?date(?: kya hai)?|aaj kya date hai|aaj kaun sa din hai|aaj konsa din hai|date kya hai|which day is it|que dia es(?: hoy)?|que fecha es(?: hoy)?|cual es la fecha(?: de hoy)?|fecha de hoy|dime la fecha)$""",
    )
    private val BATTERY = Regex(
        """^(?:what(?: s|s| is)? (?:the )?battery(?: level| percentage| percent)?|how much battery(?: is left| do i have| left)?|battery (?:level|percentage|percent|status)|battery kitni (?:hai|hain|bachi hai)|battery kitna hai|battery kitne percent hai|cuanta bateria (?:tengo|queda|le queda|hay)|cual es (?:el nivel de |el porcentaje de |la )?bateria|nivel de bateria|porcentaje de bateria|como esta la bateria|cuanto tiene de bateria)$""",
    )

    private val DURATION = Regex("""(\d+)\s*(seconds?|secs?|segundos?|segs?|minutes?|mins?|minat|minutos?|hours?|hrs?|horas?|ghanta|ghante|ghantey)""")
    private val CLOCK = Regex("""\b(\d{1,2})(?::(\d{2}))?\s*(am|pm|baje|bje)?(?=\s|$)""")
    private val DIAL_A = Regex("""^(?:call|dial|phone|llama al|llamar al|llama a|llamar a|marca|marcar)\s+(\+?[\d\s]{6,18})(?: karo| kar do)?$""")
    private val DIAL_B = Regex("""^(\+?[\d\s]{6,18}) ko (?:call|phone|dial)(?: karo| kar do)?$""")

    private val CALL_A = Regex("""^(?:make a call to|place a call to|give a call to|call|phone|ring|dial|llama a|llamar a|llamale a|haz una llamada a|marca a|marcar a) (.+)$""")
    private val CALL_B = Regex("""^(.+?) ko (?:call|phone|dial)(?: karo| kar do| lagao| laga do| kijiye| kar de)?$|^(.+?) ko (?:phone|call) (?:lagao|laga do|karo|kar do)$""")
    private val NOT_A_NAME = setOf(
        "me", "him", "her", "them", "us", "back", "again", "it", "someone", "somebody", "anyone", "a", "the", "number", "now", "later",
        "mi", "el", "ella", "ellos", "alguien", "nadie", "un", "una", "numero", "ahora", "despues", "luego",
    )

    private val PAGES = linkedMapOf(
        "wifi" to "wifi", "wi fi" to "wifi", "bluetooth" to "bluetooth", "battery" to "battery", "bateria" to "battery",
        "display" to "display", "pantalla" to "display", "brightness" to "display", "brillo" to "display",
        "sound" to "sound", "sonido" to "sound", "location" to "location", "ubicacion" to "location", "gps" to "location",
        "airplane" to "airplane", "flight" to "airplane", "modo avion" to "airplane", "avion" to "airplane",
        "hotspot" to "hotspot", "zona wifi" to "hotspot", "compartir internet" to "hotspot",
        "mobile data" to "data", "datos moviles" to "data", "data" to "data", "datos" to "data",
        "apps" to "apps", "aplicaciones" to "apps", "storage" to "storage", "almacenamiento" to "storage",
        "accessibility" to "accessibility", "accesibilidad" to "accessibility",
        "developer" to "developer", "desarrollador" to "developer",
        "notification" to "notification", "notificaciones" to "notification",
        "date" to "date", "fecha" to "date", "language" to "language", "idioma" to "language",
    )
    private val TOGGLE_PAGES = setOf("wifi", "bluetooth", "airplane", "hotspot", "data", "location")
    private val TOGGLE_OK = setOf(
        "turn", "switch", "on", "off", "enable", "disable", "the", "wifi", "wi", "fi", "bluetooth", "airplane", "flight",
        "mode", "hotspot", "mobile", "data", "location", "gps", "karo", "kar", "do", "chalu", "band", "shuru", "kholo",
        "activa", "activar", "desactiva", "desactivar", "prende", "prender", "enciende", "encender", "apaga", "apagar",
        "pon", "poner", "quita", "quitar", "el", "la", "los", "modo", "avion", "datos", "moviles", "ubicacion", "zona",
        "compartir", "internet",
    )

    private val RUNTIME_DOWNLOAD = Regex(
        """^(?:download|install|get|set up|setup) (?:the )?(?:offline|local|on device|ondevice) (?:model|ai|brain)$|^(?:descarga|descargar|instala|instalar) (?:el )?modelo (?:local|sin conexion|del celular|del telefono)$""",
    )
    private val RUNTIME_STATUS = Regex(
        """^(?:is )?(?:the )?(?:offline|local|on device|ondevice) (?:model|ai|brain) (?:status|running|ready|working)$|^(?:offline|local|on device|ondevice) (?:model|ai|brain) status$|^(?:estado del |como esta el |esta listo el )?modelo (?:local|sin conexion|del celular)(?: estado| listo)?$""",
    )

    private val CAMERA = Regex("""^(?:open |launch |start |abre |abrir |inicia |iniciar )?(?:the |la )?(?:camera|camara)(?: app)?(?: kholo| open karo| chalao| chalu karo)?$""")

    private val YT_A = Regex("""^(?:open |launch |start |abre |abrir )?youtube(?: app)? (?:and |then |aur |y |y luego )?(?:play|watch|chalao|bajao|pon|reproduce|busca) (.+)$""")
    private val YT_B = Regex("""^(?:play|watch|pon|poner|reproduce|reproducir) (.+?) (?:on|in|from|en) youtube$""")
    private val YT_C = Regex("""^youtube (?:par|pe|me|mein) (.+?) (?:chalao|bajao|play karo|laga do|chala do|baja do|lagao|dikhao)$|^en youtube (?:pon|reproduce|busca) (.+)$""")
    private val YT_D = Regex("""^(.+?) youtube (?:par|pe|me|mein) (?:chalao|bajao|play karo|laga do|chala do|baja do|lagao)$|^(.+?) (?:chalao|bajao) youtube (?:par|pe|me|mein)$""")

    private val SEARCH_PREFIX_SITE = Regex("""^(?:en )?(youtube|google) (?:par|pe|me|mein|on|in|busca|buscar)?\s*(?:search |busca |buscar )?(.+?)(?: search karo| search kar do| dhundo| dhoondo)?$""")
    private val SEARCH_A = Regex("""^(?:search|google|look up|dhundo|dhoondo|khojo|busca|buscar|buscame|googlea|googlear)(?: for)? (.+)$""")
    private val SEARCH_B = Regex("""^(.+?) (?:search karo|search kar do|search kar|dhundo|dhoondo|khojo|google karo|google kar do)$""")
    private val SEARCH_SITE = Regex("""^(.+?) (?:on|in|en|par|pe|me|mein) (google|youtube)(?: search)?$""")
    private val IN_APP_WORDS = setOf("spotify", "amazon", "flipkart", "zomato", "swiggy", "instagram", "whatsapp", "telegram", "facebook", "twitter", "netflix", "hotstar", "gmail", "maps", "paytm", "phonepe", "uber", "ola", "mercadolibre")

    private val TYPE_RAW = Regex("""^\W*(?:(?:hey|ok|okay|oye|hola)\s+jarvis\W*)?(?:(?:please|por\s+favor)\s+)?(?:type|escribe|escribir|dicta|teclea)\s+(.+?)[\s.]*$""", RegexOption.IGNORE_CASE)
    private val TAP_A = Regex("""^(?:tap|click|press|touch|select|dabao|dabana|toca|tocar|presiona|presionar|pulsa|pulsar|aprieta|apretar|selecciona|seleccionar)(?: on| en)?(?: the| el| la)? (.{1,30}?)(?: button| option| icon| tab| boton| opcion| icono| pestana)?$""")
    private val TAP_B = Regex("""^(.{1,30}?) (?:dabao|dabana|dabaiye|click karo|tap karo|press karo)$""")
    private val TAP_GENERIC = setOf("it", "this", "that", "screen", "anywhere", "here", "there", "something", "eso", "esto", "aqui", "aca", "ahi", "alla", "pantalla", "algo")

    private val OPEN_A = Regex("""^(?:open|launch|start|run|go to|switch to|kholo|abre|abrir|inicia|iniciar|ejecuta|ir a|entra a|entrar a)(?: karo| up)?(?: the| la| el)? (.+?)(?: app| application| aplicacion| ko)?$""")
    private val OPEN_B = Regex("""^(.+?)(?: app| application)? (?:kholo|khol do|khol de|kholna|khol dena|chalao|chala do|chalu karo|chalu kar do|open karo|open kar do|launch karo|start karo|dikhao|dikha do)$""")
    private val ON_SCREEN = setOf(
        "first", "second", "third", "fourth", "fifth", "last", "next", "previous", "top",
        "video", "videos", "result", "results", "link", "links", "song", "post", "message", "chat", "email", "article", "pehla", "pehli",
        "primer", "primero", "primera", "segundo", "segunda", "tercer", "tercero", "ultimo", "ultima", "siguiente", "anterior",
        "resultado", "resultados", "enlace", "cancion", "publicacion", "mensaje", "correo", "articulo",
    )
    private val OPEN_BLOCKED = setOf("it", "this", "that", "something", "anything", "a", "an", "one", "up", "eso", "esto", "algo", "nada", "uno", "una")

    /** Returns the command if [raw] is a complete simple command, otherwise null. */
    fun parse(raw: String): FastCommand? {
        val t = Lexicon.clean(raw)
        if (t.isEmpty()) return null
        GuideTopic.parse(t)?.let { return it }
        val words = t.split(' ')
        if (words.size > MAX_WORDS) return null
        // Several actions in one request go to phone control as a whole. "Open YouTube and play X" is the one two-step
        // request done directly.
        when (MultiStep.count(raw)) {
            1 -> Unit
            2 -> return playYouTube(t)
            else -> return null
        }
        return mode(t) ?: language(t, words) ?: runtime(t)
            ?: press(t) ?: screenshotOrLock(t) ?: scroll(words)
            ?: volume(t, words) ?: flashlight(words) ?: media(words)
            ?: query(t) ?: timerOrAlarm(t, words) ?: dial(t) ?: callContact(t)
            ?: settingsPage(t, words) ?: camera(t)
            ?: playYouTube(t)
            ?: open(t)
            ?: search(t)
            ?: typeText(raw) ?: tap(t)
    }

    private fun mode(t: String): FastCommand? {
        val m = MODE.matchEntire(t) ?: return null
        val explicit = "mode" in t || "modo" in t || t.startsWith("go ") || t.startsWith("switch") || t.startsWith("use ") ||
            t.startsWith("set ") || t.startsWith("cambia") || t.startsWith("pon ") || t.startsWith("activa") ||
            "karo" in t || "kar do" in t
        if (!explicit) return null
        val parsed = when (m.groupValues[1]) {
            "sin conexion", "offline" -> AiMode.OFFLINE
            "en linea", "online" -> AiMode.ONLINE
            else -> AiMode.AUTO
        }
        return FastCommand.SetMode(parsed)
    }

    private fun runtime(t: String): FastCommand? = when {
        RUNTIME_DOWNLOAD.matches(t) -> FastCommand.RuntimeControl(RuntimeAction.DOWNLOAD)
        RUNTIME_STATUS.matches(t) -> FastCommand.RuntimeControl(RuntimeAction.STATUS)
        else -> null
    }

    private fun language(t: String, words: List<String>): FastCommand? {
        val m = LANG.matchEntire(t) ?: return null
        if (words.size == 1) return null
        // Only an explicit request switches: "hindi mode", "speak in english", "habla en español".
        val explicit = "mode" in words || "modo" in words || words.first() in LANG_VERBS || words.drop(1).any { it in LANG_VERBS || it == "karo" }
        if (!explicit) return null
        val code = when (m.groupValues[1]) {
            "english", "ingles" -> "en"
            "espanol", "castellano" -> "es"
            else -> "hi"
        }
        return FastCommand.SetLanguage(code)
    }

    private fun press(t: String): FastCommand? = when {
        BACK.matches(t) -> FastCommand.Press("back")
        HOME.matches(t) -> FastCommand.Press("home")
        RECENTS.matches(t) -> FastCommand.Press("recents")
        NOTIFICATIONS.matches(t) -> FastCommand.Press("notifications")
        QUICK_SETTINGS.matches(t) -> FastCommand.Press("quick_settings")
        else -> null
    }

    private fun screenshotOrLock(t: String): FastCommand? = when {
        SCREENSHOT.matches(t) -> FastCommand.Screenshot
        LOCK.matches(t) -> FastCommand.LockScreen
        else -> null
    }

    private fun scroll(words: List<String>): FastCommand? {
        if (words.size > 6) return null
        val explicitScroll = "scroll" in words || "swipe" in words || "desliza" in words || "deslizar" in words ||
            (("baja" in words || "bajar" in words || "sube" in words || "subir" in words) && ("pantalla" in words || "pagina" in words))
        if (!explicitScroll) return null
        if (words.any { it !in SCROLL_OK }) return null
        val dir = when {
            "up" in words || "upar" in words || "oopar" in words || "arriba" in words || "sube" in words || "subir" in words -> "up"
            "left" in words || "izquierda" in words -> "left"
            "right" in words || "derecha" in words -> "right"
            else -> "down"
        }
        return FastCommand.Scroll(dir)
    }

    private fun volume(t: String, words: List<String>): FastCommand? {
        when (t) {
            "mute", "mute karo", "mute kar do", "silent", "silent karo", "silent kar do", "mute phone", "mute the phone",
            "silenciar", "silencia", "silencio", "silenciar el celular", "silenciar celular", "silenciar el telefono", "silenciar telefono", "pon en silencio" ->
                return FastCommand.Volume(VolumeChange.MUTE)
            "unmute", "unmute karo", "unmute kar do", "quitar silencio", "quita el silencio", "activar sonido", "con sonido" ->
                return FastCommand.Volume(VolumeChange.UNMUTE)
            "louder", "mas fuerte", "mas alto" -> return FastCommand.Volume(VolumeChange.UP)
            "quieter", "mas despacio", "mas bajo" -> return FastCommand.Volume(VolumeChange.DOWN)
        }
        if (words.none { it in VOLUME_WORDS }) return null
        val number = Regex("""\b(\d{1,3})\b""").find(t)?.groupValues?.get(1)?.toIntOrNull()
        if (number != null) return FastCommand.Volume(VolumeChange.SET, number.coerceIn(0, 100))
        return when {
            words.any { it in UP_WORDS } -> FastCommand.Volume(VolumeChange.UP)
            words.any { it in DOWN_WORDS } -> FastCommand.Volume(VolumeChange.DOWN)
            else -> null
        }
    }

    private fun flashlight(words: List<String>): FastCommand? {
        if (words.size > 6 || words.none { it in TORCH_WORDS }) return null
        val on = words.any { it in ON_WORDS }
        val off = words.any { it in OFF_WORDS }
        return when {
            on && !off -> FastCommand.Flashlight(true)
            off && !on -> FastCommand.Flashlight(false)
            !on && !off -> FastCommand.Flashlight(null)
            else -> null
        }
    }

    private fun media(words: List<String>): FastCommand? {
        if (words.size > 5) return null
        val hasMusic = words.any { it in MUSIC_WORDS }
        val rest = words.filterNot { it in MUSIC_WORDS || it in MEDIA_FILLER }
        if (rest.isEmpty()) return null
        if (rest.all { it in NEXT_WORDS } && (hasMusic || words.size <= 2)) return FastCommand.Media(MediaAction.NEXT)
        if (rest.all { it in PREV_WORDS } && (hasMusic || words.size <= 2)) return FastCommand.Media(MediaAction.PREVIOUS)
        if (!hasMusic) return null
        if (rest.all { it in PAUSE_WORDS }) return FastCommand.Media(MediaAction.PAUSE)
        if (rest.all { it in PLAY_WORDS }) return FastCommand.Media(MediaAction.PLAY)
        return null
    }

    private fun query(t: String): FastCommand? = when {
        TIME.matches(t) -> FastCommand.Ask(QueryKind.TIME)
        DATE.matches(t) -> FastCommand.Ask(QueryKind.DATE)
        BATTERY.matches(t) -> FastCommand.Ask(QueryKind.BATTERY)
        else -> null
    }

    private fun durationSeconds(t: String): Int {
        var total = 0L
        for (m in DURATION.findAll(t)) {
            val n = m.groupValues[1].toLongOrNull() ?: continue
            val unit = m.groupValues[2]
            total += n * when {
                unit.startsWith("sec") || unit.startsWith("seg") -> 1
                unit.startsWith("min") -> 60
                else -> 3600
            }
        }
        return total.coerceAtMost(24L * 3600).toInt()
    }

    private fun timerOrAlarm(t: String, words: List<String>): FastCommand? {
        val isTimer = "timer" in words || "temporizador" in words || "cronometro" in words || ("cuenta" in words && "regresiva" in words)
        val isAlarm = "alarm" in words || "alarma" in words || "despertador" in words || "despiertame" in words ||
            ("wake" in words && "me" in words) || words.any { it.startsWith("jaga") }
        if (!isTimer && !isAlarm) return null
        val seconds = durationSeconds(t)
        if (seconds > 0) return FastCommand.SetTimer(seconds)
        if (isTimer) return null
        val m = CLOCK.find(t) ?: return null
        var hour = m.groupValues[1].toIntOrNull() ?: return null
        val minute = m.groupValues[2].toIntOrNull() ?: 0
        if (minute !in 0..59 || hour !in 0..23) return null
        val explicit = m.groupValues[3]
        val afternoon = words.any { it in setOf("shaam", "evening", "dopahar", "afternoon", "sham", "tarde") }
        val night = words.any { it in setOf("raat", "night", "noche") }
        val morning = words.any { it in setOf("subah", "morning", "manana", "madrugada") }
        val pm = explicit == "pm" || (explicit != "am" && (afternoon || night))
        if (hour <= 12) {
            if (pm && hour < 12) hour += 12
            if (!pm && hour == 12 && (explicit == "am" || night || morning)) hour = 0
            if (night && !pm && hour == 12) hour = 0
        }
        return FastCommand.SetAlarm(hour, minute)
    }

    private fun dial(t: String): FastCommand? {
        val m = DIAL_A.matchEntire(t) ?: DIAL_B.matchEntire(t) ?: return null
        val number = m.groupValues[1].filter { it.isDigit() || it == '+' }
        return if (number.count { it.isDigit() } >= 6) FastCommand.Dial(number) else null
    }

    private fun callContact(t: String): FastCommand? {
        val m = CALL_A.matchEntire(t) ?: CALL_B.matchEntire(t) ?: return null
        val name = m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.trim().orEmpty()
        val nw = name.split(' ')
        if (name.isEmpty() || nw.size > 3 || nw.first() in NOT_A_NAME || nw.first() == "me") return null
        if (name.any { it.isDigit() }) return null
        return FastCommand.CallContact(name)
    }

    private fun settingsPage(t: String, words: List<String>): FastCommand? {
        if (words.size > 6) return null
        val page = PAGES.entries.firstOrNull { (k, _) -> " $t ".contains(" $k ") || " $t ".contains(" ${k}s ") }?.value ?: return null
        val mentionsSettings = "settings" in words || "setting" in words || "configuracion" in words || "ajustes" in words || "ajuste" in words || "opciones" in words
        if (mentionsSettings) return FastCommand.OpenSettings(page)
        if (page in TOGGLE_PAGES && words.all { it in TOGGLE_OK } && words.any { it in ON_WORDS || it in OFF_WORDS || it == "enable" || it == "disable" }) {
            return FastCommand.OpenSettings(page, toggleRequested = true)
        }
        return null
    }

    private fun camera(t: String): FastCommand? = if (CAMERA.matches(t)) FastCommand.OpenCamera else null

    private fun playYouTube(t: String): FastCommand? {
        val m = YT_A.matchEntire(t) ?: YT_B.matchEntire(t) ?: YT_C.matchEntire(t) ?: YT_D.matchEntire(t) ?: return null
        val q = m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.trim().orEmpty()
        if (q.isEmpty() || q.split(' ').size > 8) return null
        return FastCommand.PlayYouTube(q)
    }

    private fun open(t: String): FastCommand? {
        val target = (OPEN_A.matchEntire(t) ?: OPEN_B.matchEntire(t))?.groupValues?.get(1)?.trim() ?: return null
        val tw = target.split(' ')
        if (target.isEmpty() || tw.size > 4 || target in OPEN_BLOCKED) return null
        if (tw.any { it.all(Char::isDigit) }) return null
        if (" and " in " $target " || " aur " in " $target " || " y " in " $target ") return null
        // "open the first video", "abre el primer video": something on the screen, not an app.
        if (tw.any { it in ON_SCREEN }) return null
        return FastCommand.OpenApp(target)
    }

    private fun search(t: String): FastCommand? {
        if (t.startsWith("en youtube ") || t.startsWith("en google ") || t.startsWith("youtube ") || t.startsWith("google ")) {
            SEARCH_PREFIX_SITE.matchEntire(t)?.let { m ->
                val site = m.groupValues[1]
                val q = m.groupValues[2]
                if (t != site && (t.startsWith("en ") || " par " in " $t " || " pe " in " $t " || " me " in " $t " || " mein " in " $t " || " on " in " $t " || " in " in " $t " || " search " in " $t " || " busca " in " $t " || " buscar " in " $t ")) {
                    return searchOf(q, site)
                }
            }
        }
        val q = (SEARCH_A.matchEntire(t) ?: SEARCH_B.matchEntire(t))?.groupValues?.get(1)?.trim() ?: return null
        SEARCH_SITE.matchEntire(q)?.let { m -> return searchOf(m.groupValues[1], m.groupValues[2]) }
        val lastWord = q.substringAfterLast(' ')
        if (lastWord in IN_APP_WORDS && q.contains(' ')) return null
        return searchOf(q, "google")
    }

    private fun searchOf(query: String, site: String): FastCommand? {
        val q = query.trim()
        if (q.isEmpty() || q.split(' ').size > 8) return null
        return FastCommand.WebSearch(q, site)
    }

    private fun typeText(raw: String): FastCommand? {
        val text = TYPE_RAW.matchEntire(raw.trim())?.groupValues?.get(1)?.trim().orEmpty()
        return if (text.isNotEmpty() && text.length <= 300) FastCommand.TypeText(text) else null
    }

    private fun tap(t: String): FastCommand? {
        val label = (TAP_A.matchEntire(t) ?: TAP_B.matchEntire(t))?.groupValues?.get(1)?.trim() ?: return null
        if (label.isEmpty() || label in TAP_GENERIC) return null
        return FastCommand.TapText(label)
    }
}
