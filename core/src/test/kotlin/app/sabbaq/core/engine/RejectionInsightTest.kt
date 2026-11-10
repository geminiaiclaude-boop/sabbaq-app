package app.sabbaq.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-11-02: 53 of a driver's 60 offers were rejected and nothing told a normal rejection from a
 * misread fare. The server gets the side, distance band and fare source; the phone keeps the values.
 */
class RejectionInsightTest {
    private val config = EngineConfig(priceEnabled = true, minPrice = 10.0)

    @Test fun the_telemetry_reason_carries_no_value() {
        val ride = ParsedRide(price = 6.33, minutes = 4, priceSource = "cur")
        val reason = RejectionInsight.telemetryReason("failed_price", ride, config)
        assertEquals("failed_price.p-lo-50-cur", reason)
        assertFalse("no fare in the reason", "6.33" in reason || "33" in reason)
        assertTrue(Regex("[a-z][a-z0-9_.:-]{0,47}").matches(reason))
        assertEquals("dest_excluded", RejectionInsight.telemetryReason("dest_excluded", ride, config))
    }

    @Test fun gap_bands() {
        assertEquals(10, RejectionInsight.gapBand(9.5, 10.0))
        assertEquals(25, RejectionInsight.gapBand(8.0, 10.0))
        assertEquals(50, RejectionInsight.gapBand(6.33, 10.0))
        assertEquals(99, RejectionInsight.gapBand(4.0, 10.0))
    }

    @Test fun the_driver_sees_the_value_and_the_limit() {
        val ride = ParsedRide(price = 6.33, minutes = 4, priceSource = "cur")
        assertEquals("الأجرة 6.33 أقل من حدّك 10", RejectionInsight.localNote("failed_price", ride, config, ar = true))
        assertEquals("the fare was not read", RejectionInsight.localNote("failed_price", ParsedRide(minutes = 4), config, ar = false))
        assertNull(RejectionInsight.localNote("dest_excluded", ride, config, ar = true))
    }

    @Test fun the_verdict_tells_normal_from_a_reading_problem() {
        fun t(r: String, n: Long) = RejectionInsight.Tally(r, n)
        assertEquals(RejectionInsight.Verdict.NOT_ENOUGH, RejectionInsight.verdict(listOf(t("failed_price.p-lo-50-cur", 4))))
        assertEquals(RejectionInsight.Verdict.NORMAL, RejectionInsight.verdict(listOf(t("failed_price.p-lo-50-cur", 40), t("failed_price.p-lo-99-cur", 7))))
        assertEquals(RejectionInsight.Verdict.NEAR_LIMIT, RejectionInsight.verdict(listOf(t("failed_price.p-lo-10-cur", 30), t("failed_price.p-lo-50-cur", 10))))
        assertEquals(RejectionInsight.Verdict.READING_SUSPECT, RejectionInsight.verdict(listOf(t("failed_price.p-lo-99-bare", 20), t("failed_price.p-lo-50-cur", 20))))
        assertEquals(RejectionInsight.Verdict.READING_SUSPECT, RejectionInsight.verdict(listOf(t("failed_price.p-none-cur", 6))))
    }

    @Test fun the_summary_counts_what_the_codes_say() {
        fun t(r: String, n: Long) = RejectionInsight.Tally(r, n)
        val s = RejectionInsight.summarize(listOf(
            t("failed_price.p-lo-10-cur", 30), t("failed_price.p-hi-50-bare", 4), t("failed_price.p-none-na", 2),
            t("failed_time.t-hi-25", 6), t("failed_time.t-lo-10", 1), t("failed_time.t-none", 3),
            t("failed_price_time.p-lo-25-cur.t-hi-10", 5), t("dest_excluded", 9)))
        assertEquals(35, s.fareBelow); assertEquals(4, s.fareAbove); assertEquals(2, s.fareUnread)
        assertEquals(11, s.timeAbove); assertEquals(1, s.timeBelow); assertEquals(3, s.timeUnread)
        assertEquals(36, s.nearLimit); assertEquals(4, s.bareFare)
        assertEquals(56, s.total)
    }

    @Test fun the_conditions_are_flags_that_fit_the_telemetry_contract() {
        val flags = ConditionFlags.of(EngineConfig(priceEnabled = true, minPrice = 25.0, destExcludeZonesEnabled = true, destExcludeZonesRejectOnUnknown = true))
        assertTrue(flags, Regex("[a-z0-9_.:=,-]{1,96}").matches(flags))
        assertTrue("price on", "pr=1" in flags)
        assertTrue("reject on unknown near an avoided zone", "zxu=1" in flags)
        assertFalse("no limit value leaves the phone", "25" in flags)
    }
}
