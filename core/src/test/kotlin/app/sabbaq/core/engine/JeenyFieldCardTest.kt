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
        val ride = JeenyScreenReader(EngineConfig(destExcludeZonesEnabled = true)) { 0L }.read(root, 2400)!!
        assertEquals(4, ride.minutes)
        assertEquals("the ride-type chip is not the pickup", listOf("Al-Rehab - Abdullah Bin Al-Ashhab,", "Near 3253, Awwad Al Qabidi"), ride.addresses)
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

    /**
     * Owner's samples (2026-11-09): Jeddah «City Ride» with a national address code and a trailing comma, and
     * Khobar whose distance line also ends in «away» («683 m away») under a «25 mins» trip label on the map.
     */
    @Test
    fun english_saudi_cards_from_the_owner_samples() {
        fun read(vararg rows: FakeNode): ParsedRide {
            val accept = FakeNode(className = "android.widget.FrameLayout", isClickable = true, rect = Bounds(60, 2200, 1020, 2320),
                children = listOf(FakeNode(text = "Accept Offer", rect = Bounds(300, 2230, 780, 2290))))
            return JeenyScreenReader(EngineConfig(destExcludeZonesEnabled = true)) { 0L }.read(
                FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = rows.toList() + accept), 2400)!!
                .also { assertSame(accept, it.acceptNode) }
        }
        top = 900
        val jeddah = read(FakeNode(text = "1 mins", rect = Bounds(300, 260, 560, 320)),
            line("City Ride"), line(desc = "Close", clickable = true), line("1 mins away"), line("903 m"),
            line("You’ll earn"), line("⃁ 8.60"), line("Net earning after fees and VAT"),
            line("Al Manar District - الاجواد, JDJB3860"), line("عيادات المسواك الطبية، بجوار بنك الرياض،"))
        assertEquals(8.60, jeddah.price!!, 1e-9)
        assertEquals(1, jeddah.minutes)
        assertEquals(listOf("Al Manar District - الاجواد, JDJB3860", "عيادات المسواك الطبية، بجوار بنك الرياض،"), jeddah.addresses)
        assertTrue(DecisionEngine.decide(jeddah, EngineConfig(timeEnabled = true, maxTime = 5, priceEnabled = true, minPrice = 8.0)).accept)

        top = 900
        val khobar = read(FakeNode(text = "25 mins", rect = Bounds(460, 720, 680, 780)), FakeNode(text = "1 min", rect = Bounds(690, 1260, 860, 1320)),
            line(desc = "Close", clickable = true), line("1 min away"), line("683 m away"),
            line("You'll earn"), line("⃁ 16.53"), line("Net earning after fees and VAT"),
            line("King Khalid Branch Road, Al-Thuqbah"), line("King Saud Street 4289"))
        assertEquals(16.53, khobar.price!!, 1e-9)
        assertEquals("the card's «1 min away», not the map's «25 mins»", 1, khobar.minutes)
        assertEquals(listOf("King Khalid Branch Road, Al-Thuqbah", "King Saud Street 4289"), khobar.addresses)
    }

    /**
     * Owner's second set (Jeddah, 2026-11-09): «M cafe, Ash Shati» lost to the noise word «m », a national code first,
     * and destinations whose words merely contain a noise word («Al Yasmin», «Mina», «معرض») are still destinations.
     */
    @Test
    fun a_destination_that_contains_a_noise_word_is_still_read() {
        fun card(minutes: Int, fare: String, from: String, to: String): ParsedRide {
            top = 900
            val accept = FakeNode(className = "android.widget.FrameLayout", isClickable = true, rect = Bounds(60, 2200, 1020, 2320),
                children = listOf(FakeNode(text = "Accept Offer", rect = Bounds(300, 2230, 780, 2290))))
            val root = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(
                FakeNode(text = "50 mins", rect = Bounds(160, 460, 400, 520)), FakeNode(text = "mins", rect = Bounds(700, 260, 900, 320)),
                line("City Ride"), line(desc = "Close", clickable = true), line("$minutes mins away"), line("1.6 Km"),
                line("You’ll earn"), line(fare), line("Net earning after fees and VAT"), line(from), line(to), accept))
            return JeenyScreenReader(EngineConfig(destExcludeZonesEnabled = true)) { 0L }.read(root, 2400)!!
                .also { assertSame(accept, it.acceptNode); assertEquals(minutes, it.minutes) }
        }
        val cafe = card(4, "⃁ 19.02", "حي المروة - السهباء, JDMA8005", "M cafe, Ash Shati")
        assertEquals(19.02, cafe.price!!, 1e-9)
        assertEquals(listOf("حي المروة - السهباء, JDMA8005", "M cafe, Ash Shati"), cafe.addresses)
        assertEquals(listOf("As Safa District - Ishaq Al Rabih, 7765", "JERA2750, Al Andalus"),
            card(5, "⃁ 10.44", "As Safa District - Ishaq Al Rabih, 7765", "JERA2750, Al Andalus").addresses)
        for (to in listOf("Al Yasmin, Riyadh", "Mina, Makkah", "معرض السيارات، حي السلام", "Al Salam Mall, Jeddah"))
            assertEquals(to, card(3, "⃁ 12.00", "Al Rawdah", to).addresses.last())
    }

    /** Owner's sample (Riyadh, 2026-11-09): picking up a rider, «You’ll earn ⃁ 304.32»; a trip, not an offer. */
    @Test
    fun the_picking_up_screen_is_a_trip_not_an_offer() {
        top = 900
        val root = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "Navigate", isClickable = true, rect = Bounds(650, 1140, 1030, 1250)),
            line("Picking"), line("foras"), line("4.5"), line("You’ll earn"), line("⃁ 304.32"), line("طارق بن زياد As Salhiyah Riyadh"),
            FakeNode(text = "Arrived at Pickup Location", isClickable = true, rect = Bounds(60, 1960, 1020, 2090)),
            FakeNode(text = "Cancel Ride", isClickable = true, rect = Bounds(60, 2130, 1020, 2260))))
        val ride = JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400)
        assertTrue("no tap on a trip", ride?.acceptNode == null || ride.isActiveRide)
    }

    /** Owner's sample (Buraydah, 2026-11-09): offline with the wallet balance and «GO ONLINE»; nothing to tap. */
    @Test
    fun the_offline_home_screen_is_never_tapped() {
        top = 900
        val root = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "⃁ 587.81", rect = Bounds(300, 120, 700, 200)), FakeNode(text = "Off", rect = Bounds(900, 120, 1040, 200)),
            line("You're Now Offline"), line("The Jeeny service is unavailable here"), line("You're Offline"),
            FakeNode(text = "GO ONLINE", isClickable = true, rect = Bounds(820, 2060, 1040, 2260))))
        val ride = JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400)
        assertTrue("no offer, no tap", ride?.acceptNode == null)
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
