package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Jeeny offer card as it appears on a driver's phone in Saudi Arabia (October 2026): pickup
 * time and distance, net earnings under «ستربح» with the riyal sign (as a character or an icon),
 * two addresses, and «قبول العرض» inside a clickable frame. The old engine read it and never
 * tapped; the reference engine's reader must produce a tappable offer the default settings accept.
 */
class JeenyFieldCardTest {
    private var top = 900
    private fun line(text: String? = null, desc: String? = null, clickable: Boolean = false, children: List<FakeNode> = emptyList()) =
        FakeNode(text = text, description = desc, isClickable = clickable, rect = row(top).also { top += 100 }, children = children)

    private fun card(vararg fare: FakeNode, mapMarkers: Boolean = false): Pair<FakeNode, FakeNode> {
        val accept = FakeNode(className = "android.widget.FrameLayout", isClickable = true, rect = Bounds(60, 2200, 1020, 2320),
            children = listOf(FakeNode(text = "قبول العرض", rect = Bounds(300, 2230, 780, 2290))))
        val nodes = buildList {
            if (mapMarkers) { add(FakeNode(text = "4 دقائق", rect = row(300))); add(FakeNode(text = "2 دقائق", rect = row(400))) }
            add(line(desc = "إغلاق", clickable = true))
            add(line("مشوار داخل المدينة"))
            add(line("يبعُد 4 دقائق"))
            add(line("يبعُد 1.5كم"))
            add(line("ستربح"))
            addAll(fare)
            add(line("صافي الأرباح بعد الرسوم وضريبة القيمة المضافة"))
            add(line("Al-Rehab - Abdullah Bin Al-Ashhab,"))
            add(line("Near 3253, Awwad Al Qabidi"))
            add(accept)
        }
        return FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = nodes) to accept
    }

    private fun assertTapped(root: FakeNode, frame: FakeNode) {
        val ride = JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400)!!
        assertEquals(5.84, ride.price!!, 1e-9)
        assertSame("the clickable frame around «قبول العرض» is tapped", frame, ride.acceptNode)
        assertTrue(DecisionEngine.decide(ride, EngineConfig()).accept)
        assertTrue("minutes come from the first time line", ride.minutes == 4 || ride.minutes == 2)
    }

    @Test
    fun riyal_sign_as_a_character() {
        val (root, frame) = card(line("5.84 ⃁"))
        assertTapped(root, frame)
        assertEquals(4, JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400)!!.minutes)
    }

    @Test
    fun riyal_sign_drawn_as_an_icon_next_to_the_amount() {
        val (root, frame) = card(line("5.84"), line(desc = null))
        assertTapped(root, frame)
    }

    @Test
    fun map_time_labels_above_the_card() {
        // The reference engine takes the first time it meets in reading order, as it does on the road.
        val (root, frame) = card(line("5.84 ⃁"), mapMarkers = true)
        assertTapped(root, frame)
    }

    /** A drivers' group screenshot (Jeddah, 2026-11): the map labels the destination «17 mins» above the pickup «5 mins». */
    @Test
    fun the_pickup_time_on_the_card_wins_over_the_trip_time_on_the_map() {
        groupCard("17 mins", "5 mins", 5, "6.57 ⃁", 6.57, "أبي الفضائل العبادي, Al Fayha", "Amnah Bint Aby Mohamed")
        // A second screenshot (Jeddah, shared on X): «50 mins» at the destination, «4 mins» at the pickup.
        // Al-Kharj (TikTok): «74 mins» to Riyadh, and the map's «10 mins» even disagrees with the card's «يبعد 9 دقائق».
        groupCard("74 mins", "10 mins", 9, "60.42 ⃁", 60.42, "Mus'ab Ibn Umair, Al Salam", "الملك عبدالعزيز ابن عبدالرحمن سعود الفرعي ...RHDA")
        groupCard("50 mins", "4 mins", 4, "26.10 ⃁", 26.10, "صالح بن راشد، حي الاجاويد", "جدة موتور زون، Jeddah Saudi Arabia, District")
    }

    /** Amman (a video shared on Facebook, 2026): the currency leads the fare, the distance is in metres, no «ستربح». */
    @Test
    fun jordan_card_with_the_currency_before_the_fare_and_metres() {
        top = 900
        val accept = FakeNode(className = "android.widget.FrameLayout", isClickable = true, rect = Bounds(60, 2200, 1020, 2320),
            children = listOf(FakeNode(text = "قبول العرض", rect = Bounds(300, 2230, 780, 2290))))
        val root = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "Amman City Airport", rect = Bounds(200, 860, 520, 940)),
            line(desc = "إغلاق", clickable = true), line("إيكونومي"), line("يبعُد 1 دقائق"), line("يبعد 557م"),
            line("JOD 1.50"), line("Marka - Abbas Mirza Street, 2"), line("مطار ماركا عمان، Amman"), accept))
        val ride = JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400)!!
        assertEquals(1.50, ride.price!!, 1e-9)
        assertEquals(1, ride.minutes)
        assertSame(accept, ride.acceptNode)
        assertTrue(DecisionEngine.decide(ride, EngineConfig(priceEnabled = true, minPrice = 1.0, timeEnabled = true, maxTime = 5)).accept)
    }

    /** Amman in English (an AutoRide video, 2026): «21 mins away», a «1.6x» surge beside the fare, «Accept Offer». */
    @Test
    fun english_card_with_a_surge_beside_the_fare() {
        top = 900
        val accept = FakeNode(className = "android.widget.FrameLayout", isClickable = true, rect = Bounds(60, 2200, 1020, 2320),
            children = listOf(FakeNode(text = "Accept Offer", rect = Bounds(300, 2230, 780, 2290))))
        val root = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "45 mins", rect = Bounds(900, 640, 1060, 700)),
            line("Economy"), line(desc = "Close", clickable = true), line("21 mins away"), line("5.3 Km"),
            line("JOD 3.49"), line("1.6x"), line("Al Abdali - Ibn Fadlan"), line("Ash Shahid 99"), accept))
        val ride = JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400)!!
        assertEquals(3.49, ride.price!!, 1e-9)
        assertEquals("the card's «away» line, not a map label", 21, ride.minutes)
        assertSame(accept, ride.acceptNode)
    }

    /** Jeddah to Makkah in English (TikTok): a «Ride to Makkah» chip and an «earning after fees» line are not addresses. */
    @Test
    fun english_saudi_card_keeps_only_the_two_addresses() {
        top = 900
        val accept = FakeNode(className = "android.widget.FrameLayout", isClickable = true, rect = Bounds(60, 2200, 1020, 2320),
            children = listOf(FakeNode(text = "Accept Offer", rect = Bounds(300, 2230, 780, 2290))))
        val root = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            line("Ride to Makkah"), line(desc = "Close", clickable = true), line("3 mins away"), line("13 km"),
            line("You'll earn"), line("⃁ 74.33"), line("Net earning after fees and VAT"),
            line("Ar Rawdah - Ibn Abi Al Izz"), line("أسواق ومخابز العثيمي، Makkah Saudi"), accept))
        val zoned = EngineConfig(destExcludeZonesEnabled = true)
        val ride = JeenyScreenReader(zoned) { 0L }.read(root, 2400)!!
        assertEquals(74.33, ride.price!!, 1e-9)
        assertEquals(3, ride.minutes)
        assertEquals(listOf("Ar Rawdah - Ibn Abi Al Izz", "أسواق ومخابز العثيمي، Makkah Saudi"), ride.addresses)
        assertEquals("Ar Rawdah - Ibn Abi Al Izz", ride.pickup)
    }

    private fun groupCard(tripLabel: String, pickupLabel: String, pickup: Int, fare: String, value: Double, from: String, to: String) {
        top = 900
        val accept = FakeNode(className = "android.widget.FrameLayout", isClickable = true, rect = Bounds(60, 2200, 1020, 2320),
            children = listOf(FakeNode(text = "قبول العرض", rect = Bounds(300, 2230, 780, 2290))))
        val root = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = tripLabel, rect = Bounds(900, 640, 1060, 700)),
            FakeNode(text = pickupLabel, rect = Bounds(20, 820, 180, 880)),
            line(desc = "إغلاق", clickable = true), line("مشوار داخل المدينة"), line("يبعد $pickup دقائق"), line("يبعد 1.66 km"),
            line("ستربح"), line(fare), line("صافي الأرباح بعد الرسوم وضريبة القيمة المضافة"),
            line(from), line(to), accept))
        val ride = JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400)!!
        assertEquals(value, ride.price!!, 1e-9)
        assertEquals(pickup, ride.minutes)
        assertSame(accept, ride.acceptNode)
        assertTrue("a time limit of 10 minutes keeps this offer",
            DecisionEngine.decide(ride, EngineConfig(timeEnabled = true, maxTime = 10)).accept)
    }

    @Test
    fun a_driver_price_limit_above_the_fare_rejects_with_the_reference_reason() {
        val (root, _) = card(line("5.84 ⃁"))
        val ride = JeenyScreenReader(EngineConfig(minPrice = 10.0)) { 0L }.read(root, 2400)!!
        assertEquals("failed_price", DecisionEngine.decide(ride, EngineConfig(priceEnabled = true, minPrice = 10.0)).reason)
    }
}
