package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Production telemetry of build 2.0.3-20261111.1324 (2026-11-11..13): unconfirmed taps that were accepted (C1, C2)
 * and a trip page counted as a missed offer (C3). Each test fails on the code before its fix.
 */
class ConfirmationFieldFixesTest {
    /** Audit H-1 (2026-11-24): Bolt's tap is closed by a new offer at once, and turbo's blind tap adopts its card. */
    @Test fun h1_bolt_and_petra_offers_after_a_tap_are_still_offers() {
        var now = 1_000_000L
        val accept = FakeNode(text = "Accept", isClickable = true, rect = Bounds(60, 2150, 1020, 2300))
        fun offer(price: Double) = ParsedRide(price = price, minutes = 4, acceptNode = accept, addressAmbiguous = true, clickX = 540, clickY = 2200, provider = "bolt")
        val flow = OfferFlow({ now })
        val outcomes = ArrayList<PendingOutcome>()
        assertTrue(flow.onFrame(offer(25.0), EngineConfig(), true, false, 5, now, { PostAcceptOutcome.Inconclusive }, isBolt = true) { outcomes += it } is FlowAction.Tap)
        now += 1_000
        // Another offer, refused by the driver's price limit: the first tap is over, not left pending six seconds.
        flow.onFrame(offer(5.0), EngineConfig(priceEnabled = true, minPrice = 10.0), true, false, 5, now, { PostAcceptOutcome.StillOffer }, isBolt = true) { outcomes += it }
        assertTrue(outcomes.toString(), outcomes.singleOrNull() is PendingOutcome.NewOfferAppeared)

        val turbo = EngineConfig(turboModeEnabled = true, clickX = 540, clickY = 2200)
        val flow2 = OfferFlow({ now })
        val got = ArrayList<PendingOutcome>()
        val blind = flow2.onTurboSignal(turbo, now, "bolt")!!
        now += 400
        val adopted = flow2.onFrame(offer(30.0), turbo, true, false, 5, now, { PostAcceptOutcome.StillOffer }, isBolt = true) { got += it }
        assertEquals("the blind tap's card is adopted, not tapped again", "turbo_adopted", (adopted as? FlowAction.Idle)?.reason)
        assertTrue(got.none { it.pending === blind })
    }

    /** C1: the confirmation is read on the ride app's window even when another app's window is the active one. */
    @Test fun c1_the_confirmation_reads_the_ride_app_window() {
        val ride = { p: String? -> p == RideApps.JEENY_PACKAGE }
        assertEquals(RideWindow.ACTIVE, RideWindow.pick(RideApps.JEENY_PACKAGE, emptyList(), ride))
        assertEquals(1, RideWindow.pick("com.whatsapp", listOf("com.android.systemui", RideApps.JEENY_PACKAGE), ride))
        assertNull(RideWindow.pick("com.whatsapp", listOf("com.android.systemui", null, "com.ubercab.driver"), ride))
        val host = (repoFile("client/src/main/java/app/sabbaq/service/engine/EngineHost.kt").readText() + "\n" + repoFile("client/src/main/java/app/sabbaq/service/engine/EngineHostRemote.kt").readText())
        val verify = host.substringAfter("private fun verifyActiveWindow").substringBefore("\n    }")
        assertTrue("the watchdog's last read looks behind the active window", "rideAppRoot(" in verify)
        assertTrue("so does the read while a tap waits", "if (flow.pending != null) rideAppRoot(cfg)" in host)
    }

