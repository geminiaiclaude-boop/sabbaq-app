package app.sabbaq.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Audit report 32-11: the used share of a period, and nothing when its start is not known. */
class SubscriptionTimelineTest {
    @Test fun used_share() {
        val t = SubscriptionTimeline.of(0L, 1000L, 250L)!!
        assertEquals(0.25f, t.usedFraction, 1e-6f); assertEquals(750L, t.remainingMs)
        assertEquals(1f, SubscriptionTimeline.of(0L, 1000L, 5000L)!!.usedFraction, 1e-6f)
        assertNull(SubscriptionTimeline.of(null, 1000L, 0L))
        assertNull(SubscriptionTimeline.of(1000L, 1000L, 0L))
    }
}
