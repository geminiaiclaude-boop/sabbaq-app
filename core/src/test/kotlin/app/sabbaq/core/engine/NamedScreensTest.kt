package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Jeeny's named screens that are no offer (fleet samples 672, 676, 704, 717; owner 2026-12-04): the help centre with
 * «3 دقيقة» in a ticket, the messages with a trip's value, the incentives with a reward, were read as offers missing a
 * field and sent as missed. The offer over the home screen (sample 721) still reads.
 */
class NamedScreensTest {
    private fun row(top: Int) = Bounds(60, top, 1020, top + 80)
    private fun screen(vararg children: FakeNode) = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = children.toList())
    private fun read(root: FakeNode): Pair<ParsedRide?, String?> {
        val r = JeenyScreenReader(EngineConfig()) { 0L }
        return r.read(root, 2400) to r.lastMiss
    }

    @Test fun the_help_centre_is_no_offer() {
        val (ride, miss) = read(screen(FakeNode(description = "help_center_screen_submit", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "وصلت المواقع وانتظرة 3 دقيقة", rect = row(600)),
            FakeNode(text = "قيمة الرحلة 25.00 ر.س", rect = row(700)),
            FakeNode(text = "إرسال", isClickable = true, rect = row(2200))))))
        assertNull(ride)
        assertEquals("not_offer_screen", miss)
        assertEquals(ScreenClassifier.Kind.NOT_OFFER, ScreenClassifier.classify(ride, miss).kind)
    }

    @Test fun the_messages_and_incentives_are_no_offer() {
        for (name in listOf("messages_screen_root", "incentive_screen_root", "side_menu_screen_root", "home_screen_root")) {
            val (ride, miss) = read(screen(FakeNode(description = name, rect = Bounds(0, 0, 1080, 2400), children = listOf(
                FakeNode(text = "قيمة الرحلة: 19.22 ر.س", rect = row(500)),
                FakeNode(text = "10 دقائق", rect = row(600))))))
            assertNull(name, ride)
            assertEquals(name, "not_offer_screen", miss)
        }
    }

    @Test fun the_offer_over_the_home_screen_still_reads() {
        val sheet = FakeNode(description = "ride_offer_screen_root", rect = Bounds(0, 1000, 1080, 2400), children = listOf(
            FakeNode(text = "يبعُد 1 دقائق", rect = row(1150)),
            FakeNode(text = "⃁ 7.83", rect = row(1560)),
            FakeNode(description = "ride_offer_btn_accept", isClickable = true, rect = Bounds(60, 2136, 1020, 2280), children = listOf(
                FakeNode(text = "قبول العرض", rect = Bounds(400, 2167, 680, 2249))))))
        val (ride, _) = read(screen(FakeNode(description = "home_screen_root", rect = Bounds(0, 0, 1080, 2400), children = listOf(sheet))))
        assertNotNull(ride)
        assertEquals(7.83, ride!!.price!!, 0.001)
        assertEquals(1, ride.minutes)
    }

    @Test fun an_unnamed_screen_reads_as_before() {
        val (ride, _) = read(screen(
            FakeNode(text = "يبعُد 5 دقائق", rect = row(1300)),
            FakeNode(text = "25.00 ر.س", rect = row(1400)),
            FakeNode(text = "قبول", isClickable = true, rect = row(2200))))
        assertNotNull(ride)
    }
}
