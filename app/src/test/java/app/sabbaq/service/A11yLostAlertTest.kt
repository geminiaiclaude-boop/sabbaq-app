package app.sabbaq.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** «توقّف القنص ⚠️» as the reference sounds it: tone 93 for 900 ms, at most every two minutes. */
class A11yLostAlertTest {
    @Test fun the_alarm_is_the_reference_tone() {
        assertEquals(93, A11yLostAlert.A11Y_LOST_TONE)
        assertEquals(900, A11yLostAlert.TONE_MS)
        assertEquals(120_000L, A11yLostAlert.TONE_MIN_GAP_MS)
    }

    @Test fun the_alarm_repeats_at_most_every_two_minutes() {
        val t = 1_800_000_000_000L
        assertTrue("first loss sounds", A11yLostAlert.toneDue(0L, t))
        assertFalse("not again within two minutes", A11yLostAlert.toneDue(t, t + 119_999L))
        assertTrue("again after two minutes", A11yLostAlert.toneDue(t, t + 120_000L))
        assertTrue("a clock set back never silences it", A11yLostAlert.toneDue(t, t - 60_000L))
    }
}
