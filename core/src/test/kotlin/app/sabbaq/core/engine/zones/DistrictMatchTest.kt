package app.sabbaq.core.engine.zones

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Owner 2026-11-24: an address Jeeny writes as «place, district» is placed by its district, never by a guess. */
class DistrictMatchTest {
    private fun square(lat: Double, lng: Double, d: Double) =
        listOf(doubleArrayOf(lat, lng), doubleArrayOf(lat, lng + d), doubleArrayOf(lat + d, lng + d), doubleArrayOf(lat + d, lng))

    private val salamah = CityIndex.District("السلامة", 10, square(21.58, 39.14, 0.02), listOf("As Salamah"))
    private val marwah = CityIndex.District("المروة", 10, square(21.62, 39.20, 0.02), listOf("Al Marwah"))
    private val gharbiya = CityIndex.District("الغربية", 10, square(21.50, 39.10, 0.02))
    private val city = listOf(salamah, marwah, gharbiya)

    @Test fun the_district_part_of_a_fleet_address_names_its_district() {
        // Fleet cards 2026-11: the place name is not in the city's names file, its district is.
        assertEquals("السلامة", DistrictMatch.find("Bosna Grill بوسنا جريل, As Salamah", city)?.name)
        assertEquals("المروة", DistrictMatch.find("Near JDMA####، #### ابي عبدالرحمن الظاهري، ####، حي المروة، جدة #####, Saudi Arabia", city)?.name)
        assertEquals("المروة", DistrictMatch.find("Some Cafe, Al Marwa", city)?.name)
    }

    @Test fun a_name_no_district_carries_is_no_district_and_a_sound_alike_is_never_taken() {
        // Consonant matching named الغربية for «Al Ghurabi»: no Latin name of that district, so no district.
        assertNull(DistrictMatch.find("Near ####-####, Al Ghurabi", city))
        assertNull(DistrictMatch.find("Hadruj", city))
        // A part naming two different districts names neither.
        val twice = city + CityIndex.District("المروة الجديدة", 10, square(21.70, 39.30, 0.02), listOf("Al Marwah"))
        assertNull(DistrictMatch.find("Cafe, Al Marwah", twice))
    }

    @Test fun the_district_decides_a_zone_only_when_it_lies_wholly_on_one_side() {
        val inside = """[{"name":"z","points":[[21.57,39.13],[21.57,39.17],[21.61,39.17],[21.61,39.13]]}]"""
        val across = """[{"name":"z","points":[[21.59,39.15],[21.59,39.20],[21.65,39.20],[21.65,39.15]]}]"""
        val away = """[{"name":"z","points":[[22.0,39.5],[22.0,39.6],[22.1,39.6],[22.1,39.5]]}]"""
        assertEquals(1, DistrictMatch.relation(salamah.ring, inside))
        assertEquals(-1, DistrictMatch.relation(salamah.ring, across))
        assertEquals(0, DistrictMatch.relation(salamah.ring, away))
    }

    /** Audit H-7: the generic and city words meet the folded address («مستشفى» is «مستشفي» once folded). */
    @Test fun generic_and_city_words_are_folded_as_addresses_are() {
        assertEquals(PoiIndex.GENERIC, PoiIndex.GENERIC.map { app.sabbaq.core.engine.DecisionEngine.fold(it) }.toSet())
        assertEquals(PoiIndex.CITIES, PoiIndex.CITIES.map { app.sabbaq.core.engine.DecisionEngine.fold(it) }.toSet())
        assertEquals(true, app.sabbaq.core.engine.DecisionEngine.fold("مستشفى") in PoiIndex.GENERIC)
    }

    /** Audit N-8: the centre of area, not the corners' average, which leans to a side drawn with many points. */
    @Test fun a_zone_centre_is_its_centre_of_area() {
        // A square whose right side is drawn with many points: the average leans right, the area centre does not.
        val lngs = doubleArrayOf(0.0) + DoubleArray(9) { 1.0 } + doubleArrayOf(0.0)
        val lats = doubleArrayOf(0.0) + DoubleArray(9) { it / 8.0 } + doubleArrayOf(1.0)
        val (lat, lng) = ZoneGeo.areaCentre(lats, lngs)
        assertEquals(0.5, lat, 1e-9)
        assertEquals(0.5, lng, 1e-9)
    }

    @Test fun the_district_names_survive_the_phone_file() {
        val text = CityIndex.encodeDistricts("jeddah", 1L, city)
        val back = CityIndex.decodeDistricts(text)!!.third
        assertEquals(listOf("As Salamah"), back.first { it.name == "السلامة" }.alt)
        assertEquals(emptyList<String>(), back.first { it.name == "الغربية" }.alt)
    }
}
