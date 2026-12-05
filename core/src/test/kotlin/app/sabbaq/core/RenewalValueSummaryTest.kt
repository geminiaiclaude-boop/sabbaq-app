package app.sabbaq.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Audit report 33-18: the week first, the month when the week is empty, nothing when there is nothing true to say. */
class RenewalValueSummaryTest {
    private fun day(accepted: Long, fare: Double, rejected: Long) = OfferStatsDay("d", acceptedOffers = accepted, acceptedFare = fare, rejectedOffers = rejected)

    @Test fun week_then_month_then_nothing() {
        assertEquals(7, RenewalValueSummary.of(listOf(day(2, 50.0, 1)))!!.days)
        val month = List(10) { day(0, 0.0, 0) } + day(3, 70.0, 0)
        assertEquals(30, RenewalValueSummary.of(month)!!.days)
        assertNull(RenewalValueSummary.of(listOf(day(0, 0.0, 2))))
    }
}
