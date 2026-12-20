package com.jarvis.assistant.tasks

import com.jarvis.assistant.persona.ReplyLanguage
import java.text.Normalizer

/**
 * What a task needs from the phone, which decides what may run at the same time:
 *  - INSTANT: finishes in moments and does not use the screen (volume, flashlight, time, memory). Runs alongside anything.
 *  - CHAT: a spoken answer from a language model. Runs in the background if asked; a new answer replaces it.
 *  - PHONE: controls the screen (open an app, tap, scroll, phone control). Only one at a time; a newer one replaces it.
 */
enum class TaskType { INSTANT, CHAT, PHONE }

enum class TaskState { RUNNING, DONE, FAILED, CANCELLED }

class TrackedTask(val id: Int, val text: String, val type: TaskType, val startedAt: Long) {
    @Volatile var state = TaskState.RUNNING
    @Volatile var background = false

    /** True once the task has done something that cannot be taken back (a message was sent, a call was placed). */
    @Volatile var irreversibleDone = false
    @Volatile var summary: String? = null
    @Volatile var finishedAt = 0L

    val running get() = state == TaskState.RUNNING
}

data class CancelOutcome(val task: TrackedTask, val wasRunning: Boolean) {
    /** What can honestly be said about the cancel. Nothing is claimed to be undone. */
    fun message(speechLanguage: String = "en"): String = if (ReplyLanguage.isSpanish(speechLanguage)) {
        when {
            !wasRunning -> "Eso ya había terminado."
            task.irreversibleDone -> "Detuve el resto, pero una parte ya se había completado y no se puede deshacer."
            else -> "Cancelado."
        }
    } else {
        when {
            !wasRunning -> "That was already finished."
            task.irreversibleDone -> "I stopped the rest, but part of it was already done and I can't undo that."
            else -> "Cancelled."
        }
    }
}

/** Keeps the list of tasks and their states. Pure logic, safe to call from any thread. */
class TaskBoard(private val now: () -> Long, private val keep: Int = 50) {
    private val tasks = ArrayList<TrackedTask>()

    @Synchronized
    fun start(id: Int, text: String, type: TaskType): TrackedTask {
        val t = TrackedTask(id, text, type, now())
        tasks += t
        while (tasks.size > keep) tasks.removeAt(0)
        return t
    }

    @Synchronized fun get(id: Int): TrackedTask? = tasks.lastOrNull { it.id == id }

    /** The task the user is waiting on: the newest running CHAT or PHONE task that is not in the background. */
    @Synchronized
    fun foreground(): TrackedTask? = tasks.lastOrNull { it.running && !it.background && it.type != TaskType.INSTANT }

    @Synchronized fun running(): List<TrackedTask> = tasks.filter { it.running }

    @Synchronized fun recent(n: Int): List<TrackedTask> = tasks.takeLast(n)

    @Synchronized
    fun finish(id: Int, success: Boolean, summary: String?) {
        val t = tasks.lastOrNull { it.id == id } ?: return
        if (t.state != TaskState.RUNNING) return // a cancelled task stays cancelled
        t.state = if (success) TaskState.DONE else TaskState.FAILED
        t.summary = summary
        t.finishedAt = now()
    }

    @Synchronized
    fun cancel(id: Int): CancelOutcome? {
        val t = tasks.lastOrNull { it.id == id } ?: return null
        val was = t.running
        if (was) { t.state = TaskState.CANCELLED; t.finishedAt = now() }
        return CancelOutcome(t, was)
    }

    @Synchronized fun markIrreversible(id: Int) { tasks.lastOrNull { it.id == id }?.irreversibleDone = true }

    /** Only a spoken-answer task can go to the background: a screen task needs the screen. */
    @Synchronized
    fun moveToBackground(id: Int): Boolean {
        val t = tasks.lastOrNull { it.id == id } ?: return false
        if (!t.running || t.type != TaskType.CHAT) return false
        t.background = true
        return true
    }

    /**
     * A task with the same words that is still running, or that started only a moment ago (the same sentence heard
     * twice, or a wake word that fired twice). Repeating it would do the same thing twice.
     */
    @Synchronized
    fun duplicateOf(text: String, windowMs: Long): TrackedTask? {
        val key = normalize(text)
        return tasks.lastOrNull { normalize(it.text) == key && (it.running || now() - it.startedAt < windowMs) && it.state != TaskState.CANCELLED }
    }

    /** Is this task still wanted? Instant and background tasks are, unless cancelled; others only while they are the foreground one. */
    @Synchronized
    fun isStale(id: Int, foregroundId: Int): Boolean {
        val t = tasks.lastOrNull { it.id == id } ?: return id != foregroundId
        if (t.state == TaskState.CANCELLED) return true
        if (t.type == TaskType.INSTANT || t.background) return false
        return id != foregroundId
    }

    /** One sentence about what is running, for "what are you doing?" / "¿qué estás haciendo?". */
    @Synchronized
    fun describeRunning(speechLanguage: String = "en"): String {
        val r = tasks.filter { it.running }
        if (ReplyLanguage.isSpanish(speechLanguage)) {
            if (r.isEmpty()) return "No hay nada en ejecución ahora mismo."
            return r.joinToString(" ") { t ->
                val where = if (t.background) "en segundo plano" else "ahora"
                "Estoy trabajando en “${t.text.take(60)}” $where."
            }
        }
        if (r.isEmpty()) return "Nothing is running right now."
        return r.joinToString(" ") { t ->
            val where = if (t.background) "in the background" else "now"
            "I'm working on \"${t.text.take(60)}\" $where."
        }
    }

