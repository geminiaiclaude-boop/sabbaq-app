package app.sabbaq.core

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Audit reports 33-11 and 33-14: a work day from 4 in the morning, and a day's wins added up. */
class ShiftGoalTest {
    @Test fun night_hours_belong_to_the_day_before() {
        val d = LocalDate.of(2026, 11, 30)
        assertEquals(d.minusDays(1), ShiftGoal.workDate(d, 2))
        assertEquals(d, ShiftGoal.workDate(d, 4))
        assertEquals(0.5f, ShiftGoal.progress(225.0, 450.0)!!, 1e-6f)
        assertNull(ShiftGoal.progress(10.0, 0.0))
    }

    @Test fun wins_add_their_fares_locks_and_fastest_tap() {
        val day = OfferStatsDay("2026-11-30").recordWin(29.0, locked = true, tapMs = 64).recordWin(20.0, locked = false, tapMs = 90)
            .recordWin(null, locked = false, tapMs = null)
        assertEquals(3L, day.acceptedOffers); assertEquals(49.0, day.acceptedFare, 1e-9)
        assertEquals(1L, day.lockedAccepts); assertEquals(64L, day.fastestTapMs)
    }
}
