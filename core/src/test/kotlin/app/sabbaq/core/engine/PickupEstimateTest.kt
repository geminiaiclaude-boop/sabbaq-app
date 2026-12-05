package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import app.sabbaq.core.engine.zones.PickupEstimate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Jeeny's card with «يبعُد  دقائق» (no number) under a time condition (owner 2026-12-04): Sabbaq's own estimate decides
 * when its whole range passes or fails the condition, and waits for Jeeny's number when it crosses a bound.
 */
class PickupEstimateTest {
    @Test fun the_range_comes_from_the_measured_speeds() {
        assertEquals(0..4, PickupEstimate.range(0.4, 0.9))            // 400 m at 864 m/min, 900 m at 258 m/min
        assertEquals(5..24, PickupEstimate.range(5.0, 6.0))
        assertNull(PickupEstimate.range(-1.0, 1.0))
        assertNull(PickupEstimate.range(2.0, 1.0))
        assertNull(PickupEstimate.range(1.0, Double.NaN))
    }

    @Test fun only_a_range_on_one_side_of_the_condition_decides() {
        assertEquals("all within 10", 4, PickupEstimate.settle(0..4, 0.0, 10.0))
        assertEquals("all beyond 10", 12, PickupEstimate.settle(12..40, 0.0, 10.0))
        assertNull("crosses 10", PickupEstimate.settle(5..24, 0.0, 10.0))
        assertEquals("all under the minimum 5", 3, PickupEstimate.settle(1..3, 5.0, 0.0))
        assertNull("crosses the minimum", PickupEstimate.settle(3..8, 5.0, 0.0))
    }

    private fun card(): FakeNode {
        fun row(top: Int) = Bounds(60, top, 1020, top + 80)
        val sheet = FakeNode(description = "ride_offer_screen_root", rect = Bounds(0, 1000, 1080, 2400), children = listOf(
            FakeNode(text = "يبعُد  دقائق", rect = row(1150)),
            FakeNode(text = "⃁ 18.40", rect = row(1560)),
            FakeNode(description = "ride_offer_icon_pickup", rect = Bounds(936, 1883, 1020, 1955)),
            FakeNode(text = "حي النرجس - طريق الملك سلمان, RNGA1234", rect = Bounds(0, 1882, 936, 1955)),
            FakeNode(description = "ride_offer_icon_dropoff", rect = Bounds(936, 2016, 1020, 2088)),
            FakeNode(text = "King Fahad Rd", rect = Bounds(519, 2015, 936, 2088)),
            FakeNode(description = "ride_offer_btn_accept", isClickable = true, rect = Bounds(60, 2136, 1020, 2280), children = listOf(
                FakeNode(text = "قبول العرض", rect = Bounds(400, 2167, 680, 2249))))))
        return FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(sheet))
    }

    private val tenMinutes = EngineConfig(timeEnabled = true, maxTime = 10)

    @Test fun a_near_pickup_is_decided_with_the_estimate() {
        val ride = RideApps.read(RideApp.JEENY, card(), 2400, tenMinutes, null, { 0L }, minutesSettled = true, pickupMinutes = { 0..4 })
        assertNotNull(ride)
        assertEquals(4, ride!!.minutes)
        assertEquals("estimate", ride.minutesSource)
        assertEquals(true, DecisionEngine.decide(ride, tenMinutes).accept)
    }

    @Test fun a_far_pickup_is_refused_and_an_unsure_one_waits() {
        val far = RideApps.read(RideApp.JEENY, card(), 2400, tenMinutes, null, { 0L }, minutesSettled = true, pickupMinutes = { 12..40 })
        assertEquals(12, far!!.minutes)
        assertEquals(false, DecisionEngine.decide(far, tenMinutes).accept)
        var miss: String? = null
        val unsure = RideApps.read(RideApp.JEENY, card(), 2400, tenMinutes, null, { 0L }, minutesSettled = true,
            onMiss = { r, d -> miss = "$r:$d" }, pickupMinutes = { 5..24 })
        assertNull(unsure)
        assertEquals("no_minutes:wait=number", miss)
        // No place for the pickup: the same wait as before.
        assertNull(RideApps.read(RideApp.JEENY, card(), 2400, tenMinutes, null, { 0L }, minutesSettled = true, pickupMinutes = { null }))
    }
}
