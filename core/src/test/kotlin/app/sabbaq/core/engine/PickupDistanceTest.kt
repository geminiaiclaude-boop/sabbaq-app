package app.sabbaq.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 32-04: the pickup distance limit, the bypass ceiling, and a card that says it has no destination. */
class PickupDistanceTest {
    private val base = EngineConfig(timeEnabled = true, maxTime = 20, maxPickupKm = 3.0)
    private val button = object : UiNode {
        override val text: String? = "قبول"
        override val description: String? = null
        override val className: String? = "android.widget.Button"
        override val viewId: String? = null
        override val isClickable = true
        override val isEnabled = true
        override val childCount = 0
        override fun child(index: Int): UiNode? = null
        override fun parent(): UiNode? = null
        override fun bounds() = app.sabbaq.core.Bounds(100, 1800, 1000, 1900)
        override fun findByViewId(viewId: String): List<UiNode> = emptyList()
        override fun click() = true
    }

    @Test fun the_card_distance_is_read_with_its_unit_only() {
        assertEquals(1.6, JeenyScreenReader.pickupDistanceKm("يبعُد 1٫6كم")!!, 1e-9)
        assertEquals(3.4, JeenyScreenReader.pickupDistanceKm("يبعُد 3.4 كم")!!, 1e-9)
        assertEquals(2.0, JeenyScreenReader.pickupDistanceKm("2 km away")!!, 1e-9)
        assertNull(JeenyScreenReader.pickupDistanceKm("يبعُد 5 دقائق"))
        assertNull(JeenyScreenReader.pickupDistanceKm("12 kmh"))
    }

    @Test fun farther_than_the_limit_is_refused_and_unread_never() {
        val far = ParsedRide(price = 30.0, minutes = 4, pickupKm = 4.2)
        assertEquals("failed_pickup_km", DecisionEngine.conditions(far, base).reason)
        assertTrue(DecisionEngine.conditions(far.copy(pickupKm = 2.9), base).accept)
        assertTrue(DecisionEngine.conditions(far.copy(pickupKm = null), base).accept)
        // The time card switched off switches the distance off with it.
        assertTrue(DecisionEngine.conditions(far, base.copy(timeEnabled = false, priceEnabled = true, minPrice = 10.0)).accept)
    }

    @Test fun the_bypass_stops_at_its_ceiling() {
        val c = EngineConfig(timeEnabled = true, maxTime = 10, bypassTimeEnabled = true, bypassTimePrice = 40.0, bypassTimeMaxMinutes = 25)
        assertTrue(DecisionEngine.conditions(ParsedRide(price = 50.0, minutes = 20), c).accept)
        assertFalse(DecisionEngine.conditions(ParsedRide(price = 50.0, minutes = 30), c).accept)
        assertTrue(DecisionEngine.conditions(ParsedRide(price = 50.0, minutes = 30), c.copy(bypassTimeMaxMinutes = 0)).accept)
    }

    @Test fun a_card_without_a_destination_waits_for_none() {
        val cfg = EngineConfig(destHomeMode = DestinationMode.EXCLUDE, destExcludeEnabled = true, destExcludeKeywords = "airport",
            destExcludeRejectOnUnknown = true)
        val ride = ParsedRide(price = 20.0, minutes = 3, acceptNode = button, addressAmbiguous = true)
        assertTrue(FramePlan.holdParts(ride, cfg, 0L, 0, false).second > 0L)
        assertEquals(0L, FramePlan.holdParts(ride.copy(explicitNoDestination = true), cfg, 0L, 0, false).second)
    }

    @Test fun turbo_waits_for_the_distance_limit() {
        assertTrue(EngineConfig(timeEnabled = true, maxPickupKm = 2.0).anyFilterActive)
    }
}
