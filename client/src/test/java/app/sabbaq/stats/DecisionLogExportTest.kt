package app.sabbaq.stats

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 32-09: the log's file never runs a formula, and the bars count each day apart. */
class DecisionLogExportTest {
    private val zone = ZoneOffset.UTC
    private val day = LocalDate.of(2026, 11, 30)
    private fun at(d: LocalDate, h: Int) = d.atTime(h, 0).toInstant(zone).toEpochMilli()

    @Test fun formula_cells_are_text() {
        assertEquals("\"'=HYPERLINK(1)\"", DecisionLogExport.cell("=HYPERLINK(1)"))
        assertEquals("\"'-5\"", DecisionLogExport.cell("-5"))
        assertEquals("\"a\"\"b\"", DecisionLogExport.cell("a\"b"))
        val csv = DecisionLogExport.csv(listOf(OfferDecisionLogEntry(at(day, 9), "jeeny", DecisionLogOutcome.REJECTED,
            listOf("failed_price"), note = "@cmd")), zone)
        assertTrue(csv.startsWith("\uFEFF"))
        assertTrue(csv.contains("\"'@cmd\""))
    }

    @Test fun bars_are_per_day() {
        val e = listOf(
            OfferDecisionLogEntry(at(day, 9), "jeeny", DecisionLogOutcome.MATCHED, price = 20.0),
            OfferDecisionLogEntry(at(day, 9), "jeeny", DecisionLogOutcome.ACCEPTED_CONFIRMED),
            OfferDecisionLogEntry(at(day.minusDays(1), 9), "jeeny", DecisionLogOutcome.MATCHED, price = 15.0),
        )
        val days = DecisionLogExport.days(e, zone, day)
        assertEquals(7, days.size)
        assertEquals(1, days.last().matched); assertEquals(1, days.last().confirmed); assertEquals(20.0, days.last().fares, 1e-9)
        assertEquals(15.0, days[5].fares, 1e-9)
    }
}