    /**
     * The lock screen's offer (2026-11-18): Jeeny's floating offer activity above the lock screen or above another app is
     * in front though not the active window, so it is read and acted on; a ride-app window under another app's is not.
     */
    @Test fun the_offer_above_the_lock_screen_is_the_window_in_front() {
        val ride = { p: String? -> p == RideApps.JEENY_PACKAGE }
        val self = { p: String? -> p == "app.sabbaq.driver" }
        val W = RideWindow::Win
        // Locked: the status bar and the lock screen are system windows; Jeeny's activity is the topmost app.
        assertEquals(1, RideWindow.front(listOf(W("com.android.systemui", false), W(RideApps.JEENY_PACKAGE, true),
            W("com.android.systemui", false)), ride, self))
        // Over WhatsApp, with Sabbaq's floating control above everything.
        assertEquals(1, RideWindow.front(listOf(W("app.sabbaq.driver", true), W(RideApps.JEENY_PACKAGE, true), W("com.whatsapp", true)), ride, self))
        assertNull("another app in front", RideWindow.front(listOf(W("com.whatsapp", true), W(RideApps.JEENY_PACKAGE, true)), ride, self))
        assertNull("an app window that cannot be read may be anyone's", RideWindow.front(listOf(W(null, true), W(RideApps.JEENY_PACKAGE, true)), ride, self))
        assertNull("no ride app on screen", RideWindow.front(listOf(W("com.android.systemui", false)), ride, self))
    }

    /**
     * C1 security: a ride-app window behind another app's only confirms a trip; an offer read there is never acted on,
     * and screen coordinates are touched only while the ride app (or Sabbaq) is in front.
     */
    @Test fun c1_a_background_window_never_acts() {
        assertTrue(RideWindow.usable(fromBackground = false, isActiveRide = false))
        assertTrue(RideWindow.usable(fromBackground = true, isActiveRide = true))
        assertFalse("an offer behind another app is not actionable", RideWindow.usable(fromBackground = true, isActiveRide = false))
        val ride = { p: String? -> p == RideApps.JEENY_PACKAGE }
        assertTrue(RideWindow.mayTapAt(RideApps.JEENY_PACKAGE, ride))
        assertFalse(RideWindow.mayTapAt("com.whatsapp", ride))
        assertFalse(RideWindow.mayTapAt(null, ride))
        val host = (repoFile("client/src/main/java/app/sabbaq/service/engine/EngineHost.kt").readText() + "\n" + repoFile("client/src/main/java/app/sabbaq/service/engine/EngineHostRemote.kt").readText())
        assertTrue("the read drops a background offer", "if (!RideWindow.usable(fromBackground, parsed?.isActiveRide == true)) { parsed = null; miss = null }" in host)
        val gesture = host.substringAfter("private fun gestureAt").substringBefore("\n    }")
        assertTrue("every gesture checks the window in front", "if (!rideAppInFront()) return false" in gesture)
        assertTrue("the root touch too", host.split("RootShell.tap(").size - 1 == host.split("!rideAppInFront()) {").size - 1)
    }

    private var now = 100_000L
    private val accept = FakeNode(text = "قبول", isClickable = true, rect = Bounds(60, 2150, 1020, 2300))
    private fun offer(price: Double = 25.0) = ParsedRide(price = price, minutes = 4, acceptNode = accept, addressAmbiguous = true, clickX = 540, clickY = 2200)
    private val trip = ParsedRide(isActiveRide = true, provider = "jeeny")

    /** Taps an offer, lets the watchdog declare it disappeared, and returns the flow and the outcomes it reported. */
    private fun disappeared(): Pair<OfferFlow, MutableList<PendingOutcome>> {
        val flow = OfferFlow({ now })
        val outcomes = ArrayList<PendingOutcome>()
        val tap = flow.onFrame(offer(), EngineConfig(), true, false, 5, now, { PostAcceptOutcome.Inconclusive }) { outcomes += it } as FlowAction.Tap
        now += OfferFlow.WATCHDOG_MS
        flow.onWatchdog(tap.pending)?.let { outcomes += it }
        assertTrue(outcomes.last() is PendingOutcome.Disappeared)
        return flow to outcomes
    }

    private fun frame(flow: OfferFlow, parsed: ParsedRide?, outcomes: MutableList<PendingOutcome>) =
        flow.onFrame(parsed, EngineConfig(), true, false, 5, now, { PostAcceptOutcome.Inconclusive }) { outcomes += it }

