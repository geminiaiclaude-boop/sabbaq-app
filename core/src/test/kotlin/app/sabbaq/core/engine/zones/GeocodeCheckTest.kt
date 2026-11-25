package app.sabbaq.core.engine.zones

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Owner 2026-11-24: a search answer is kept only when it is the place the offer names. */
class GeocodeCheckTest {
    @Test fun an_unrelated_answer_for_an_unknown_street_is_refused() {
        // Photon, 2026-11-24: these were its answers for streets it does not know.
        assertFalse(GeocodeCheck.sameName("Al Taoubah 6147", listOf("قطار الحرمين السريع - السليمانية - جدة")))
        assertFalse(GeocodeCheck.sameName("Sharahil Al Manqarah", listOf("Abeer Medical Center, Sharafiyah, Jeddah")))
        // A geocoder's city-centre answer names only the city.
        assertFalse(GeocodeCheck.sameName("Hadruj, Jeddah", listOf("Jeddah", "Saudi Arabia")))
        // Only generic words: nothing to check, nothing kept.
        assertFalse(GeocodeCheck.sameName("King Road", listOf("King Road")))
    }

    @Test fun the_answer_naming_the_street_is_kept_in_either_spelling() {
        assertTrue(GeocodeCheck.sameName("Al Taoubah 6147", listOf("Al Taoubah, Al Salamah, Jeddah")))
        assertTrue(GeocodeCheck.sameName("Rashid Al Naser JENC2663", listOf("Rashid Al Nasser St")))
        assertTrue(GeocodeCheck.sameName("شارع التوبة، جدة", listOf("شارع التوبه")))
    }
}
