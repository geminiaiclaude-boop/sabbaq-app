package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The accept button Jeeny has not enabled yet ignores a tap (every «tap refused» sample, 4 of 4; owner 2026-12-04): the
 * card is an offer not drawn whole, read again, and tapped once Jeeny's redraw enables the button.
 */
class AcceptNotReadyTest {
    private fun card(enabled: Boolean, named: Boolean): FakeNode {
        fun row(top: Int) = Bounds(60, top, 1020, top + 80)
        val label = FakeNode(text = "قبول العرض", rect = Bounds(400, 2167, 680, 2249))
        val button = FakeNode(isClickable = true, isEnabled = enabled, rect = Bounds(60, 2136, 1020, 2280), children = listOf(
            if (named) FakeNode(description = "ride_offer_btn_accept", rect = Bounds(60, 2136, 1020, 2280), children = listOf(label)) else label))
        val body = listOf(FakeNode(text = "يبعُد 4 دقائق", rect = row(1150)), FakeNode(text = "⃁ 22.50", rect = row(1560)), button)
        val sheet = if (named) FakeNode(description = "ride_offer_screen_root", rect = Bounds(0, 1000, 1080, 2400), children = body)
            else FakeNode(rect = Bounds(0, 1000, 1080, 2400), children = body)
        return FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(sheet))
    }

    @Test fun a_disabled_button_is_not_tapped_and_the_card_is_read_again() {
        for (named in listOf(true, false)) {
            var miss: String? = null
            val ride = RideApps.read(RideApp.JEENY, card(enabled = false, named = named), 2400, EngineConfig(), null, { 0L },
                minutesSettled = true, onMiss = { r, d -> miss = "$r|$d" })
            assertNull("named=$named", ride)
            assertTrue("named=$named: $miss", miss!!.startsWith("no_accept|") && ",nr=1" in miss!!)
            val detail = miss!!.substringAfter('|')
            assertTrue("read again at once", PartialFrame.worthRereading("no_accept", detail))
            assertTrue("not «no offer»", !PartialFrame.notAnOffer("no_accept", detail))
        }
    }

    @Test fun the_enabled_button_is_the_offer() {
        for (named in listOf(true, false)) {
            val ride = RideApps.read(RideApp.JEENY, card(enabled = true, named = named), 2400, EngineConfig(), null, { 0L }, minutesSettled = true)
            assertNotNull("named=$named", ride?.acceptNode)
            assertEquals(4, ride!!.minutes)
        }
    }
}