    /** C2: the same ride app's trip screen within 30 s of «disappeared», no tap between: a late confirmation. */
    @Test fun c2_a_trip_screen_soon_after_disappeared_confirms_late() {
        val (flow, outcomes) = disappeared()
        now += 20_000
        frame(flow, trip, outcomes)
        val last = outcomes.last()
        assertTrue(last is PendingOutcome.Confirmed && last.late)
        frame(flow, trip, outcomes)
        assertEquals("confirmed once", 1, outcomes.count { it is PendingOutcome.Confirmed })
        assertTrue(Regex("^[a-z0-9_.:-]{1,48}$").matches(OfferFlow.LATE_TRIP_CONFIRMED))
    }

    @Test fun c2_never_late_for_another_app_another_tap_or_too_late() {
        disappeared().let { (flow, outcomes) ->
            now += 31_000
            frame(flow, trip, outcomes)
            assertEquals("after 30 s", 0, outcomes.count { it is PendingOutcome.Confirmed })
        }
        disappeared().let { (flow, outcomes) ->
            now += 5_000
            frame(flow, trip.copy(provider = "petra"), outcomes)
            assertEquals("another ride app", 0, outcomes.count { it is PendingOutcome.Confirmed })
        }
        disappeared().let { (flow, outcomes) ->
            now += 5_000
            frame(flow, offer(price = 40.0), outcomes) // another offer, tapped
            now += OfferFlow.WATCHDOG_MS
            flow.pending?.let { flow.onWatchdog(it) }
            outcomes.clear()
            now += 1_000
            frame(flow, trip, outcomes)
            assertTrue("only the later tap's own verdict may be confirmed late",
                outcomes.filterIsInstance<PendingOutcome.Confirmed>().all { it.pending.price == 40.0 })
        }
        disappeared().let { (flow, outcomes) ->
            now += 5_000
            val busy = EngineConfig(priceEnabled = true, minPrice = 100.0)
            flow.onFrame(offer(price = 30.0), busy, true, false, 5, now, { PostAcceptOutcome.Inconclusive }) { outcomes += it } // seen, not tapped
            now += 1_000
            frame(flow, trip, outcomes)
            assertEquals("another offer was on screen in between", 0, outcomes.count { it is PendingOutcome.Confirmed })
        }
    }

    /** The tapped card leaving the screen is read in part (no fare): it is no other offer, and the trip confirms late. */
    @Test fun c2_the_card_leaving_the_screen_keeps_the_late_confirmation() {
        val (flow, outcomes) = disappeared()
        now += 500
        frame(flow, ParsedRide(price = null, minutes = 4, acceptNode = accept, addressAmbiguous = true, clickX = 540, clickY = 2200), outcomes)
        now += 2_000
        frame(flow, trip, outcomes)
        val last = outcomes.last()
        assertTrue("the trip after the leaving card confirms the tap", last is PendingOutcome.Confirmed && last.late)
    }

    /** C3: Jeeny's in-trip «تفاصيل الطلب» page (route, «الاتجاهات», no accept) is no missed offer. */
    @Test fun c3_the_trip_details_page_is_not_an_offer() {
        fun row(top: Int) = Bounds(40, top, 1040, top + 90)
        val page = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "تفاصيل الطلب", rect = row(200)),
            FakeNode(text = "حي النرجس، الرياض", rect = row(900)),
            FakeNode(text = "12 دقيقة (5 كم)", rect = row(1000)),
            FakeNode(text = "طريق الملك فهد، الرياض", rect = row(1100)),
            FakeNode(text = "الاتجاهات", isClickable = true, rect = row(2100)),
        ))
        val reader = JeenyScreenReader(EngineConfig()) { 0L }
        assertNull(reader.read(page, 2400, minutesSettled = true))
        assertEquals("not_offer_screen", reader.lastMiss)
        // The same page without its title still counts by its directions control alone.
        val untitled = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = page.kids.drop(1))
        assertNull(reader.read(untitled, 2400, minutesSettled = true))
        assertEquals("not_offer_screen", reader.lastMiss)
    }
}
