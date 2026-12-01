package app.sabbaq.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Audit report 33-16: after twenty minutes with no accept, the first cause the phone shows, and nothing when none does. */
class FirstWinRescueTest {
    private val base = FirstWinRescue.Inputs(25 * 60_000L, 0, 0, 0, 0, 0, true, 0, false)

    @Test fun causes_in_order() {
        assertNull(FirstWinRescue.cause(base.copy(monitoringMs = 10 * 60_000L, rideAppInstalled = false)))
        assertNull(FirstWinRescue.cause(base.copy(acceptedToday = 1, rideAppInstalled = false)))
        assertEquals(FirstWinRescue.Cause.NO_RIDE_APP, FirstWinRescue.cause(base.copy(rideAppInstalled = false, otherTappers = 1)))
        assertEquals(FirstWinRescue.Cause.OTHER_TAPPER, FirstWinRescue.cause(base.copy(otherTappers = 1)))
        assertEquals(FirstWinRescue.Cause.CONDITIONS_TOO_STRICT, FirstWinRescue.cause(base.copy(seenToday = 8, rejectedToday = 8)))
        assertEquals(FirstWinRescue.Cause.TAPS_UNCONFIRMED, FirstWinRescue.cause(base.copy(unconfirmedToday = 3)))
        assertNull(FirstWinRescue.cause(base))
    }
}
