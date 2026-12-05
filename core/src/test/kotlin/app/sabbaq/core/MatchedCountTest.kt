package app.sabbaq.core

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * ui review #38 (2026-11-20): «طابقت شروطك» was «seen − turned down», so offers never decided counted as matched.
 * Matched offers are now their own count, recorded once per offer by the ledger.
 */
class MatchedCountTest {
    @Test fun matched_is_counted_not_derived() {
        var day = OfferStatsDay("2026-11-20")
        repeat(20) { day = day.recordVisible() }
        repeat(12) { day = day.recordRejected(listOf("failed_price")) }
        repeat(3) { day = day.recordMatched() }
        val totals = OfferStatsTotals.from(listOf(day))
        assertEquals(3L, totals.matchedOffers)
        assertEquals("5 undecided are neither matched nor turned down", 5L,
            totals.visibleOffers - totals.matchedOffers - totals.rejectedOffers)
    }

    @Test fun a_day_saved_before_the_count_loads_with_none() {
        val old = Json { ignoreUnknownKeys = true }.decodeFromString(OfferStatsDay.serializer(),
            """{"date":"2026-11-19","visibleOffers":7,"rejectedOffers":2,"acceptedOffers":1}""")
        assertEquals(0L, old.matchedOffers)
    }
}
