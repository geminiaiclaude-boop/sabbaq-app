package app.sabbaq.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ui review #25 (2026-11-20): an include switch left on and hidden (the page flipped to «exclude») or on with no words
 * added an always-true destination check, so under «or» an offer under the minimum fare was accepted.
 */
class HiddenIncludeTest {
    private val node = FakeNode(text = "قبول")
    private fun ride(price: Double, destination: String = "حي العليا") =
        ParsedRide(price = price, minutes = 5, destination = destination, acceptNode = node,
            addressAmbiguous = false, addresses = listOf(destination))
    private val cheapOr = EngineConfig(priceEnabled = true, minPrice = 25.0, logicMode = LogicMode.OR, destCheckEnabled = true)

    @Test fun a_hidden_include_switch_in_exclude_mode_checks_nothing() {
        val cfg = cheapOr.copy(destHomeMode = DestinationMode.EXCLUDE, destKeywords = "العليا")
        assertFalse(cfg.includeActive)
        assertFalse("under the minimum fare", DecisionEngine.decide(ride(10.0), cfg).accept)
        assertEquals("failed_price", DecisionEngine.decide(ride(10.0), cfg).reason)
    }

    @Test fun include_with_no_words_checks_nothing() {
        val cfg = cheapOr.copy(destHomeMode = DestinationMode.INCLUDE, destKeywords = " , ")
        assertFalse(cfg.includeActive)
        assertFalse(DecisionEngine.decide(ride(10.0), cfg).accept)
        assertFalse("no wait for a destination nothing checks", cfg.destinationMatters && !cfg.excludeOn && !cfg.zoneStageOn)
    }

    @Test fun a_real_include_rule_still_passes_under_or() {
        val cfg = cheapOr.copy(destHomeMode = DestinationMode.INCLUDE, destKeywords = "العليا")
        assertTrue(cfg.includeActive)
        assertTrue("the wanted area passes under «or»", DecisionEngine.decide(ride(10.0), cfg).accept)
    }
}
