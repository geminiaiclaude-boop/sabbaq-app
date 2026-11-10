package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NewerScreensTest {
    private fun row(top: Int, left: Int = 40) = Bounds(left, top, left + 300, top + 60)
    private fun rootOf(vararg kids: FakeNode) = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = kids.toList())

    // Petra's card with point rows.
    private fun petraCard(accept: FakeNode = FakeNode(text = "قبول", viewId = "x:id/accept_button", isClickable = true, rect = row(2200))) = rootOf(
        FakeNode(text = "6.50 د.أ", viewId = "x:id/estimated_trip_price", rect = row(1200)),
        FakeNode(viewId = "x:id/accept_reject_layout", rect = row(1250)),
        FakeNode(text = "نقطة الإنطلاق", viewId = "x:id/point_label", rect = row(1300)),
        FakeNode(text = "5 دقائق", viewId = "x:id/point_subtitle", rect = row(1370)),
        FakeNode(text = "نقطة الوصول", viewId = "x:id/point_label", rect = row(1500)),
        FakeNode(text = "شارع الجامعة، عمان", viewId = "x:id/point_subtitle", rect = row(1570)),
        accept,
    )

    @Test fun petra_new_card_is_an_offer_not_a_trip() {
        val button = FakeNode(text = "قبول", viewId = "x:id/accept_button", isClickable = true, rect = row(2200))
        val ride = PetraScreenReader().read(petraCard(button), 2400)
        assertNotNull(ride)
        assertFalse(ride!!.isActiveRide)
        assertSame(button, ride.acceptNode)
        assertEquals(6.5, ride.price!!, 0.001)
        assertEquals(5, ride.minutes)
        assertEquals("شارع الجامعة، عمان", ride.destination)
    }

    @Test fun petra_running_trip_with_the_same_word_stays_a_trip() {
        val trip = rootOf(FakeNode(text = "نقطة الإنطلاق", rect = row(1300)), FakeNode(text = "إلغاء الرحلة", rect = row(2000)))
        assertTrue(PetraScreenReader().read(trip, 2400)!!.isActiveRide)
        val byId = rootOf(FakeNode(text = "علي", viewId = "x:id/rider_name", rect = row(1300)), FakeNode(viewId = "x:id/accept_reject_layout", rect = row(1400)))
        assertTrue("an id of a running trip always wins", PetraScreenReader().read(byId, 2400)!!.isActiveRide)
    }

    // Bolt's newer screens.
    private val boltAccept get() = FakeNode(text = "قبول", isClickable = true, rect = row(2200))

    @Test fun bolt_fare_and_minutes_in_separate_nodes() {
        val ride = BoltScreenReader(EngineConfig()).read(rootOf(
            FakeNode(text = "15.50", rect = row(1000, 40)), FakeNode(text = "ر.س", rect = row(1004, 400)),
            FakeNode(text = "4", rect = row(1100, 40)), FakeNode(text = "دقائق", rect = row(1102, 400)),
            FakeNode(text = "حي الملقا، الرياض", rect = row(1300)), boltAccept), 2400)
        assertEquals(15.5, ride!!.price!!, 0.001)
        assertEquals(4, ride.minutes)
    }

    @Test fun bolt_new_riyal_sign_and_net_fare() {
        fun fare(text: String) = BoltScreenReader(EngineConfig()).read(rootOf(FakeNode(text = text, rect = row(1000)), FakeNode(text = "4 دقائق", rect = row(1100)), boltAccept), 2400)!!.price
        assertEquals(22.0, fare("⃁ 22")!!, 0.001)
        assertEquals(18.25, fare("18.25 SR")!!, 0.001)
        assertEquals(30.5, fare("صافي 30.50")!!, 0.001)
    }

    @Test fun bolt_trip_length_is_not_the_pickup_time() {
        val ride = BoltScreenReader(EngineConfig()).read(rootOf(
            FakeNode(text = "20 ر.س", rect = row(1000)),
            FakeNode(text = "مدة الرحلة", rect = row(1100, 400)), FakeNode(text = "25 دقيقة", rect = row(1104, 40)),
            FakeNode(text = "6 دقائق", rect = row(1300)), boltAccept), 2400)
        assertEquals(6, ride!!.minutes)
    }

    private fun unlabelled(vararg extra: FakeNode) = rootOf(
        FakeNode(text = "صافي 20", rect = row(1000)), FakeNode(text = "4 دقائق", rect = row(1100)), FakeNode(text = "12 دقيقة", rect = row(1300)),
        FakeNode(text = "رفض", isClickable = true, rect = row(1500)), *extra)

    @Test fun bolt_unlabelled_bottom_bar_is_used_only_with_full_evidence() {
        val bar = FakeNode(isClickable = true, rect = Bounds(40, 2100, 1040, 2260))
        assertSame(bar, BoltScreenReader(EngineConfig()).read(unlabelled(bar), 2400)!!.acceptNode)
        val point = BoltScreenReader(EngineConfig()).read(unlabelled(), 2400)!!
        assertTrue("no bar: a touch at the bottom centre", point.acceptNode is PointTarget)
        assertFalse(point.acceptNode!!.click())
        assertEquals(540, point.clickX)
        val thin = rootOf(FakeNode(text = "صافي 20", rect = row(1000)), FakeNode(text = "4 دقائق", rect = row(1100)), FakeNode(text = "رفض", rect = row(1500)))
        assertNull("one time line is no evidence", BoltScreenReader(EngineConfig()).read(thin, 2400))
    }

    @Test fun bolt_remote_switch_turns_the_blind_touch_off() {
        val off = EngineConfig(policy = EnginePolicy.parse(kotlinx.serialization.json.Json.parseToJsonElement("""{"version":1,"body":{"schema":1,"switches":{"beside_reject_fallback":false}}}""") as kotlinx.serialization.json.JsonObject).getOrThrow())
        assertNull(BoltScreenReader(off).read(unlabelled(), 2400))
    }

    // Jeeny.
    @Test fun spatial_fare_prefers_the_number_beside_the_currency() {
        val spots = listOf(SplitFare.Spot(100, 1000, 7.0), SplitFare.Spot(100, 1500, 25.0))
        assertEquals(25.0, SplitFare.nearest(spots, listOf(SplitFare.Spot(300, 1510)), emptyList(), 2400)!!, 0.001)
        assertEquals("«ستربح» when no currency view is near", 7.0, SplitFare.nearest(spots, emptyList(), listOf(SplitFare.Spot(300, 1040)), 2400)!!, 0.001)
        assertNull("nothing near", SplitFare.nearest(spots, listOf(SplitFare.Spot(300, 100)), emptyList(), 2400))
    }

    private fun jeeny(vararg kids: FakeNode) = JeenyScreenReader(EngineConfig(minPrice = 5.0, priceEnabled = true)) { 0L }.read(rootOf(*kids), 2400, minutesSettled = true)
    private val jeenyAccept get() = FakeNode(text = "قبول", isClickable = true, rect = row(2200))

    @Test fun jeeny_reader_takes_the_number_beside_the_split_currency() {
        val ride = jeeny(FakeNode(text = "4 دقائق", rect = row(1000)), FakeNode(text = "3.25", rect = row(1100)),
            FakeNode(text = "ر.س", rect = row(1600, 400)), FakeNode(text = "25", rect = row(1600, 40)), jeenyAccept)
        assertEquals(25.0, ride!!.price!!, 0.001)
    }

    @Test fun jeeny_reader_reads_minutes_said_in_words() {
        val ride = jeeny(FakeNode(text = "نصف دقيقة", rect = row(1000)), FakeNode(text = "25.50 ر.س", rect = row(1100)), jeenyAccept)
        assertEquals(1, ride!!.minutes)
    }

    @Test fun vague_address_keeps_its_city() {
        assertEquals(listOf("حي النرجس، الرياض", "قرب المسجد الكبير, عمان"), SplitAddress.join(listOf("حي النرجس، الرياض", "قرب المسجد الكبير", "عمان")))
        assertEquals("a real next address stays apart", listOf("near the mall", "شارع الملك فهد"), SplitAddress.join(listOf("near the mall", "شارع الملك فهد")))
        assertEquals("already has a city", listOf("قرب المسجد، جدة", "عمان"), SplitAddress.join(listOf("قرب المسجد، جدة", "عمان")))
    }
}
