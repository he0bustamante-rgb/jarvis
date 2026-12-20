package com.jarvis.assistant.share

import java.text.Normalizer
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.Month
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** An in-memory draft. Relative weekdays and missing years are suggestions until the user picks a date. */
internal data class MessagePlan(
    var title: String,
    var location: String,
    var packing: String,
    var date: LocalDate?,
    var dateConfirmed: Boolean,
    var time: LocalTime?,
    val timeHint: String,
) {
    companion object {
        private val LATIN_MARKS = Regex("""[\u0300-\u036F]""")
        private fun fold(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD).replace(LATIN_MARKS, "").lowercase(Locale.ROOT)

        private val SPANISH_DAYS = mapOf(
            "lunes" to DayOfWeek.MONDAY,
            "martes" to DayOfWeek.TUESDAY,
            "miercoles" to DayOfWeek.WEDNESDAY,
            "jueves" to DayOfWeek.THURSDAY,
            "viernes" to DayOfWeek.FRIDAY,
            "sabado" to DayOfWeek.SATURDAY,
            "domingo" to DayOfWeek.SUNDAY,
        )
        private val SPANISH_MONTHS = mapOf(
            "enero" to Month.JANUARY,
            "febrero" to Month.FEBRUARY,
            "marzo" to Month.MARCH,
            "abril" to Month.APRIL,
            "mayo" to Month.MAY,
            "junio" to Month.JUNE,
            "julio" to Month.JULY,
            "agosto" to Month.AUGUST,
            "septiembre" to Month.SEPTEMBER,
            "setiembre" to Month.SEPTEMBER,
            "octubre" to Month.OCTOBER,
            "noviembre" to Month.NOVEMBER,
            "diciembre" to Month.DECEMBER,
        )

        private val dayNames = (DayOfWeek.entries.map { it.name.lowercase(Locale.ROOT) } +
            listOf("lunes", "martes", "mi[eé]rcoles", "jueves", "viernes", "s[aá]bado", "domingo")).joinToString("|")
        private val enMonths = Month.entries.joinToString("|") { it.name.lowercase(Locale.ROOT) }
        private val esMonths = SPANISH_MONTHS.keys.joinToString("|")
        private val datePattern = Regex(
            """\b(?:\d{4}-\d{2}-\d{2}|(?:next |this |el pr[oó]ximo |pr[oó]ximo |este |el )?(?:$dayNames)|today|tomorrow|hoy|ma[nñ]ana|(?:$enMonths)\s+\d{1,2}(?:st|nd|rd|th)?(?:,?\s+\d{4})?|\d{1,2}\s+de\s+(?:$esMonths)(?:\s+de\s+\d{4}|\s+\d{4})?)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val clock = Regex(
            """\b(?:(?:at\s+|al\s+|a\s+la\s+|a\s+las\s+)?(?:noon|midnight|mediod[ií]a|medianoche)|(?:at\s+|a\s+la\s+|a\s+las\s+)?(\d{1,2})(?::(\d{2}))?\s*([ap])\.?m\.?|(?:at\s+|a\s+la\s+|a\s+las\s+)(\d{1,2})(?::(\d{2}))?(?:\s+de\s+la\s+(tarde|noche|ma[nñ]ana))?|(?:([01]?\d|2[0-3]):([0-5]\d)))\b""",
            RegexOption.IGNORE_CASE,
        )
        private val timezone = Regex("""\b(?:UTC|GMT|CLT|CLST|[ECMP][DS]T|IST|BST|SAST|CET|CEST|AEST|PST|Z)\b|\d{1,2}:\d{2}[+-]\d{2}""", RegexOption.IGNORE_CASE)
        private val packingClause = Regex(
            """\b(?:remember to bring|don't forget to bring|bring|pack|recuerda llevar|no olvides llevar|no te olvides de llevar|lleva|llevar|trae|traer)\s+(.+?)(?=[.!?\n]|$)""",
            RegexOption.IGNORE_CASE,
        )
        private val placeClause = Regex("""(?:\bat\s+|\ben\s+|(?<!\S)@\s*)([^,;.!?\n]+)""", RegexOption.IGNORE_CASE)
        private val namedDateEn = Regex("""(\w+)\s+(\d{1,2})(?:st|nd|rd|th)?(?:,?\s+(\d{4}))?""")
        private val namedDateEs = Regex("""(\d{1,2})\s+de\s+(\w+)(?:\s+(?:de\s+)?(\d{4}))?""")

        fun extract(message: String, today: LocalDate): MessagePlan {
            val items = packingClause.findAll(message).toList()
            val body = packingClause.replace(message, " ").trim(' ', ',', '.', ';', '?', '!')
            val dates = datePattern.findAll(body).toList()
            val times = clock.findAll(body).toList()
            val (date, confirmed) = dates.singleOrNull()?.let { parseDate(fold(it.value), today) }
                ?: (null to false)
            val single = times.singleOrNull()
            val zoneInMessage = timezone.find(body)
            val time = single?.takeIf { zoneInMessage == null }?.let(::parseTime)
            val withoutSchedule = clock.replace(datePattern.replace(body, " "), " ")
                .replace(Regex("""\b(?:on|at|el|a\s+las|a\s+la)\s*(?=[,;.!?]|$)""", RegexOption.IGNORE_CASE), " ")
            val place = placeClause.find(withoutSchedule)
            val title = (place?.let { withoutSchedule.removeRange(it.range) } ?: withoutSchedule)
                .replace(Regex("""\s+"""), " ").trim(' ', ',', ';', '.', '?', '!', '-').removeSuffix(" on").removeSuffix(" el").trim()
            return MessagePlan(
                title.take(160),
                place?.groupValues?.get(1)?.trim().orEmpty(),
                items.joinToString("; ") { it.groupValues[1].trim() },
                date,
                confirmed,
                time,
                if (time == null) (times.map { it.value } + listOfNotNull(zoneInMessage?.value)).joinToString(" / ").take(80) else "",
            )
        }

        private fun parseDate(raw: String, today: LocalDate): Pair<LocalDate?, Boolean> {
            if (raw == "today" || raw == "hoy") return today to true
            if (raw == "tomorrow" || raw == "manana") return today.plusDays(1) to true
            val token = raw.substringAfterLast(' ')
            val day = DayOfWeek.entries.find { it.name.equals(token, true) } ?: SPANISH_DAYS[token]
            if (day != null) {
                val isNext = raw.startsWith("next ") || raw.startsWith("proximo ") || raw.startsWith("el proximo ")
                val occurrence = if (isNext) TemporalAdjusters.next(day) else TemporalAdjusters.nextOrSame(day)
                return today.with(occurrence) to false
            }
            return try {
                namedDateEs.matchEntire(raw)?.let { m ->
                    val (number, monthName, year) = m.destructured
                    val month = SPANISH_MONTHS[monthName] ?: return null to false
                    val date = LocalDate.of(year.toIntOrNull() ?: today.year, month, number.toInt())
                    return (if (year.isEmpty() && date < today) date.plusYears(1) else date) to year.isNotEmpty()
                }
                val named = namedDateEn.matchEntire(raw) ?: return LocalDate.parse(raw) to true
                val (month, number, year) = named.destructured
                val date = LocalDate.of(year.toIntOrNull() ?: today.year, Month.valueOf(month.uppercase(Locale.ROOT)), number.toInt())
                (if (year.isEmpty() && date < today) date.plusYears(1) else date) to year.isNotEmpty()
            } catch (_: DateTimeException) { null to false }
        }

        private fun parseTime(match: MatchResult): LocalTime? {
            val g = match.groupValues
            val folded = fold(match.value)
            if (folded.endsWith("noon") || folded.endsWith("mediodia")) return LocalTime.NOON
            if (folded.endsWith("midnight") || folded.endsWith("medianoche")) return LocalTime.MIDNIGHT
            val twelveHour = g[3].isNotEmpty()
            val partOfDay = fold(g[6])
            val hour = (g[1] + g[4] + g[7]).toInt()
            val minute = (g[2] + g[5] + g[8]).toIntOrNull() ?: 0
            if (minute > 59 || hour > 23) return null
            if (twelveHour) {
                if (hour !in 1..12) return null
                return LocalTime.of(hour % 12 + if (g[3].equals("p", true)) 12 else 0, minute)
            }
            if (partOfDay.isNotEmpty()) {
                if (hour !in 1..12) return null
                val pm = partOfDay == "tarde" || partOfDay == "noche"
                val adjusted = if (pm) (if (hour < 12) hour + 12 else 12) else (if (hour == 12) 0 else hour)
                return LocalTime.of(adjusted, minute)
            }
            // A leading zero or an hour above 12 identifies a 24-hour time. “7” needs AM/PM.
            if (hour in 1..12 && !(g[4] + g[7]).startsWith("0")) return null
            return LocalTime.of(hour, minute)
        }
    }
}
