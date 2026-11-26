package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** Audit report 09 (the accept cycle and tapping): the engine items found true on the code of 2026-11-25. */
class AuditReport09CoreTest {
    /** P0-1: after turbo adopts its card, the same card's next frames need no verify walk of the whole tree. */
    @Test fun p01_an_adopted_card_is_not_verified_again_every_frame() {
        var now = 1_000_000L
        val accept = FakeNode(text = "Accept", isClickable = true, rect = Bounds(60, 2150, 1020, 2300))
        val card = ParsedRide(price = 30.0, minutes = 4, acceptNode = accept, addressAmbiguous = true, clickX = 540, clickY = 2200, provider = "bolt")
        val turbo = EngineConfig(turboModeEnabled = true, clickX = 540, clickY = 2200)
        val flow = OfferFlow({ now })
        flow.onTurboSignal(turbo, now, "bolt")!!
        var walks = 0
        val verify = { walks++; PostAcceptOutcome.StillOffer }
        now += 400
        flow.onFrame(card, turbo, true, false, 5, now, verify, isBolt = true) { }
        // Past the turbo window, still inside the confirmation window: the same card again, twice.
        now += 400
        flow.onFrame(card, turbo, true, false, 5, now, verify, isBolt = true) { }
        now += 100
        flow.onFrame(card, turbo, true, false, 5, now, verify, isBolt = true) { }
        assertEquals("no profile: the frame's own read answers, and an adopted card is not walked again", 0, walks)
    }

    /** P1-2: «working» needs the newest tap outcome to be a confirmed one, not one accept somewhere in the hour. */
    @Test fun p12_working_is_the_newest_outcome() {
        var now = 10_000_000L
        val funnel = AcceptanceFunnel { now }.apply { serviceConnected(true) }
        fun verdict() = AcceptanceFunnel.diagnose(funnel.snapshot(), now).code
        funnel.event(); funnel.offer(); funnel.tapped(); funnel.confirmed()
        now += 10 * 60_000L
        // Later offers, every tap unconfirmed: the one accept before them is no «working».
        repeat(3) { funnel.event(); funnel.offer(); funnel.tapped(); funnel.unconfirmed("disappeared"); now += 60_000L }
        assertEquals("tap_not_confirmed", verdict())
        funnel.tapped(); funnel.confirmed(); funnel.offer()
        assertEquals("working", verdict())
    }

    /** P1-5: the fare matters to the time bypass as to a fare condition: one rule for every path that waits for it. */
    @Test fun p15_the_time_bypass_needs_the_fare() {
        assertEquals(false, FramePlan.fareMatters(EngineConfig(timeEnabled = true, maxTime = 5)))
        assertEquals(true, FramePlan.fareMatters(EngineConfig(timeEnabled = true, maxTime = 5, bypassTimeEnabled = true, bypassTimePrice = 40.0)))
        assertEquals(true, FramePlan.fareMatters(EngineConfig(priceEnabled = true, minPrice = 10.0)))
    }

    /** P1-6: a «navigate» line with no control over it is passed; the map button after it is the one found. */
    @Test fun p16_the_map_control_is_a_control() {
        val line = FakeNode(text = "Navigate to the pickup point")
        val button = FakeNode(isClickable = true, children = listOf(FakeNode(text = "Navigate")))
        assertSame(button, DirectionsButton.find(FakeNode(children = listOf(line, button)), RideApp.JEENY))
        assertEquals(null, DirectionsButton.find(FakeNode(children = listOf(line)), RideApp.JEENY))
    }

    /** P1-6: only Jeeny's menu tap marks the menu opened; the end-call or busy taps do not. */
    @Test fun p16_only_the_menu_tap_opens_the_menu() {
        val menu = FakeNode(description = "arrow icon", isClickable = true)
        val step = TripMode.jeenyStep(FakeNode(children = listOf(FakeNode(text = "أنت متاح الآن"), menu)), menuOpened = false) as TripStep.Tap
        assertSame(menu, step.node)
        assertEquals(true, step.menu)
        val end = FakeNode(text = "إنهاء الاتصال", isClickable = true)
        assertEquals(false, (TripMode.jeenyStep(FakeNode(children = listOf(end)), menuOpened = false) as TripStep.Tap).menu)
    }
}
