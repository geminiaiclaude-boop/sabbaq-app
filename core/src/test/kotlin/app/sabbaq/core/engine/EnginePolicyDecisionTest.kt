package app.sabbaq.core.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Schema 6 (owner, 2026-11-11: the decision logic must be fixable remotely once this version is out): the
 * «decision» section is read exactly, refused as a whole on any fault, and each rule turns its behaviour back.
 */
class EnginePolicyDecisionTest {
    private fun parse(body: String) = EnginePolicy.parse(Json.parseToJsonElement("""{"version":7,"body":$body}""") as JsonObject)
    private fun errors(body: String) = (parse(body).exceptionOrNull() as? EnginePolicy.Invalid)?.errors.orEmpty()

    @Test fun no_section_is_the_engine_as_shipped() {
        val d = EnginePolicy.DEFAULT.decision
        assertEquals(PartialFrame.DESTINATION_HOLD_MS, d.destinationHoldMs)
        assertTrue(d.keepConditionReason && d.otherLanguage && d.otherLanguageWholeWord && d.aliasWithoutLocation && d.bypassNeedsPrice)
        assertTrue(d.placeTerms.isEmpty())
    }

    @Test fun a_valid_section_is_read() {
        val p = parse("""{"schema":6,"decision":{"destination_hold_ms":400,"keep_condition_reason":false,"other_language_whole_word":false,
            "place_terms":[["العليا","olaya"]]}}""").getOrThrow()
        assertEquals(400L, p.decision.destinationHoldMs)
        assertFalse(p.decision.keepConditionReason)
        assertFalse(p.decision.otherLanguageWholeWord)
        assertTrue("an unnamed flag keeps its built-in value", p.decision.otherLanguage)
        assertEquals(listOf(listOf("العليا", "olaya")), p.decision.placeTerms)
    }

    @Test fun faults_refuse_the_policy() {
        assertTrue("schema_needs_6" in errors("""{"schema":5,"decision":{"destination_hold_ms":300}}"""))
        assertTrue("decision:destination_hold_ms" in errors("""{"schema":6,"decision":{"destination_hold_ms":601}}"""))
        assertTrue("decision:destination_hold_ms" in errors("""{"schema":6,"decision":{"destination_hold_ms":2.5}}"""))
        assertTrue("decision:other_language" in errors("""{"schema":6,"decision":{"other_language":"no"}}"""))
        assertTrue("decision:place_terms" in errors("""{"schema":6,"decision":{"place_terms":[["مطار"]]}}"""))
        assertTrue("decision:place_terms" in errors("""{"schema":6,"decision":{"place_terms":[["x","airport"]]}}"""))
        assertTrue("unknown_decision:code" in errors("""{"schema":6,"decision":{"code":"x"}}"""))
        assertTrue("decision" in errors("""{"schema":6,"decision":[]}"""))
    }

    private val english = ParsedRide(price = 30.0, minutes = 4, destination = "King Khalid International Airport",
        addresses = listOf("Al Olaya, Riyadh", "King Khalid International Airport"), pickup = "Al Olaya, Riyadh")
    private fun excluding(words: String, d: EnginePolicy.DecisionRules) =
        EngineConfig(destHomeMode = DestinationMode.EXCLUDE, destExcludeEnabled = true, destExcludeKeywords = words, policy = EnginePolicy(decision = d))

    @Test fun the_other_language_rules_turn_back_and_grow() {
        val d = EnginePolicy.DecisionRules()
        assertFalse(DecisionEngine.decide(english, excluding("المطار", d)).accept)
        assertTrue("other language off", DecisionEngine.decide(english, excluding("المطار", d.copy(otherLanguage = false))).accept)
        assertTrue("whole words: «port» is not «airport»", DecisionEngine.decide(english, excluding("ميناء", d)).accept)
        assertFalse("inside words again", DecisionEngine.decide(english, excluding("ميناء", d.copy(otherLanguageWholeWord = false))).accept)
        val olaya = english.copy(destination = "Olaya Street", addresses = listOf("Al Malqa", "Olaya Street"), pickup = "Al Malqa")
        assertTrue("a district is not a built-in term", DecisionEngine.decide(olaya, excluding("العليا", d)).accept)
        assertFalse("a group the policy adds", DecisionEngine.decide(olaya, excluding("العليا", d.copy(placeTerms = listOf(listOf("العليا", "olaya"))))).accept)
    }

    @Test fun the_time_bypass_rule_turns_back() {
        val late = ParsedRide(price = 20.0, minutes = 30)
        val timed = EngineConfig(timeEnabled = true, maxTime = 10, bypassTimeEnabled = true)
        assertFalse(DecisionEngine.decide(late, timed).accept)
        assertTrue(DecisionEngine.decide(late, timed.copy(policy = EnginePolicy(decision = EnginePolicy.DecisionRules(bypassNeedsPrice = false)))).accept)
    }

