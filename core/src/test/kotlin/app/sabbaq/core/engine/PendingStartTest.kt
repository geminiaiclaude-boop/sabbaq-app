package app.sabbaq.core.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-11-11: a new driver tapped start three times before turning Accessibility on, finished the setup later, and
 * Sabbaq never ran (32 685 offers, none taken). A start that failed for want of something on the phone is kept and
 * runs by itself once the phone is ready; a stop the driver chose forgets it.
 */
class PendingStartTest {
    private val hour = 3_600_000L

    @Test fun a_failed_start_is_kept_and_a_chosen_stop_is_not() {
        assertTrue(PendingStart.remembers("bubble_fail.no_disclosure"))
        assertTrue(PendingStart.remembers("bubble_fail.refused"))
        assertTrue(PendingStart.remembers("start_failed"))
        // A restart the server refused for want of access waits for a renewal; a refused session waits for a sign-in.
        assertTrue(PendingStart.remembers("keeper_refused.no_access"))
        assertTrue(PendingStart.forgets("session_refused"))
        assertTrue(PendingStart.remembers("auto_fail.refused"))
        // The quick-settings tile (2026-11-18) is a start and stop button like the floating one.
        assertTrue(PendingStart.remembers("tile_fail.no_a11y"))
        for (stop in listOf("driver_stop", "bubble_stop", "tile_stop", "notification_stop", "signed_out", "session_refused")) {
            assertFalse(stop, PendingStart.remembers(stop))
            assertTrue(stop, PendingStart.forgets(stop))
        }
    }

    @Test fun the_wish_runs_only_while_stopped_and_for_two_days() {
        val at = 1_000_000L
        assertTrue(PendingStart.due(at, at + hour, wanted = false))
        assertTrue(PendingStart.due(at, at + 48 * hour, wanted = false))
        assertFalse("expired", PendingStart.due(at, at + 49 * hour, wanted = false))
        assertFalse("already running", PendingStart.due(at, at + hour, wanted = true))
        assertFalse("no wish", PendingStart.due(0L, at, wanted = false))
        assertFalse("clock moved back", PendingStart.due(at, at - hour, wanted = false))
    }
}
