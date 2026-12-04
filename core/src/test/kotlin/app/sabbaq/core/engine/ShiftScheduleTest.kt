package app.sabbaq.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Audit report 33-10: a shift holds in its hours, across midnight too, and sets only its own limits. */
class ShiftScheduleTest {
    private val morning = Shift("morning", listOf(1, 2, 3, 4, 5), 6 * 60, 10 * 60, minPrice = 15.0)
    private val night = Shift("night", listOf(5), 21 * 60, 2 * 60, maxTime = 6)

    @Test fun hours_and_days() {
        assertEquals(morning, ShiftSchedule.active(listOf(morning), 1, 7 * 60))
        assertNull(ShiftSchedule.active(listOf(morning), 6, 7 * 60))
        assertNull(ShiftSchedule.active(listOf(morning), 1, 10 * 60))
    }

    @Test fun a_night_shift_runs_into_the_next_day() {
        assertEquals(night, ShiftSchedule.active(listOf(night), 5, 23 * 60))
        assertEquals(night, ShiftSchedule.active(listOf(night), 6, 60))
        assertNull(ShiftSchedule.active(listOf(night), 6, 23 * 60))
    }

    @Test fun only_its_limits_change() {
        val base = EngineConfig(minPrice = 8.0, priceEnabled = true, maxTime = 12, timeEnabled = true, turboModeEnabled = true)
        val c = ShiftSchedule.apply(base, morning)
        assertEquals(15.0, c.minPrice, 1e-9); assertEquals(12, c.maxTime); assertEquals(true, c.turboModeEnabled)
        assertEquals(base, ShiftSchedule.apply(base, null))
    }

    /** A shift's floor above the driver's ceiling refused every offer of the shift; the ceiling steps aside for it. */
    @Test fun a_shift_limit_never_contradicts_the_drivers_own() {
        val own = EngineConfig(priceEnabled = true, minPrice = 10.0, maxPrice = 20.0, timeEnabled = true, minTime = 7, maxTime = 15)
        val shift = Shift("مساء", listOf(1), 0, 600, minPrice = 25.0, maxTime = 5)
        val applied = ShiftSchedule.apply(own, shift)
        val ride = ParsedRide(price = 30.0, minutes = 4, destination = "x", addressAmbiguous = false)
        assertEquals(true, DecisionEngine.decide(ride, applied).accept)
        assertEquals(0.0, applied.maxPrice, 0.0)
        assertEquals(0, applied.minTime)
        // A ceiling above the shift's floor stays the driver's.
        assertEquals(40.0, ShiftSchedule.apply(own.copy(maxPrice = 40.0), shift).maxPrice, 0.0)
    }

    @Test fun a_broken_list_is_none() {
        assertEquals(0, ShiftSchedule.parse("[{").size)
        assertEquals(0, ShiftSchedule.parse(ShiftSchedule.encode(listOf(morning.copy(days = listOf(9))))).size)
    }
}
