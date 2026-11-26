package app.sabbaq.admin

import org.junit.Assert.assertEquals
import org.junit.Test

/** Audit report 11 UPG-12: a confirmed rate on a small count carries its 95% Wilson range (v3 read «60%» on five taps). */
class AuditReport11ClosureTest {
    @Test fun upg12_a_small_count_shows_its_range_and_a_large_one_the_rate_alone() {
        assertEquals("60% (23–89%)", AppStats.pctRange(3, 5))
        assertEquals("0% (0–49%)", AppStats.pctRange(0, 4))
        assertEquals("60%", AppStats.pctRange(18, 30))
        assertEquals("—", AppStats.pctRange(0, 0))
    }
}
