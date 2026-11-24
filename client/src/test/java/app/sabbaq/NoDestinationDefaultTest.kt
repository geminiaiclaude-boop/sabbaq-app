package app.sabbaq

import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.ui.FilterDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * «قنص الطلبات بدون وجهة» is on at first install because the reference engine's
 * `flutter.sniping_no_dest` defaults to true, and switching it off is the only way it rejects
 * (rule 5: missing data never rejects by itself). It is not set by the setup's permissions step,
 * and it is not a condition: it never lets «ابدأ» start without one (2026-11-03).
 */
class NoDestinationDefaultTest {
    @Test fun on_at_first_install_like_the_reference() {
        assertTrue(EngineConfig().snipingNoDest)
        assertTrue(FilterDraft().snipingNoDest)
    }

    @Test fun it_is_not_counted_as_a_condition() {
        assertEquals(0, FilterDraft().activeCount())
        assertEquals(false, FilterDraft.canStartWith(EngineConfig()))
    }
}
