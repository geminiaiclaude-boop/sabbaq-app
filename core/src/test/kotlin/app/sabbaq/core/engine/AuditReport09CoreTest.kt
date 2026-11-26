package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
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
}
