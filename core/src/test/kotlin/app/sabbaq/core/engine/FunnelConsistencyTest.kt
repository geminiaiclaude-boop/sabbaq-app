package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The driver's funnel adds up and a tap that did not take is not an offer lost (owner 2026-11-19: «عدم تناسق في الأرقام»،
 * «قد تكون مشكلة حقيقية في ضياع الطلب»). Field facts: one driver 406 seen against 416 decided, another 354 against 337;
 * a tapped offer declared «disappeared» while its card with «قبول العرض» was still on screen, and never tapped again.
 */
class FunnelConsistencyTest {
    private var now = 100_000L
    private val accept = FakeNode(text = "قبول", isClickable = true, rect = Bounds(60, 2150, 1020, 2300))
    private fun offer(price: Double? = 25.0, minutes: Int? = 4, x: Int = 540, destination: String? = null) =
        ParsedRide(price = price, minutes = minutes, acceptNode = accept, destination = destination, addressAmbiguous = destination == null,
            clickX = x, clickY = 2200)

    @Test fun one_offer_counts_once_while_its_card_slides_and_fills() {
        val ledger = OfferLedger()
        val closed = ArrayList<OfferLedger.Closed>()
        assertTrue("the first frame is a new offer", ledger.seen(offer(price = null, x = 900), now, closed::add))
        assertFalse("the button moved while the card slid in", ledger.seen(offer(x = 700), now + 80, closed::add))
        assertFalse("the destination arrived", ledger.seen(offer(destination = "Olaya"), now + 300, closed::add))
        assertTrue("another fare is another offer", ledger.seen(offer(price = 31.0), now + 400, closed::add))
        assertEquals(2, ledger.open())
    }

    @Test fun seen_is_matched_plus_turned_down_plus_undecided() {
        val ledger = OfferLedger()
        val closed = ArrayList<OfferLedger.Closed>()
        var seen = 0
        fun count(new: Boolean) { if (new) seen++ }
        count(ledger.seen(offer(price = 10.0), now, closed::add))
        repeat(5) { count(ledger.rejected(offer(price = 10.0), "failed_price", "failed_price.p-lo-50-cur", now + it * 200L, closed::add)) }
        count(ledger.seen(offer(price = 40.0), now + 2_000, closed::add))
        val match = ledger.matched(offer(price = 40.0), now + 2_100, closed::add)
        assertTrue(match.first)
        assertFalse("a second tap of the same offer is no second match", ledger.matched(offer(price = 40.0), now + 9_000, closed::add).first)
        count(ledger.seen(offer(price = 55.0), now + 9_500, closed::add))
        // Turned down then matched (its destination arrived): matched only.
        count(ledger.rejected(offer(price = 70.0), "dest_excluded", "dest_excluded", now + 10_000, closed::add))
        ledger.matched(offer(price = 70.0), now + 10_400, closed::add)
        ledger.flush(now + 200_000, closed = closed::add)
        assertEquals(4, seen)
        assertEquals(4, closed.size)
        val rejected = closed.count { it.decision == OfferLedger.Decision.REJECTED }
        val matched = closed.count { it.decision == OfferLedger.Decision.MATCHED }
        val undecided = closed.count { it.decision == OfferLedger.Decision.NONE }
        assertEquals(listOf(1, 2, 1), listOf(rejected, matched, undecided))
        assertEquals(seen, rejected + matched + undecided)
        assertEquals("the first turn-down's reason is kept", "failed_price.p-lo-50-cur", closed.first { it.decision == OfferLedger.Decision.REJECTED }.rejectTelemetry)
    }

    @Test fun an_offer_is_closed_by_time_by_a_trip_or_by_room() {
        val ledger = OfferLedger(capacity = 2)
        val closed = ArrayList<OfferLedger.Closed>()
        ledger.seen(offer(price = 1.0), now, closed::add)
        ledger.seen(offer(price = 2.0), now, closed::add)
        ledger.seen(offer(price = 3.0), now, closed::add)
        assertEquals("the oldest is pushed out", 1, closed.size)
        ledger.seen(offer(price = 4.0), now + OfferLedger.SAME_OFFER_MS + 1, closed::add)
        assertEquals("the others aged out", 3, closed.size)
        ledger.flush(now + OfferLedger.SAME_OFFER_MS + 2, all = true, closed = closed::add)
        assertEquals(4, closed.size)
        assertEquals(0, ledger.open())
    }

