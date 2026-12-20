package com.jarvis.assistant.agent

import java.text.Normalizer

/** Known navigation labels and explicit spoken affirmations for app-generated confirmation prompts. */
object SensitiveActions {
    const val MANUAL = "Revisa y completa esa acción directamente en tu celular."

    private fun norm(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD)
        .replace(Regex("[\\u0300-\\u036F]"), "")
        .trim()
        .trimStart('¿', '¡')
        .trimEnd('.', '!', '?')
        .lowercase()
        .replace(Regex("[,;]+"), " ")
        .replace(Regex("\\s+"), " ")

    private val navigationLabels = setOf(
        "search", "back", "home", "menu", "close", "next page", "previous page",
        "buscar", "atras", "volver", "inicio", "cerrar", "siguiente", "anterior",
        "खोजें", "वापस", "मेन्यू",
    )

    fun canNavigate(label: String, editable: Boolean): Boolean =
        (editable && !needsConfirmation(label)) || norm(label) in navigationLabels

    private val SENSITIVE = Regex(
        """^\s*(send|call|dial|post|tweet|publish|share|reply|pay|transfer|place order|buy now|confirm payment|delete|submit|""" +
            """enviar|enviar mensaje|llamar|marcar|publicar|tuitear|compartir|responder|pagar|transferir|""" +
            """realizar pedido|comprar|comprar ahora|confirmar pago|confirmar compra|aceptar pago|eliminar|borrar)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val affirmative = setOf(
        "yes", "yeah", "yep", "yup", "sure", "ok", "okay", "confirm", "confirmed",
        "go ahead", "yes go ahead", "yeah go ahead", "do it", "send it", "ok send it",
        "si", "claro", "dale", "bueno", "ya", "confirmo", "confirmado", "confirmar",
        "adelante", "si adelante", "si dale", "hazlo", "envialo", "mandalo", "envia",
        "si envialo", "si mandalo", "ok envialo", "de acuerdo", "esta bien", "perfecto", "si claro",
        "haan", "han", "ha", "theek hai", "thik hai", "kar do", "bhej do",
        "हाँ", "हां", "ठीक है", "कर दो", "भेज दो", "हां कर दो",
    )

    /** True for a search box (by its id, hint or label), where Enter only searches. */
    fun isSearchField(node: android.view.accessibility.AccessibilityNodeInfo): Boolean {
        val hint = if (android.os.Build.VERSION.SDK_INT >= 26) node.hintText?.toString().orEmpty() else ""
        val words = listOf(node.viewIdResourceName.orEmpty(), hint, node.contentDescription?.toString().orEmpty())
        return words.any { looksLikeSearch(it) }
    }

    /** "search_edit_text", "Search YouTube", "Buscar", "खोजें": the field searches. */
    fun looksLikeSearch(text: String): Boolean = SEARCH.containsMatchIn(norm(text))
    private val SEARCH = Regex("""search|query|find|buscar|busqueda|खोज""", RegexOption.IGNORE_CASE)

    /** True if tapping a control with this label sends, places or deletes something. */
    fun needsConfirmation(label: String): Boolean = label.isNotBlank() && SENSITIVE.containsMatchIn(norm(label))

    /** True only for a clear yes. Anything unclear, or containing a no, counts as "not confirmed". */
    fun isYes(answer: String?): Boolean {
        val cleaned = answer?.let(::norm) ?: return false
        return cleaned in affirmative
    }
}
