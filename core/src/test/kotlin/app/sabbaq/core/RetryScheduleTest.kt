package app.sabbaq.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A failed fetch is tried again soon, then more slowly, for about six and a half hours (owner, 2026-11-11). */
class RetryScheduleTest {
    @Test fun soon_then_slowly() {
        assertEquals(30_000L, RetrySchedule.delayBefore(0))
        assertEquals(10 * 60_000L, RetrySchedule.delayBefore(3))
        assertEquals(RetrySchedule.LATER_DELAY_MS, RetrySchedule.delayBefore(4))
        val total = (0 until RetrySchedule.MAX_ATTEMPTS).sumOf { RetrySchedule.delayBefore(it) }
        assertTrue("about six and a half hours in all", total in 6 * 3_600_000L..7 * 3_600_000L)
    }
}
