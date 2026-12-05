package app.sabbaq.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit 09 P2-1: the tap being sent is one state; nothing of one tap reaches another. */
class TapSessionTest {
    private fun pending(id: Int) = PendingRide(price = 20.0, minutes = 4, destination = null, identity = id, detectedAtMs = 0L, clickedAtMs = 0L, delayMs = 0L)

    @Test fun the_package_methods_belong_to_their_tap() {
        val s = TapSession()
        val a = pending(1); val b = pending(2)
        s.start(a, listOf("gesture"), "p1")
        assertEquals(listOf("gesture"), s.methodsFor(a))
        assertNull("another tap never takes them", s.methodsFor(b))
        s.start(b, null, null)
        assertNull("the next tap starts clean", s.currentMethods)
        assertNull(s.methodsFor(a))
    }

    @Test fun an_unsent_tap_and_its_profile_end_together() {
        val s = TapSession()
        val a = pending(1)
        s.start(a, null, "jeeny_card")
        s.notSentYet(a, held = false)
        assertTrue(s.isUnsent(a))
        assertTrue(s.unsentNotHeld(a))
        assertEquals(true to "jeeny_card", s.firstSent(a))
        assertFalse("sent once, never first again", s.isUnsent(a))
        assertEquals(false to null, s.firstSent(a))
    }

    @Test fun giving_up() {
        val s = TapSession()
        val a = pending(1); val b = pending(2)
        s.start(a, null, null)
        assertFalse("where the retries end, a sent tap gives nothing up", s.giveUp(a, retriesOnly = true))
        assertTrue("a tap that was never sent is given up", s.giveUp(a, retriesOnly = false))
        s.notSentYet(a, held = true)
        assertFalse("a click the ride app holds may still land", s.unsentNotHeld(a))
        assertFalse(s.giveUp(a, retriesOnly = false))
        assertFalse("given up once", s.isUnsent(a))
        s.notSentYet(a, held = false)
        assertFalse("another tap's end changes nothing", s.giveUp(b, retriesOnly = true))
        assertTrue(s.isUnsent(a))
    }
}