    /** The rest of the accept cycle (owner, 2026-11-11): a ride app's new package, budgets, holds and the clock limit. */
    @Test fun the_accept_cycle_parts_are_read_and_bounded() {
        val p = parse("""{"schema":6,"lists":{"apps.jeeny_packages":{"add":["com.jeeny.captain"]}},
            "timing":{"subtree_parse_budget_ms":40,"min_tap_hold_ms":60},"decision":{"max_holds":3,"clock_tamper_hours":6}}""").getOrThrow()
        assertEquals(listOf("com.jeeny.captain"), p.list("apps.jeeny_packages"))
        assertEquals(40L, p.timing.subtreeParseBudgetMs)
        assertEquals(60L, p.timing.minTapHoldMs)
        assertEquals("unnamed budgets keep the engine's own", OfferFlow.PROBE_BUDGET_MS, p.timing.probeBudgetMs)
        assertEquals(3, p.decision.maxHolds)
        assertEquals(6, p.decision.clockTamperHours)
        assertTrue("entry:apps.bolt_packages" in errors("""{"schema":6,"lists":{"apps.bolt_packages":{"add":["no dots"]}}}"""))
        // Only the ride app's own package: a policy never points the reader and the taps at another app.
        assertTrue("entry:apps.jeeny_packages" in errors("""{"schema":6,"lists":{"apps.jeeny_packages":{"add":["com.whatsapp"]}}}"""))
        assertTrue("entry:apps.jeeny_packages" in errors("""{"schema":6,"lists":{"apps.jeeny_packages":{"add":["com.bolt.driver"]}}}"""))
        assertTrue("entry:apps.bolt_packages" in errors("""{"schema":6,"lists":{"apps.bolt_packages":{"add":["com.android.bolt"]}}}"""))
        assertTrue("entry:apps.petra_packages" in errors("""{"schema":6,"lists":{"apps.petra_packages":{"add":["app.sabbaq.petra"]}}}"""))
        assertTrue("schema_needs_6" in errors("""{"schema":5,"timing":{"min_tap_hold_ms":60}}"""))
        assertTrue("schema_needs_6" in errors("""{"schema":5,"lists":{"apps.petra_packages":{"add":["com.petra.x"]}}}"""))
        assertTrue("timing:probe_budget_ms" in errors("""{"schema":6,"timing":{"probe_budget_ms":1}}"""))
        assertTrue("decision:max_holds" in errors("""{"schema":6,"decision":{"max_holds":9}}"""))
    }

    @Test fun a_ride_app_that_moved_is_followed_by_policy() {
        val moved = "com.jeeny.captain"
        val p = parse("""{"schema":6,"lists":{"apps.jeeny_packages":{"add":["$moved"]}}}""").getOrThrow()
        try {
            RideApps.usePolicy(EnginePolicy.DEFAULT)
            assertFalse(RideApps.isListed(moved))
            RideApps.usePolicy(p)
            assertEquals(RideApp.JEENY, RideApps.of(moved, TargetApp.BOTH))
            assertEquals(null, RideApps.of(moved, TargetApp.BOLT))
            assertTrue(RideApps.isListed(moved))
            assertTrue(moved in RideApps.packages(TargetApp.JEENY, "app.sabbaq.driver"))
            assertFalse(moved in RideApps.packages(TargetApp.PETRA, "app.sabbaq.driver"))
            assertTrue("the built-in package stays", RideApps.JEENY_PACKAGE in RideApps.packages(TargetApp.JEENY, "app.sabbaq.driver"))
        } finally {
            RideApps.usePolicy(EnginePolicy.DEFAULT)
        }
    }

    @Test fun the_clock_limit_and_the_plain_hold_come_from_the_policy() {
        val now = 10L * 3_600_000L
        val behind = now + 3L * 3_600_000L
        assertEquals("clock_tampered", SnipingGate.check(true, true, now + 86_400_000L, behind, now).reason)
        assertTrue(SnipingGate.check(true, true, now + 86_400_000L, behind, now, clockTamperMs = 6L * 3_600_000L).allowed)
        assertEquals(60L, TapStyle.tap(1f, 1f, 10, 10, stealth = false, turbo = false, gauss = { 0.0 }, uniform = { 0.5 }, plainHoldMs = 60L).holdMs)
    }

    @Test fun the_destination_hold_comes_from_the_policy() {
        assertEquals(380L, PartialFrame.destinationHoldMs(true, true, true, 20L, 400L))
        assertEquals("zero turns the hold off", 0L, PartialFrame.destinationHoldMs(true, true, true, 0L, 0L))
    }
}