    @Test fun a_tap_that_did_not_take_with_the_card_still_shown_taps_it_again() {
        val flow = OfferFlow({ now })
        val outcomes = ArrayList<PendingOutcome>()
        val first = flow.onFrame(offer(), EngineConfig(), true, false, 5, now, { PostAcceptOutcome.Inconclusive }) { outcomes += it } as FlowAction.Tap
        now += OfferFlow.WATCHDOG_MS
        flow.onWatchdog(first.pending) { PostAcceptOutcome.StillOffer }?.let { outcomes += it }
        assertTrue("not «disappeared»: the tap did not take", outcomes.single() is PendingOutcome.ConfirmationTimeout)
        now += 50
        val again = flow.onFrame(offer(), EngineConfig(), true, false, 5, now, { PostAcceptOutcome.StillOffer }) { outcomes += it }
        assertTrue("the same offer is tapped again while it can be taken", again is FlowAction.Tap)
    }

    private val earlyRetake = EnginePolicy.parse(kotlinx.serialization.json.Json.parseToJsonElement(
        """{"version":4,"body":{"schema":12,"timing":{"retake_after_ms":1500}}}""") as kotlinx.serialization.json.JsonObject).getOrThrow()

    @Test fun no_early_retake_unless_the_policy_turns_it_on() {
        assertEquals("off by default: no tap whose need is not proven", 0L, EnginePolicy.DEFAULT.timing.retakeAfterMs)
        val flow = OfferFlow({ now })
        fun frame() = flow.onFrame(offer(), EngineConfig(), true, false, 5, now, { PostAcceptOutcome.StillOffer }) { }
        assertTrue(frame() is FlowAction.Tap)
        now += 3_000
        assertFalse("the card still in front 3 s later is not tapped again", frame() is FlowAction.Tap)
    }

    @Test fun a_card_still_in_front_after_a_tap_is_tapped_again_early_and_boundedly() {
        val flow = OfferFlow({ now })
        val outcomes = ArrayList<PendingOutcome>()
        val cfg = EngineConfig(policy = earlyRetake)
        fun frame() = flow.onFrame(offer(), cfg, true, false, 5, now, { PostAcceptOutcome.StillOffer }) { outcomes += it }
        assertTrue(frame() is FlowAction.Tap)
        now += 500
        assertFalse("too early: the card may still be leaving", frame() is FlowAction.Tap)
        now += 1_500L
        assertTrue("still in front: tapped again", frame() is FlowAction.Tap)
        assertTrue(outcomes.last() is PendingOutcome.ConfirmationTimeout)
        now += 1_500L + 10
        assertTrue("a second time", frame() is FlowAction.Tap)
        now += 1_500L + 10
        assertFalse("never more than timing.retakes", frame() is FlowAction.Tap)
        assertEquals(2, outcomes.count { it is PendingOutcome.ConfirmationTimeout })
    }

    @Test fun the_retake_follows_the_policy_and_zero_turns_it_off() {
        val off = EnginePolicy.parse(kotlinx.serialization.json.Json.parseToJsonElement(
            """{"version":4,"body":{"schema":12,"timing":{"retake_after_ms":0}}}""").let { it as kotlinx.serialization.json.JsonObject }).getOrThrow()
        val flow = OfferFlow({ now })
        val cfg = EngineConfig(policy = off)
        fun frame() = flow.onFrame(offer(), cfg, true, false, 5, now, { PostAcceptOutcome.StillOffer }) { }
        assertTrue(frame() is FlowAction.Tap)
        now += 3_000
        assertFalse("off: waits for the confirmation window as before", frame() is FlowAction.Tap)
    }

    @Test fun a_tap_whose_card_is_gone_is_still_disappeared() {
        val flow = OfferFlow({ now })
        val tap = flow.onFrame(offer(), EngineConfig(), true, false, 5, now, { PostAcceptOutcome.Inconclusive }) { } as FlowAction.Tap
        now += OfferFlow.WATCHDOG_MS
        assertTrue(flow.onWatchdog(tap.pending) { PostAcceptOutcome.Inconclusive } is PendingOutcome.Disappeared)
    }
}
