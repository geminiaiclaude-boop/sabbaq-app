package app.sabbaq.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 33-09: judged only from a card that prints the trip, after commission, never on a missing value. */
class ProfitabilityEngineTest {
    private val c = EngineConfig(profitOn = true, minHourlyRate = 60.0)

    @Test fun slow_trip_refused_short_one_kept() {
        assertEquals(ProfitabilityEngine.Verdict.Rejected("failed_profit_hour"),
            ProfitabilityEngine.evaluate(ParsedRide(price = 20.0, minutes = 5, tripMinutes = 30), c))
        assertEquals(ProfitabilityEngine.Verdict.Passed, ProfitabilityEngine.evaluate(ParsedRide(price = 13.0, minutes = 3, tripMinutes = 7), c))
    }

    @Test fun missing_trip_values_are_never_a_rejection() {
        assertEquals(ProfitabilityEngine.Verdict.Skipped, ProfitabilityEngine.evaluate(ParsedRide(price = 13.0, minutes = 3), c))
        assertEquals(ProfitabilityEngine.Verdict.Skipped, ProfitabilityEngine.evaluate(ParsedRide(minutes = 3, tripMinutes = 7), c))
        assertTrue(DecisionEngine.conditions(ParsedRide(price = 13.0, minutes = 3), c.copy(priceEnabled = true, minPrice = 5.0)).accept)
    }

    @Test fun commission_and_per_km() {
        val k = EngineConfig(profitOn = true, minFarePerKm = 2.0, profitCommissionPercent = 20.0)
        // 20 after 20% = 16 over 10 km = 1.6 per km.
        assertEquals("failed_profit_km", DecisionEngine.conditions(ParsedRide(price = 20.0, minutes = 3, tripKm = 10.0), k).reason)
    }
}
