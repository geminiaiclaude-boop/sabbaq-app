package app.sabbaq.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A failed fetch is tried again soon, then every 30 minutes until it succeeds (owner, 2026-11-11). */
class RetryScheduleTest {
    @Test fun soon_then_every_half_hour_without_end() {
        assertEquals(30_000L, RetrySchedule.delayBefore(0))
        assertEquals(10 * 60_000L, RetrySchedule.delayBefore(3))
        assertEquals(RetrySchedule.LATER_DELAY_MS, RetrySchedule.delayBefore(4))
        assertEquals(RetrySchedule.LATER_DELAY_MS, RetrySchedule.delayBefore(1_000))
        assertTrue(RetrySchedule.LATER_DELAY_MS >= 30 * 60_000L)
    }
}
