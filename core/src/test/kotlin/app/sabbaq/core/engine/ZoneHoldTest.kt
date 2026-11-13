package app.sabbaq.core.engine

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 283 offers in 14 days (2026-11-13) met «reject when unknown» because the destination's place was still being looked
 * up. Only an offer about to be rejected for that waits, so no offer that would be accepted is ever delayed.
 */
class ZoneHoldTest {
    @Test fun only_a_place_still_looked_up_waits_and_only_three_times() {
        assertEquals(PartialFrame.ZONE_HOLD_MS, PartialFrame.zoneHoldMs("dest_exclude_zone_unknown_reject", 0))
        assertEquals(PartialFrame.ZONE_HOLD_MS, PartialFrame.zoneHoldMs("dest_zone_unknown_reject", 2))
        assertEquals(0L, PartialFrame.zoneHoldMs("dest_exclude_zone_unknown_reject", PartialFrame.ZONE_HOLDS))
        assertEquals("an accepted offer never waits", 0L, PartialFrame.zoneHoldMs(null, 0))
        assertEquals("a rejection by the driver's own condition never waits", 0L, PartialFrame.zoneHoldMs("failed_price", 0))
        assertEquals(0L, PartialFrame.zoneHoldMs("dest_excluded_zone", 0))
    }
}
