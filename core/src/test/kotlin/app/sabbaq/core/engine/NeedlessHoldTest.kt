package app.sabbaq.core.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Faster taps without a worse decision (owner 2026-11-19): a fare or destination wait that cannot change the decision
 * is skipped, every wait an offer took travels with its tap, and the rule is a schema-12 switch that older phones and
 * engine packages never see.
 */
class NeedlessHoldTest {
    private val button = FakeNode(text = "قبول", isClickable = true)
    private fun offer(price: Double? = null, minutes: Int? = 5, ambiguous: Boolean = false) =
        ParsedRide(price = price, minutes = minutes, acceptNode = button, addressAmbiguous = ambiguous)

    private val priceAndTime = EngineConfig(priceEnabled = true, minPrice = 20.0, timeEnabled = true, maxTime = 8)
    private fun policy(json: String) = EnginePolicy.parse(Json.parseToJsonElement(json).jsonObject).getOrThrow()
    private val waitsAsBefore = policy("""{"version":3,"body":{"schema":12,"decision":{"skip_needless_holds":false}}}""")

    @Test fun a_fare_that_cannot_lift_a_time_rejection_is_not_waited_for() {
        val far = offer(minutes = 14)
        assertEquals("before: the fare was waited for", PartialFrame.PRICE_HOLD_MS,
            FramePlan.holdMs(far, priceAndTime.copy(policy = waitsAsBefore), 0L, 0, false))
        assertEquals("under «and» the time already turned it down", 0L, FramePlan.holdMs(far, priceAndTime, 0L, 0, false))
        assertEquals("the decision is the one the wait reaches", DecisionEngine.conditions(far.copy(price = 25.0), priceAndTime).accept,
            DecisionEngine.conditions(far, priceAndTime).accept)
    }

    @Test fun a_fare_that_can_turn_the_decision_is_still_waited_for() {
        assertEquals("a fare below the minimum would reject it", PartialFrame.PRICE_HOLD_MS, FramePlan.holdMs(offer(minutes = 5), priceAndTime, 0L, 0, false))
        val either = priceAndTime.copy(logicMode = LogicMode.OR)
        assertEquals("under «or» a fare can lift the time", PartialFrame.PRICE_HOLD_MS, FramePlan.holdMs(offer(minutes = 14), either, 0L, 0, false))
        val bypass = EngineConfig(priceEnabled = true, maxPrice = 100.0, timeEnabled = true, maxTime = 8, bypassTimeEnabled = true, bypassTimePrice = 40.0)
        assertEquals("the time bypass is a fare that matters", PartialFrame.PRICE_HOLD_MS, FramePlan.holdMs(offer(minutes = 14), bypass, 0L, 0, false))
    }

    @Test fun a_destination_after_the_conditions_turned_the_offer_down_is_not_waited_for() {
        val avoid = priceAndTime.copy(destHomeMode = DestinationMode.EXCLUDE, destExcludeEnabled = true, destExcludeKeywords = "مطار")
        val cheap = offer(price = 12.0, minutes = 5, ambiguous = true)
        assertEquals("before", PartialFrame.DESTINATION_HOLD_MS, FramePlan.holdMs(cheap, avoid.copy(policy = waitsAsBefore), 0L, 0, false))
        assertEquals("the fare already turned it down", 0L, FramePlan.holdMs(cheap, avoid, 0L, 0, false))
        val good = offer(price = 25.0, minutes = 5, ambiguous = true)
        assertEquals("an offer the conditions take waits for its destination", PartialFrame.DESTINATION_HOLD_MS, FramePlan.holdMs(good, avoid, 0L, 0, false))
        // «Reject when unknown» turns the cheap offer down for its destination first; the decision itself says that no
        // destination would lift it (its fare), where a list of reasons named only the destination.
        val strict = avoid.copy(destExcludeRejectOnUnknown = true)
        assertEquals("exclude_no_dest_safe_reject", DecisionEngine.conditions(cheap, strict).reason)
        assertEquals("no destination lifts a fare below the minimum", 0L, FramePlan.holdMs(cheap, strict, 0L, 0, false))
        assertEquals("a destination lifts a good offer", PartialFrame.DESTINATION_HOLD_MS, FramePlan.holdMs(good, strict, 0L, 0, false))
        assertEquals("«or» waits as before", PartialFrame.DESTINATION_HOLD_MS,
            FramePlan.holdMs(cheap, avoid.copy(logicMode = LogicMode.OR), 0L, 0, false))
    }

    @Test fun every_wait_travels_with_the_tap_within_the_server_limit() {
        val frame = ReadFrame(0L).afterPriceHold(120L, 0L).afterPriceHold(0L, 250L).afterZoneHold(250L).afterReread(150L).afterAbandon()
        val w = frame.waits
        assertEquals(listOf(120L, 250L, 250L, 150L, 6), listOf(w.priceMs, w.destinationMs, w.zoneMs, w.rereadMs, w.reads.toLong()))
        val detail = WaitLog.join("a=yes,r=0,ck=18", w.detail(12L, 300L))
        // Both waited for and neither shown: said (pc, dc; audit 11 UPG-08).
        assertEquals("a=yes,r=0,ck=18,ph=120,dh=250,zh=250,rr=150,rd=12,n=6,sd=300,pc=1,dc=1", detail)
        val longest = WaitLog.join("a=late,r=1,ck=99999", WaitLog(10_000_000, 10_000_000, 10_000_000, 10_000_000, 500, 10_000_000, 10_000_000).detail(10_000_000, 10_000_000))
        assertTrue("telemetry detail rule", Regex("^[a-z0-9_.:=,-]{1,96}$").matches(longest))
        assertTrue("the ladder stays first for the refused-tap sample", detail.startsWith("a=yes"))
        assertEquals("ph=0,dh=0,zh=0,rr=0,rd=0,n=1,sd=0", WaitLog.join(null, WaitLog().detail(0L, 0L)))
    }

    @Test fun the_driver_s_smart_delay_is_reported() {
        val flags = ConditionFlags.of(EngineConfig(smartDelayEnabled = true, smartDelayMinMs = 200, smartDelayMaxMs = 600))
        assertTrue(flags, ",dl=1," in flags)
        val all = ConditionFlags.of(EngineConfig())
        assertTrue("dl=0" in all)
        assertTrue("the server's detail limit", Regex("^[a-z0-9_.:=,-]{1,96}$").matches(flags))
    }

    @Test fun the_rule_is_schema_12_and_older_packages_go_without_it() {
        val errors = EnginePolicy.parse(Json.parseToJsonElement("""{"version":3,"body":{"schema":11,"decision":{"skip_needless_holds":false}}}""").jsonObject)
            .exceptionOrNull() as EnginePolicy.Invalid
        assertTrue("schema_needs_12" in errors.errors)
        assertTrue(EnginePolicy.DEFAULT.decision.skipNeedlessHolds)
        val raw = """{"version":3,"body":{"schema":12,"decision":{"skip_needless_holds":false,"max_holds":3}}}"""
        val forEleven = EnginePolicy.forPackage(raw, 11)
        val body = Json.parseToJsonElement(forEleven).jsonObject["body"] as JsonObject
        assertEquals("11", body["schema"].toString())
        val decision = body["decision"] as JsonObject
        assertFalse(decision.containsKey("skip_needless_holds"))
        assertEquals("its other rules stay", "3", decision["max_holds"].toString())
        assertTrue("a package of schema 11 reads it", EnginePolicy.parse(Json.parseToJsonElement(forEleven).jsonObject).isSuccess)
        assertEquals(raw, EnginePolicy.forPackage(raw, 12))
    }
}
