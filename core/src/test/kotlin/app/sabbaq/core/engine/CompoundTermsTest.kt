package app.sabbaq.core.engine

import app.sabbaq.core.engine.zones.ZoneAliases
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit 08 UPG-10: a keyword of several known terms matches their forms in any language and order; a proper name never widens. */
class CompoundTermsTest {
    private val terms = BilingualTerms.BUILT_IN
    private fun spaced(address: String) = " " + BilingualTerms.words(DecisionEngine.fold(address)) + " "
    private fun hit(keyword: String, address: String) = DecisionEngine.keywordHit(DecisionEngine.fold(address), listOf(DecisionEngine.fold(keyword)))

    @Test fun every_part_known_matches_across_languages() {
        assertTrue(hit("مطار جدة", "King Abdulaziz International Airport, Jeddah"))
        assertTrue(hit("jeddah airport", "مطار الملك عبدالعزيز الدولي، جدة"))
        assertTrue(hit("مول الرياض", "Riyadh Park Mall, Riyadh"))
        assertTrue(hit("سوق عمان", "Amman Downtown Market"))
        assertTrue("a known phrase of two words is one part", terms.compoundIn(spaced("Khamis Mushait Airport"), DecisionEngine.fold("مطار خميس مشيط")))
    }

    @Test fun a_part_missing_or_a_proper_name_is_no_match() {
        assertFalse("Jeddah without its airport", hit("مطار جدة", "Al Hamra, Jeddah"))
        assertFalse("another city's airport", hit("مطار جدة", "King Khalid International Airport, Riyadh"))
        assertFalse("a proper name is never widened to «airport» alone", hit("مطار الملك خالد", "King Abdulaziz International Airport, Jeddah"))
        assertFalse("one word is the single-term rule's", terms.compoundIn(spaced("Riyadh"), DecisionEngine.fold("الرياض")))
        assertFalse("whole words: «park» is not «parking»", hit("حديقة الرياض", "Riyadh Parking"))
    }

    @Test fun zone_aliases_take_it_too() {
        val zones = """[{"active":true,"aliases":["مطار جدة"]}]"""
        assertTrue(ZoneAliases.matches("King Abdulaziz International Airport, Jeddah", zones))
        assertFalse(ZoneAliases.matches("Jeddah Corniche", zones))
    }

    @Test fun the_new_cities_and_landmarks() {
        for ((ar, en) in listOf("إربد" to "irbid", "العقبة" to "aqaba", "الجبيل" to "jubail", "شاطئ" to "beach", "برج" to "tower"))
            assertTrue(ar, en in BilingualTerms.expand(DecisionEngine.fold(ar)))
    }
}
