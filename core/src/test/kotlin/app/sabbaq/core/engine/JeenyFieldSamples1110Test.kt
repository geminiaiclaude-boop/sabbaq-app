package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The owner's field screenshots of 2026-11-10: two English Jeeny offer cards (Jeddah and Riyadh) under a map whose
 * destination label («17 mins», «42 mins») comes before the card's «away» line (the map's street and place names are
 * drawn in its tiles and never reach the accessibility tree; its time labels do), and two Arabic trip screens (one with
 * a «1.7x» surge beside the earning, one under Bolt's floating bubble) that must stay trips, never offers.
 */
class JeenyFieldSamples1110Test {
    private var top = 1100
    private fun line(text: String? = null, desc: String? = null, clickable: Boolean = false) =
        FakeNode(text = text, description = desc, isClickable = clickable, rect = row(top).also { top += 90 })

    private fun acceptOffer() = FakeNode(className = "android.widget.FrameLayout", isClickable = true, rect = Bounds(60, 2200, 1020, 2320),
        children = listOf(FakeNode(text = "Accept Offer", rect = Bounds(300, 2230, 780, 2290))))

    private fun offer(mapTrip: String, mapPickup: String, away: String, metres: String, fare: String,
                      pickup: String, destination: String): Pair<FakeNode, FakeNode> {
        top = 1100
        val accept = acceptOffer()
        val nodes = buildList {
            add(FakeNode(text = mapTrip, rect = Bounds(180, 300, 400, 360)))
            add(FakeNode(text = mapPickup, rect = Bounds(700, 420, 900, 480)))
            add(line("City Ride")); add(line(desc = "Close", clickable = true))
            add(line(away)); add(line(metres))
            add(line("You’ll earn")); add(line(fare)); add(line("Net earning after fees and VAT"))
            add(line(pickup)); add(line(destination))
            add(accept)
        }
        return FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = nodes) to accept
    }

    private fun assertOffer(root: FakeNode, accept: FakeNode, price: Double, minutes: Int, addresses: List<String>) {
        val ride = JeenyScreenReader(EngineConfig(destExcludeZonesEnabled = true)) { 0L }.read(root, 2400)
        assertNotNull(ride); ride!!
        assertFalse(ride.isActiveRide)
        assertEquals(price, ride.price!!, 1e-9)
        assertEquals("the card's «away» line, not the map's trip label", minutes, ride.minutes)
        assertEquals(addresses, ride.addresses)
        assertSame("«Accept Offer» inside its clickable frame", accept, ride.acceptNode)
        assertTrue(DecisionEngine.decide(ride, EngineConfig(priceEnabled = true, minPrice = 5.0, timeEnabled = true, maxTime = 5)).accept)
    }

    /** Jeddah: «17 mins» to the Corniche on the map, «1 mins away» and 329 m on the card, ⃁ 9.88. */
    @Test fun jeddah_english_card() {
        val (root, accept) = offer("17 mins", "1 mins",
            "1 mins away", "329 m", "⃁ 9.88", "As Salamah District - Near JESB3550,", "Near 2400, Al Kurnaysh Branch Road")
        assertOffer(root, accept, 9.88, 1, listOf("As Salamah District - Near JESB3550,", "Near 2400, Al Kurnaysh Branch Road"))
    }

    /** Riyadh: «42 mins» to Qurtubah on the map, «2 mins away» and 630 m on the card, ⃁ 15.13. */
    @Test fun riyadh_english_card() {
        val (root, accept) = offer("42 mins", "2 mins",
            "2 mins away", "630 m", "⃁ 15.13", "An Nasim Al Gharbi - Al-Imam Ahmad", "Eastern Ring Branch Rd")
        assertOffer(root, accept, 15.13, 2, listOf("An Nasim Al Gharbi - Al-Imam Ahmad", "Eastern Ring Branch Rd"))
    }

    private fun trip(vararg lines: FakeNode): FakeNode {
        val nodes = listOf(FakeNode(text = "عرض الاتجاهات", isClickable = true, rect = Bounds(30, 900, 300, 980))) + lines
        return FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = nodes)
    }

    private fun assertTrip(root: FakeNode) {
        val ride = JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400)
        assertNotNull(ride); ride!!
        assertTrue("a trip screen is a trip", ride.isActiveRide)
        assertEquals("nothing to tap on a trip", null, ride.acceptNode)
    }

    /** Jeddah, on the trip: «التوصيل», the rider, «1.7x» beside «ستربح ⃁ 11.94», and «إنهاء المشوار». */
    @Test fun trip_with_a_surge_is_a_trip() {
        top = 1100
        assertTrip(trip(line("التوصيل"), line("Ghada"), line("5.0"), line("1.7x"), line("ستربح"), line("⃁ 11.94"), line("المعادي"),
            FakeNode(text = "إنهاء المشوار", isClickable = true, rect = Bounds(40, 2150, 1040, 2260))))
    }

    /** Makkah, driving to the pickup under Bolt's bubble (another app's window): «وصلت إلى نقطة الانطلاق», still disabled. */
    @Test fun way_to_the_pickup_is_a_trip() {
        top = 1100
        assertTrip(trip(line("نقطة الانطلاق"), line("hajer"), line("٥,٠"), line("ستربح"), line("⃁ 9.89"), line("23 الضيافة Al Diyafah Makkah"),
            FakeNode(text = "وصلت إلى نقطة الانطلاق", isClickable = false, isEnabled = false, rect = Bounds(40, 2150, 1040, 2260))))
    }
}
