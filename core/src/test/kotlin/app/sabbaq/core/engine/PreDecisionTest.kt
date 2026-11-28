package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit 09 P1-1: the zone wait's decision is the flow's for that very read and conditions only; the warm-up decides too. */
class PreDecisionTest {
    private fun offer(price: Double = 20.0) = ParsedRide(
        price = price, minutes = 4, acceptNode = FakeNode(text = "قبول", rect = Bounds(0, 0, 10, 10)),
        addressAmbiguous = true, clickX = 540, clickY = 2200, acceptViewId = "a", priceViewId = "p", timeViewId = "t",
    )

    @Test fun the_same_read_and_conditions_only() {
        val ride = offer()
        val cfg = EngineConfig(priceEnabled = true, minPrice = 30.0)
        val made = DecisionEngine.decide(ride, cfg)
        val pre = PreDecision(ride, cfg, false, made)
        assertSame(made, pre.decisionFor(ride, cfg, false))
        assertSame("equal conditions", made, pre.decisionFor(ride, cfg.copy(), false))
        assertNull("another read of the same offer", pre.decisionFor(offer(), cfg, false))
        assertNull("conditions changed meanwhile", pre.decisionFor(ride, cfg.copy(minPrice = 10.0), false))
        assertNull("another app", pre.decisionFor(ride, cfg, true))
    }

    @Test fun the_flow_takes_it_and_decides_anew_otherwise() {
        val ride = offer()
        val cfg = EngineConfig(priceEnabled = true, minPrice = 30.0)
        // A decision that says the opposite of what the flow would: taken only when it is for this read.
        val opposite = DecisionEngine.decide(ride, EngineConfig())
        assertTrue(opposite.accept)
        val flow = OfferFlow({ 100_000L })
        val taken = flow.onFrame(ride, cfg, fromRoot = true, isJeeny = true, parseMs = 10, frameDetectedMs = 0,
            verify = { PostAcceptOutcome.Inconclusive }, onPendingOutcome = {}, decided = PreDecision(ride, cfg, false, opposite))
        assertTrue("the decision made for this read is used", taken is FlowAction.Tap)
        val fresh = OfferFlow({ 100_000L }).onFrame(offer(), cfg, fromRoot = true, isJeeny = true, parseMs = 10, frameDetectedMs = 0,
            verify = { PostAcceptOutcome.Inconclusive }, onPendingOutcome = {}, decided = PreDecision(ride, cfg, false, opposite))
        assertTrue("another read is decided anew: below the price", fresh is FlowAction.Rejected)
    }

    @Test fun the_warm_up_still_reads_every_screen() {
        assertEquals(12, ReaderWarmup.run(EngineConfig(targetApp = TargetApp.BOTH)))
    }
}
