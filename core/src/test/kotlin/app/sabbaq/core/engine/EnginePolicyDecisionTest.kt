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

    @Test fun the_destination_hold_comes_from_the_policy() {
        assertEquals(380L, PartialFrame.destinationHoldMs(true, true, true, 20L, 400L))
        assertEquals("zero turns the hold off", 0L, PartialFrame.destinationHoldMs(true, true, true, 0L, 0L))
    }
}
