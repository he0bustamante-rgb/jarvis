package com.jarvis.assistant.router

enum class GuideTopic {
    DARK_THEME, FONT_SIZE, NOTIFICATIONS;

    companion object {
        private val prefix = Regex(
            """^(show me how|walk me through|how do i|how can i|muestrame como|ensename como|guiame para|como puedo|como hago para|como cambio|como activo|como uso)(?: |$)""",
        )
        private val appAfter = Regex("""\b(?:notifications? (?:for|from|in|on)|notificaciones (?:de|para|en)) (.+)$""")
        private val size = Regex(
            """\b(?:text|font) (?:size|bigger|larger|smaller)|\b(?:bigger|larger|smaller) (?:text|font)|""" +
                """\btamano (?:de |del )?(?:texto|fuente|letra)|\b(?:texto|fuente|letra) mas (?:grande|chico|chica|pequeno|pequena)|\bagrandar (?:el |la )?(?:texto|letra|fuente)""",
        )

        fun parse(text: String): FastCommand.Guide? {
            val start = prefix.find(text) ?: return null
            val topic = when {
                "dark mode" in text || "dark theme" in text || "modo oscuro" in text || "tema oscuro" in text -> DARK_THEME
                size.containsMatchIn(text) -> FONT_SIZE
                "notification" in text || "notificacion" in text || "notificaciones" in text -> NOTIFICATIONS
                start.groupValues[1] in listOf("show me how", "walk me through", "muestrame como", "ensename como", "guiame para") -> null
                else -> return null
            }
            val app = if ("this app" in text || "esta app" in text || "esta aplicacion" in text) {
                "this app"
            } else {
                appAfter.find(text)?.groupValues?.get(1)
                    ?.removePrefix("the ")?.removePrefix("la app ")?.removePrefix("la aplicacion ")?.removePrefix("la ")?.removePrefix("el ")
                    ?.removeSuffix(" app")?.removeSuffix(" aplicacion")
            }
            return FastCommand.Guide(topic, app)
        }
    }
}
