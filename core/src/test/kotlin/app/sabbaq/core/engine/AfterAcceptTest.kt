package app.sabbaq.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AfterAcceptTest {
    private fun root(vararg kids: FakeNode) = FakeNode(children = kids.toList())

    @Test fun jeeny_directions_label_opens_through_its_clickable_parent() {
        val button = FakeNode(isClickable = true, children = listOf(FakeNode(text = "عرض الاتجاهات")))
        assertSame(button, DirectionsButton.find(root(FakeNode(text = "الراكب"), button), RideApp.JEENY))
    }

    @Test fun jeeny_in_english_labels_its_map_control_navigate() {
        // Field samples (no_directions, Jeeny 24.1.0): «Navigate» on the trip screen was not found.
        val button = FakeNode(isClickable = true, children = listOf(FakeNode(text = "Navigate")))
        assertSame(button, DirectionsButton.find(root(FakeNode(text = "Arrived at Pickup Location"), button), RideApp.JEENY))
    }

    @Test fun bolt_uses_its_navigation_id_only() {
        val button = FakeNode(viewId = "ee.mtakso.driver:id/externalNavigationButton", isClickable = true)
        assertSame(button, DirectionsButton.find(root(button), RideApp.BOLT))
        assertNull(DirectionsButton.find(root(FakeNode(text = "عرض الاتجاهات", isClickable = true)), RideApp.BOLT))
    }

    @Test fun petra_needs_the_word_and_google_together() {
        val button = FakeNode(text = "التنقل", isClickable = true)
        assertSame(button, DirectionsButton.find(root(button, FakeNode(text = "Google Maps")), RideApp.PETRA))
        assertNull("the word alone may be a menu", DirectionsButton.find(root(FakeNode(text = "التنقل", isClickable = true)), RideApp.PETRA))
    }

    @Test fun an_offer_screen_has_nothing_to_open() {
        assertNull(DirectionsButton.find(root(FakeNode(text = "قبول", isClickable = true)), RideApp.JEENY))
    }

    @Test fun a_stopped_service_with_the_setting_on_is_found_after_the_grace() {
        val t0 = 1_000_000L
        val since = A11yHealth.missingSince(true, false, 0L, t0)
        assertEquals(t0, since)
        assertEquals("the start is kept", t0, A11yHealth.missingSince(true, false, since, t0 + 10_000))
        assertFalse(A11yHealth.dead(since, t0 + A11yHealth.GRACE_MS - 1))
        assertTrue(A11yHealth.dead(since, t0 + A11yHealth.GRACE_MS))
        assertEquals("it came back", 0L, A11yHealth.missingSince(true, true, since, t0 + 50_000))
        assertEquals("off in the system is the other alert", 0L, A11yHealth.missingSince(false, false, since, t0 + 50_000))
        assertEquals("a clock set back starts over", t0 - 5, A11yHealth.missingSince(true, false, t0, t0 - 5))
    }

    @Test fun one_slow_answer_never_warns_the_driver() {
        assertTrue(NetworkQuality.poorProbe(null))
        assertTrue(NetworkQuality.poorProbe(800L))
        assertFalse(NetworkQuality.poorProbe(120L))
        assertFalse(NetworkQuality.weak(1))
        assertTrue(NetworkQuality.weak(2))
    }
}