    private fun normalize(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
}

/** What happens to the task that is running when a new command arrives. */
object Interrupt {
    data class Decision(val cancel: TrackedTask?, val note: String?)

    fun forNewTask(newType: TaskType, foreground: TrackedTask?, speechLanguage: String = "en"): Decision = when {
        newType == TaskType.INSTANT || foreground == null -> Decision(null, null)
        foreground.irreversibleDone -> Decision(
            foreground,
            if (ReplyLanguage.isSpanish(speechLanguage)) {
                "Una parte de la tarea anterior ya se había completado y no se puede deshacer."
            } else {
                "Part of the earlier task was already done, and I can't undo that."
            },
        )
        else -> Decision(foreground, null)
    }
}

/** Spoken commands about the tasks themselves. [then] is a new command that came in the same sentence. */
sealed interface TaskControl {
    data class Cancel(val then: String?) : TaskControl
    data class Background(val then: String?) : TaskControl
    data object Status : TaskControl

    companion object {
        private val OPT = RegexOption.IGNORE_CASE
        private val LATIN_MARKS = Regex("""[\u0300-\u036F]""")
        private fun fold(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD).replace(LATIN_MARKS, "")

        private val CANCEL = Regex(
            """^\W*(?:(?:please|por\s+favor)\s+)?(?:cancel|stop|abort|drop|forget|never\s?mind|rehne\s+do|rehne\s+de|chhodo|chodo|cancela|cancelar|deten|detente|detener|para|parar|aborta|olvidalo|dejalo|no\s+importa)(?:\s+(?:that|it|this|eso|esto|lo|la|esta))?(?:\s+(?:task|request|command|action|tarea|instruccion|accion))?(?:\s+karo)?\W*$""",
            OPT,
        )
        private val CANCEL_THEN = Regex(
            """^\W*(?:(?:please|por\s+favor)\s+)?(?:cancel|stop|abort|drop|never\s?mind|rehne\s+do|rehne\s+de|chhodo|chodo|cancela|cancelar|deten|detente|para|aborta|dejalo|no\s+importa)(?:\s+(?:that|it|this|eso|esto|la|esta))?(?:\s+(?:task|request|command|action|tarea|instruccion|accion))?[\s,.;:-]+(?:and\s+|then\s+|aur\s+|y\s+|y\s+luego\s+|luego\s+|mejor\s+)?(.+?)\W*$""",
            OPT,
        )
        private val BACKGROUND = Regex(
            """^\W*(?:(?:please|por\s+favor)\s+)?(?:(?:put|run|do|keep|move|send|leave)(?:\s+(?:that|it|this))?(?:\s+task)?\s+(?:in|to|into|on)\s+(?:the\s+)?background|background\s+(?:it|that|this)|(?:isko|usko|ise|use)?\s*background\s+(?:me|mein)\s+(?:daal\s+do|chalao|chalne\s+do|rakho)|(?:pon|ponlo|deja|dejalo|pasa|pasalo|manda|mandalo|sigue|siguilo|continua)(?:\s+(?:eso|esto|la\s+tarea|esta\s+tarea))?\s+(?:en|a)\s+segundo\s+plano|en\s+segundo\s+plano)(?:[\s,.;:-]+(?:and\s+|then\s+|aur\s+|y\s+|luego\s+)?(.+?))?\W*$""",
            OPT,
        )
        private val STATUS = Regex(
            """^\W*(?:what(?:'s| is| are)?\s+(?:you\s+doing|running|happening)|what\s+are\s+you\s+working\s+on|any\s+tasks?\s+running|task\s+status|status\s+of\s+(?:the\s+)?task|kya\s+kar\s+rahe\s+ho|que\s+estas\s+haciendo|en\s+que\s+estas\s+trabajando|que\s+haces|hay\s+alguna\s+tarea(?:\s+corriendo|\s+en\s+curso)?|estado\s+de\s+la\s+tarea|que\s+esta\s+corriendo)\W*$""",
            OPT,
        )

        fun parse(raw: String): TaskControl? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val folded = fold(trimmed)
            BACKGROUND.matchEntire(folded)?.let { m ->
                val rest = sliceTail(trimmed, m.groups[1])
                return Background(rest)
            }
            if (STATUS.matches(folded)) return Status
            if (CANCEL.matches(folded)) return Cancel(null)
            CANCEL_THEN.matchEntire(folded)?.let { m ->
                val rest = sliceTail(trimmed, m.groups[1])
                if (!rest.isNullOrEmpty()) return Cancel(rest)
            }
            return null
        }

        private fun sliceTail(original: String, group: MatchGroup?): String? {
            val g = group ?: return null
            val v = g.value.trim()
            if (v.isEmpty()) return null
            // Preserve accents from original string when lengths match, otherwise return folded value.
            return if (original.length == fold(original).length) original.substring(g.range.first, g.range.last + 1).trim() else v
        }
    }
}
