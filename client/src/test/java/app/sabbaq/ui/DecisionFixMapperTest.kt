package app.sabbaq.ui

import app.sabbaq.stats.DecisionLogOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 31-11: a turned-down offer opens the page of the condition that did it; the log filters by outcome. */
class DecisionFixMapperTest {
    @Test fun each_reason_opens_its_page() {
        assertEquals(DiagnosisAction.CONDITIONS, DecisionFixMapper.actionFor("failed_price.p-lo-25-cur"))
        assertEquals(DiagnosisAction.ZONES_AVOID, DecisionFixMapper.actionFor("dest_excluded_zone"))
        assertEquals(DiagnosisAction.ZONES_AVOID, DecisionFixMapper.actionFor("dest_exclude_zone_unknown_reject"))
        assertEquals(DiagnosisAction.ZONES_GO, DecisionFixMapper.actionFor("outside_dest_zone_bearing"))
        assertEquals(DiagnosisAction.ZONES_READY, DecisionFixMapper.actionFor("dest_global_excluded_zone"))
    }

    @Test fun the_filters_keep_their_outcomes() {
        assertTrue(LogFilter.UNCONFIRMED.keeps(DecisionLogOutcome.CONFIRMATION_TIMEOUT))
        assertFalse(LogFilter.ACCEPTED.keeps(DecisionLogOutcome.MATCHED))
        assertTrue(LogFilter.REJECTED.keeps(DecisionLogOutcome.REJECTED))
        assertTrue(LogFilter.ALL.keeps(DecisionLogOutcome.GESTURE_CLICK_SENT))
    }

    @Test fun every_unconfirmed_tap_says_why() {
        val s = app.sabbaq.SplitSources.read("src/main/java/app/sabbaq/service/SabbaqA11yService.kt")
        assertTrue("CONFIRMATION_TIMEOUT, \"new_offer_appeared\")" in s)
        assertTrue("CONFIRMATION_TIMEOUT, \"card_still_visible\")" in s)
        assertTrue("CONFIRMATION_TIMEOUT, \"offer_disappeared\")" in s)
    }
}
