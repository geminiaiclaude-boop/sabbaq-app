package app.sabbaq.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Audit report 31-01: a connected accessibility service that stopped hearing the ride app is found and healed. */
class A11yLivenessTest {
    private fun ride(fp: Long) = A11yLiveness.Probe(true, fp)
    private val away = A11yLiveness.Probe(false, 0L)

    @Test fun a_changing_ride_app_with_no_event_is_deaf_heal_first_then_alert_once() {
        val l = A11yLiveness()
        assertEquals(A11yLiveness.Step.UNKNOWN, l.check(ride(1), 10))
        assertEquals(A11yLiveness.Step.HEAL, l.check(ride(2), 10))
        assertEquals(A11yLiveness.Step.ALERT, l.check(ride(3), 10))
        assertEquals("told once per episode", A11yLiveness.Step.UNKNOWN, l.check(ride(4), 10))
        assertEquals(A11yLiveness.Step.HEALTHY, l.check(ride(5), 11))
        assertEquals(false, l.alerted)
    }

    @Test fun events_or_a_still_screen_or_another_app_are_never_deaf() {
        val l = A11yLiveness()
        l.check(ride(1), 0)
        assertEquals("events arrived", A11yLiveness.Step.HEALTHY, l.check(ride(2), 5))
        assertEquals("nothing changed, nothing to hear", A11yLiveness.Step.HEALTHY, l.check(ride(2), 5))
        assertEquals("ride app not in front", A11yLiveness.Step.UNKNOWN, l.check(away, 5))
        assertEquals("back in front starts over", A11yLiveness.Step.UNKNOWN, l.check(ride(9), 5))
    }

    @Test fun reset_forgets_the_last_look() {
        val l = A11yLiveness()
        l.check(ride(1), 0)
        l.reset()
        assertEquals(A11yLiveness.Step.UNKNOWN, l.check(ride(2), 0))
    }

    @Test fun the_fingerprint_follows_the_screen_and_is_never_zero() {
        assertNotEquals(A11yLiveness.fingerprint(listOf("a|b|10x10@0,0")), A11yLiveness.fingerprint(listOf("a|b|10x11@0,0")))
        assertNotEquals(0L, A11yLiveness.fingerprint(emptyList()))
    }
}
