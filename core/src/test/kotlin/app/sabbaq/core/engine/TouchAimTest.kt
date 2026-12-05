package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * No coordinate touch lands outside the decided offer's accept control, and no offer is lost for it (owner 2026-11-19:
 * «المشكلة هي نقر غير موضه او في بطاقة غير بطاقة العرض … ولا تضيع بطاقة عرض … والاسرع ياخذ»).
 */
class TouchAimTest {
    private val screen = Bounds(0, 0, 1080, 2400)
    private val button = Bounds(60, 2136, 1020, 2280)

    @Test fun a_point_on_the_button_is_touched_where_it_is() {
        assertEquals(500 to 2200, TouchAim.aim(500, 2200, button, false, 7, 7, screen))
    }

    @Test fun a_card_that_moved_is_touched_at_its_button_now_and_not_lost() {
        assertEquals("the saved point is now on the map above the card", button.centerX to button.centerY,
            TouchAim.aim(540, 1700, button, false, 7, 7, screen))
    }

    @Test fun no_touch_on_another_offer_a_trip_or_a_screen_without_the_button() {
        assertNull("another offer replaced the decided one", TouchAim.aim(500, 2200, button, false, 7, 9, screen))
        assertNull("a trip screen", TouchAim.aim(500, 2200, button, true, 7, 7, screen))
        assertNull("no accept control on screen", TouchAim.aim(500, 2200, null, false, 7, 7, screen))
        assertNull("the button wholly off the screen", TouchAim.aim(500, 2200, Bounds(60, 2500, 1020, 2600), false, 7, 7, screen))
        assertEquals("the turbo's instant tap has no decided offer: any offer's accept", 500 to 2200, TouchAim.aim(500, 2200, button, false, 0, 9, screen))
    }

    private fun card(acceptDesc: String? = JeenyScreenReader.OFFER_ACCEPT) = FakeNode(rect = screen, children = listOf(
        FakeNode(text = "خرائط Google", isClickable = true, rect = screen),
        FakeNode(description = "ride_offer_screen_root", rect = Bounds(0, 997, 1080, 2400), children = listOf(
            FakeNode(text = "يبعُد 3 دقائق", rect = Bounds(210, 1146, 1080, 1281)),
            FakeNode(description = "ride_offer_btn_reject", isClickable = true, rect = Bounds(60, 1057, 210, 1207)),
            FakeNode(description = acceptDesc, isClickable = true, rect = button, children = listOf(
                FakeNode(text = "قبول العرض", rect = Bounds(401, 2167, 680, 2249)))),
        )),
    ))

    @Test fun the_fast_check_walks_only_what_is_under_the_point() {
        val policy = EnginePolicy.DEFAULT
        assertTrue("inside the accept control, beside its label", TouchAim.acceptAt(card(), 120, 2200, policy))
        assertTrue("on its label", TouchAim.acceptAt(card(), 500, 2200, policy))
        assertFalse("the reject button", TouchAim.acceptAt(card(), 100, 1100, policy))
        assertFalse("the minutes line", TouchAim.acceptAt(card(), 600, 1200, policy))
        assertFalse("the map above the card", TouchAim.acceptAt(card(), 540, 600, policy))
        assertTrue("the label alone names it when the control has no description", TouchAim.acceptAt(card(acceptDesc = null), 500, 2200, policy))
        assertFalse("beside the label of an undescribed control is not proven", TouchAim.acceptAt(card(acceptDesc = null), 120, 2200, policy))
    }
    /** Audit A1-03: Bolt's generic «button» id, a disabled control, or a covering layer. */
    @Test fun a_generic_button_or_a_disabled_one_takes_no_touch() {
        val policy = EnginePolicy.DEFAULT
        fun screenWith(control: FakeNode) = FakeNode(rect = screen, children = listOf(control))
        assertFalse("«go online» with the generic id", TouchAim.acceptAt(screenWith(
            FakeNode(viewId = "ee.mtakso.driver:id/button", text = "Go online", isClickable = true, rect = button)), 500, 2200, policy))
        assertTrue("the generic id with an accept word on its label", TouchAim.acceptAt(screenWith(
            FakeNode(viewId = "ee.mtakso.driver:id/button", isClickable = true, rect = button, children = listOf(
                FakeNode(text = "قبول", rect = button)))), 500, 2200, policy))
        assertFalse("a disabled accept control", TouchAim.acceptAt(screenWith(
            FakeNode(description = JeenyScreenReader.OFFER_ACCEPT, isEnabled = false, isClickable = true, rect = button)), 500, 2200, policy))
        assertTrue("under a transparent layer that covers it", TouchAim.acceptAt(FakeNode(rect = screen, children = listOf(
            FakeNode(description = JeenyScreenReader.OFFER_ACCEPT, isClickable = true, rect = button),
            FakeNode(rect = screen))), 500, 2200, policy))
        assertNull("an offer decided and a card read without identity", TouchAim.aim(500, 2200, button, false, 7, 0, screen))
        // Audit N-6: a direction mark is folded, and a rules line is no accept button.
        assertTrue(TouchAim.acceptAt(screenWith(FakeNode(text = "\u200Fقبول", isClickable = true, rect = button)), 500, 2200, policy))
        assertFalse(TouchAim.acceptAt(screenWith(FakeNode(text = "قبول الشروط", isClickable = true, rect = button)), 500, 2200, policy))
        assertFalse(TouchAim.acceptAt(screenWith(FakeNode(text = "Accept terms", isClickable = true, rect = button)), 500, 2200, policy))
    }
}
