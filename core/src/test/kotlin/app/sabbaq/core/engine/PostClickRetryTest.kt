package app.sabbaq.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PostClickRetryTest {
    private val button = FakeNode(text = "قبول", isClickable = true)
    private fun tapped(price: Double? = 25.5, minutes: Int? = 4, destination: String? = "الرياض") =
        PendingRide(price, minutes, destination, ParsedRide.identityHash(price, minutes, destination), 0L, 0L, 0L)
    private fun read(price: Double? = 25.5, minutes: Int? = 4, destination: String? = "الرياض") =
        ParsedRide(price = price, minutes = minutes, destination = destination, acceptNode = button)

    @Test fun the_same_offer_still_showing_is_tapped_again() {
        val p = tapped()
        assertTrue(PostClickRetry.sameOffer(p, p, read()))
        assertTrue("a read that did not reach the address", PostClickRetry.sameOffer(p, p, read(destination = null)))
    }

    @Test fun a_different_offer_is_never_tapped_by_a_retry() {
        val p = tapped()
        assertFalse(PostClickRetry.sameOffer(p, p, read(price = 30.0)))
        assertFalse(PostClickRetry.sameOffer(p, p, read(minutes = 9)))
        assertFalse(PostClickRetry.sameOffer(p, p, read(destination = "جدة")))
    }

    @Test fun nothing_after_the_offer_is_touched() {
        val p = tapped()
        assertFalse("the button left", PostClickRetry.sameOffer(p, p, read().copy(acceptNode = null)))
        assertFalse("the trip screen", PostClickRetry.sameOffer(p, p, read().copy(isActiveRide = true)))
        assertFalse("no read", PostClickRetry.sameOffer(p, p, null))
        assertFalse("the tap was resolved", PostClickRetry.sameOffer(p, null, read()))
        assertFalse("another tap replaced it", PostClickRetry.sameOffer(p, tapped(), read()))
    }

    @Test fun a_tap_that_read_nothing_is_not_repeated() {
        val blind = tapped(null, null, null)
        assertFalse(PostClickRetry.sameOffer(blind, blind, read(null, null, null)))
    }

    @Test fun retries_stay_inside_the_window_and_start_with_a_touch() {
        assertTrue(PostClickRetry.delays("jeeny").last() <= 220L)
        assertTrue(PostClickRetry.usesGesture(0))
        assertFalse(PostClickRetry.usesGesture(1))
    }

    @Test fun a_late_fare_is_waited_for_only_when_a_fare_condition_can_break() {
        assertEquals(120L, PartialFrame.priceHoldMs(true, null, true, 0L))
        assertEquals(70L, PartialFrame.priceHoldMs(true, null, true, 50L))
        assertEquals("the hold ended: rule 5 applies", 0L, PartialFrame.priceHoldMs(true, null, true, 120L))
        assertEquals("the fare came", 0L, PartialFrame.priceHoldMs(true, 25.5, true, 0L))
        assertEquals("no fare condition", 0L, PartialFrame.priceHoldMs(true, null, false, 0L))
        assertEquals("no offer", 0L, PartialFrame.priceHoldMs(false, null, true, 0L))
    }
}
