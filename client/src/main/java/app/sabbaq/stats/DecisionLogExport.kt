package app.sabbaq.stats

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The decision log as the driver's own file and as seven bars (audit 32-09). Everything stays on the phone: the file is
 * written where the driver chooses (the system's «save as»), never sent.
 */
object DecisionLogExport {
    /** One day's bars: offers that matched, taps Android confirmed, and the matched offers' fares added up. */
    data class Day(val date: LocalDate, val matched: Int, val confirmed: Int, val fares: Double)

    fun days(entries: List<OfferDecisionLogEntry>, zone: ZoneId, today: LocalDate, count: Int = 7): List<Day> =
        (count - 1 downTo 0).map { back ->
            val d = today.minusDays(back.toLong())
            val of = entries.filter { Instant.ofEpochMilli(it.timestampEpochMs).atZone(zone).toLocalDate() == d }
            Day(d, of.count { it.outcome == DecisionLogOutcome.MATCHED },
                of.count { it.outcome == DecisionLogOutcome.ACCEPTED_CONFIRMED },
                of.filter { it.outcome == DecisionLogOutcome.MATCHED }.sumOf { it.price ?: 0.0 })
        }

    /**
     * The log as CSV, with a byte-order mark for spreadsheet apps, and every cell that a spreadsheet would run as a
     * formula (=, +, -, @, a tab or a return first) written as text: the notes hold text read from a ride app's screen.
     */
    fun csv(entries: List<OfferDecisionLogEntry>, zone: ZoneId): String {
        val sb = StringBuilder("\uFEFF")
        sb.append("time,app,outcome,reasons,cause,fare,pickup_minutes,note\r\n")
        for (e in entries) {
            val time = Instant.ofEpochMilli(e.timestampEpochMs).atZone(zone).toLocalDateTime().toString()
            listOf(time, e.profileId, e.outcome.name.lowercase(), e.reasons.joinToString(" "), e.cause.orEmpty(),
                e.price?.toString().orEmpty(), e.minutes?.toString().orEmpty(), e.note.orEmpty())
                .joinTo(sb, ",") { cell(it) }
            sb.append("\r\n")
        }
        return sb.toString()
    }

    internal fun cell(raw: String): String {
        val safe = if (raw.isNotEmpty() && raw[0] in "=+-@\t\r") "'$raw" else raw
        return "\"" + safe.replace("\"", "\"\"") + "\""
    }
}
