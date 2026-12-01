package app.sabbaq.core.engine

import org.junit.Assert.assertEquals
import org.junit.Test

/** Audit report 33-07: the window is waited for only when it would show something a condition needs. */
class AdaptiveNotifGraceTest {
    private val ride = ParsedRide(price = 20.0, minutes = 4)
    private val plain = EngineConfig(priceEnabled = true, minPrice = 10.0)

    @Test fun screen_off_or_locked_without_a_destination_rule_is_short() {
        assertEquals(60L, AdaptiveNotifGrace.ms(700, true, ride, plain, interactive = false, locked = true))
        assertEquals(140L, AdaptiveNotifGrace.ms(700, true, ride, plain, interactive = true, locked = true))
        assertEquals(700L, AdaptiveNotifGrace.ms(700, true, ride, plain, interactive = true, locked = false))
        assertEquals(0L, AdaptiveNotifGrace.ms(700, false, ride, plain, interactive = true, locked = false))
    }

    @Test fun a_rule_the_window_answers_keeps_the_full_wait() {
        val dest = plain.copy(destHomeMode = DestinationMode.EXCLUDE, destExcludeEnabled = true, destExcludeKeywords = "airport")
        assertEquals(700L, AdaptiveNotifGrace.ms(700, true, ride, dest, interactive = false, locked = true))
        assertEquals(700L, AdaptiveNotifGrace.ms(700, true, ride.copy(price = null), plain, interactive = false, locked = true))
    }
}
