package app.sabbaq.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** The administration's reading of the rejection tally (moved from the core, audit 23 A-10). */
class RejectionVerdictTest {
    @Test fun the_verdict_tells_normal_from_a_reading_problem() {
        fun t(r: String, n: Long) = RejectionVerdict.Tally(r, n)
        assertEquals(RejectionVerdict.Verdict.NOT_ENOUGH, RejectionVerdict.verdict(listOf(t("failed_price.p-lo-50-cur", 4))))
        assertEquals(RejectionVerdict.Verdict.NORMAL, RejectionVerdict.verdict(listOf(t("failed_price.p-lo-50-cur", 40), t("failed_price.p-lo-99-cur", 7))))
        assertEquals(RejectionVerdict.Verdict.NEAR_LIMIT, RejectionVerdict.verdict(listOf(t("failed_price.p-lo-10-cur", 30), t("failed_price.p-lo-50-cur", 10))))
        assertEquals(RejectionVerdict.Verdict.READING_SUSPECT, RejectionVerdict.verdict(listOf(t("failed_price.p-lo-99-bare", 20), t("failed_price.p-lo-50-cur", 20))))
        assertEquals(RejectionVerdict.Verdict.READING_SUSPECT, RejectionVerdict.verdict(listOf(t("failed_price.p-none-cur", 6))))
    }

    @Test fun the_summary_counts_what_the_codes_say() {
        fun t(r: String, n: Long) = RejectionVerdict.Tally(r, n)
        val s = RejectionVerdict.summarize(listOf(
            t("failed_price.p-lo-10-cur", 30), t("failed_price.p-hi-50-bare", 4), t("failed_price.p-none-na", 2),
            t("failed_time.t-hi-25", 6), t("failed_time.t-lo-10", 1), t("failed_time.t-none", 3),
            t("failed_price_time.p-lo-25-cur.t-hi-10", 5), t("dest_excluded", 9)))
        assertEquals(35, s.fareBelow); assertEquals(4, s.fareAbove); assertEquals(2, s.fareUnread)
        assertEquals(11, s.timeAbove); assertEquals(1, s.timeBelow); assertEquals(3, s.timeUnread)
        assertEquals(36, s.nearLimit); assertEquals(4, s.bareFare)
        assertEquals(56, s.total)
    }

    @Test fun e20_a_long_reason_still_counts_its_time_band() {
        assertNotNull(RejectionVerdict.summarize(listOf(RejectionVerdict.Tally("failed_price_time_dest.p-hi-99-near.t-hi-99", 1))).timeAbove.takeIf { it == 1L })
    }

    /** Gemini 279 #107: most rejections by the payment condition are named. */
    @Test fun payment_most_is_named() {
        fun t(r: String, n: Long) = RejectionVerdict.Tally(r, n)
        assertEquals(RejectionVerdict.Verdict.PAYMENT_MOST, RejectionVerdict.verdict(listOf(t("payment_not_cash", 12), t("failed_price.p-lo-50-cur", 3))))
        assertEquals(RejectionVerdict.Verdict.NORMAL, RejectionVerdict.verdict(listOf(t("payment_not_cash", 2), t("failed_price.p-lo-50-cur", 40))))
    }
}
