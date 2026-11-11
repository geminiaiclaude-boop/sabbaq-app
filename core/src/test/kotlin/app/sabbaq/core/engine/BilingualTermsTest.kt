package app.sabbaq.core.engine

import app.sabbaq.core.engine.zones.ZoneAliases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The driver writes in one language and Jeeny shows the offer in the other (owner, 2026-11-11): a place word or a
 * city name the driver wrote also catches its other-language form.
 */
class BilingualTermsTest {
    private val englishAirport = ParsedRide(price = 30.0, minutes = 4, destination = "King Khalid International Airport, Riyadh",
        addresses = listOf("Al Olaya, Riyadh", "King Khalid International Airport, Riyadh"), pickup = "Al Olaya, Riyadh")

    @Test fun the_other_language_is_added_for_known_words() {
        assertTrue("airport" in BilingualTerms.expand(DecisionEngine.fold("المطار")))
        assertTrue(DecisionEngine.fold("مطار") in BilingualTerms.expand("airport"))
        assertTrue("jeddah" in BilingualTerms.expand(DecisionEngine.fold("جدة")))
        assertEquals("a word that is not listed stays alone", setOf("olaya"), BilingualTerms.expand("olaya"))
    }

    @Test fun an_arabic_exclusion_keyword_rejects_an_english_offer() {
        val config = EngineConfig(destHomeMode = DestinationMode.EXCLUDE, destExcludeEnabled = true, destExcludeKeywords = "المطار")
        val d = DecisionEngine.decide(englishAirport, config)
        assertFalse(d.accept)
        assertEquals("dest_excluded", d.reason)
    }

    /** The other-language form is a whole word: «ميناء» must not catch every airport, «الحرم» not «Muharram». */
    @Test fun the_other_language_form_matches_whole_words_only() {
        val port = EngineConfig(destHomeMode = DestinationMode.EXCLUDE, destExcludeEnabled = true, destExcludeKeywords = "ميناء")
        assertTrue("an airport is not a port", DecisionEngine.decide(englishAirport, port).accept)
        val seaport = englishAirport.copy(destination = "Jeddah Islamic Port", addresses = listOf("Al Olaya, Riyadh", "Jeddah Islamic Port"))
        assertEquals("dest_excluded", DecisionEngine.decide(seaport, port).reason)
        val haram = EngineConfig(destHomeMode = DestinationMode.EXCLUDE, destExcludeEnabled = true, destExcludeKeywords = "الحرم")
        val street = englishAirport.copy(destination = "Muharram Street", addresses = listOf("Al Olaya, Riyadh", "Muharram Street"))
        assertTrue(DecisionEngine.decide(street, haram).accept)
        assertTrue("the Arabic article on the address side", DecisionEngine.keywordHit(DecisionEngine.fold("طريق المطار"), listOf("airport")))
        assertTrue("typed words still match inside words, as in the reference", DecisionEngine.keywordHit("airport road", listOf("port")))
    }

    @Test fun an_arabic_alias_names_a_zone_in_an_english_offer() {
        val zones = """[{"name":"منطقتي","active":true,"aliases":["المطار"],"points":[[1,1],[1,2],[2,2]]}]"""
        assertTrue(ZoneAliases.matches("King Khalid International Airport", zones))
        assertFalse(ZoneAliases.matches("Al Olaya Street", zones))
    }
}
