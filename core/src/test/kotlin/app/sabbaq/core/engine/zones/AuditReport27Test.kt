package app.sabbaq.core.engine.zones

import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.ParsedRide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit 27 (zones, districts and places in the core). */
class AuditReport27Test {
    private class Env(val loc: DoubleArray, val list: List<CityIndex.District> = emptyList()) : ZoneEnvironment {
        override fun driverLocation() = loc
        override fun poiIndex(): PoiIndex? = null
        override fun requestGeocode(text: String) = Unit
        override fun nowMs() = 1_000_000L
        override fun districts() = list
    }

    private fun square(lat: Double, lng: Double, d: Double) =
        listOf(doubleArrayOf(lat, lng), doubleArrayOf(lat, lng + d), doubleArrayOf(lat + d, lng + d), doubleArrayOf(lat + d, lng))

    private fun zones(vararg rings: List<DoubleArray>) =
        rings.joinToString(",", "[", "]") { r -> """{"name":"z","active":true,"points":[${r.joinToString(",") { "[${it[0]},${it[1]}]" }}]}""" }

    /** C-01: the zone drawn from the district's own outline holds it; a neighbour that shares a border touches it only. */
    @Test fun c01_a_district_and_its_own_outline() {
        val district = square(24.70, 46.60, 0.02)
        assertEquals("the district's own outline", 1, DistrictMatch.relation(district, zones(district)))
        val neighbour = square(24.70, 46.62, 0.02)
        assertEquals("a district beside it, one border shared", 0, DistrictMatch.relation(neighbour, zones(district)))
        // A U-shaped zone whose notch the district sits in, touching the notch's walls only.
        val u = listOf(doubleArrayOf(24.70, 46.60), doubleArrayOf(24.70, 46.66), doubleArrayOf(24.76, 46.66), doubleArrayOf(24.76, 46.64),
            doubleArrayOf(24.72, 46.64), doubleArrayOf(24.72, 46.62), doubleArrayOf(24.76, 46.62), doubleArrayOf(24.76, 46.60))
        val inNotch = listOf(doubleArrayOf(24.72, 46.62), doubleArrayOf(24.72, 46.64), doubleArrayOf(24.75, 46.64), doubleArrayOf(24.75, 46.62))
        assertEquals("in the notch, walls touched only", 0, DistrictMatch.relation(inNotch, zones(u)))
        // Still: a district that runs over a zone's edge is across it, one far away touches none.
        assertEquals(-1, DistrictMatch.relation(square(24.71, 46.61, 0.02), zones(district)))
        assertEquals(0, DistrictMatch.relation(square(25.0, 47.0, 0.02), zones(district)))
    }

    /** M-05: «Rawdah» and «Rawda» are one spelling; a street name with its city after it is a street, not a building. */
    @Test fun m05_spellings_and_street_precision() {
        assertEquals(PoiIndex.latinSkeleton("Al Rawdah Road"), PoiIndex.latinSkeleton("Al Rawda Road"))
        assertEquals(1500.0, PoiIndex.precisionM(1, "exact", "king fahd road, riyadh"), 0.0)
        assertEquals("ali ibn al naqib", PoiIndex.withoutNumberWords("ali ibn al naqib, 4119"))
    }

    /** M-09, M-11: a shared place of a city written in other case is the city's; a hidden or dotted file name is no pack. */
    @Test fun m09_m11_city_case_and_pack_names() {
        val z = """[{"name":"a","city":"Riyadh","points":[[24.7,46.6],[24.7,46.7],[24.8,46.7]]}]"""
        assertEquals(1, SharedZones.listedFor(z, "riyadh").size)
    }

    /** M-06: a capital English word and a number is no national address; a real code still is. */
    @Test fun m06_signs_are_no_national_code() {
        assertNull(PlusCodes.nationalCode("Gate: GATE1234, King Khalid Airport"))
        assertNull(PlusCodes.nationalCode("EXIT2030 north"))
        assertEquals("rrrd2929", PlusCodes.nationalCode("EXIT2030, RRRD2929"))
    }

    /** M-02: the outline is the closed ring of the largest area; an open chain with far ends is no outline. */
    @Test fun m02_the_largest_closed_ring_is_the_outline() {
        val big = square(24.70, 46.60, 0.05).let { it + listOf(it.first()) }
        val island = (0..40).map { i -> val a = 2 * Math.PI * i / 40; doubleArrayOf(24.80 + 0.002 * Math.cos(a), 46.80 + 0.002 * Math.sin(a)) }
        assertEquals(4, CityIndex.assembleRing(listOf(island, big)).size)
        val open = listOf(doubleArrayOf(24.70, 46.60), doubleArrayOf(24.70, 46.70), doubleArrayOf(24.80, 46.70))
        assertTrue("a chain open by 10 km closes nothing", CityIndex.assembleRing(listOf(open)).isEmpty())
    }

    /** H-08: a names file cut off mid-download is no names file (the warm-up fetches it again). */
    @Test fun h08_a_cut_names_file_is_not_read() {
        val zone = square(24.60, 46.60, 0.2)
        val whole = """{"v":1,"n":[[["Olaya"],[2469000,4668000]],[["Malaz"],[2470000,4669000]]]}"""
        org.junit.Assert.assertEquals(2, ZoneCacheWarm.parseCityNames(whole, zone)!!.size)
        assertNull(ZoneCacheWarm.parseCityNames("""{"v":1,"n":[[["Olaya"],[2469000,4668000]],""", zone))
        assertNull(ZoneCacheWarm.parseCityNames("""{"v":1,"n":[[["Olaya"],[2469000,46""", zone))
    }

    /** H-06: a driver inside the destination zone heads into it whatever the map's arrows show. */
    @Test fun h06_inside_the_zone_no_bearing_rejects() {
        val zone = zones(square(24.60, 46.60, 0.2))
        val markers = listOf(intArrayOf(100, 100), intArrayOf(110, 105), intArrayOf(105, 110), intArrayOf(900, 900))
        assertEquals(DirectionVerdict.INCONCLUSIVE, ZoneGeo.directionFromMarkers(24.70, 46.70, markers, zone, 30.0))
    }

    /** H-05: an accepted address with a national short code is found again when the geocoder reports the code alone. */
    @Test fun h05_the_code_alone_is_the_accepted_place() {
        val watch = ExcludeZoneWatch { 1_000L }
        watch.recordAccepted("Al Taoubah, RRRD2929, Jeddah")
        assertTrue(watch.acceptedRecently("RRRD2929"))
        assertTrue(watch.claimWarning("RRRD2929"))
        assertFalse("one warning for the place, however it is written", watch.claimWarning("Al Taoubah, RRRD2929, Jeddah"))
    }

    /** H-03: a sum or a time on a card is no Plus Code; a real short code still is. */
    @Test fun h03_numbers_are_no_plus_code() {
        assertNull(PlusCodes.resolve(24.7, 46.7, "25+45"))
        assertNull(PlusCodes.resolve(24.7, 46.7, "الأجرة 24+99 ريال"))
        assertNull(PlusCodes.resolve(24.7, 46.7, "C9+GF"))
        org.junit.Assert.assertNotNull(PlusCodes.resolve(47.37, 8.53, "9G8F+6X"))
    }

    /** H-02: district names written the ways real addresses write them. */
    @Test fun h02_district_names_as_addresses_write_them() {
        val salamah = CityIndex.District("السلامة", 10, square(21.58, 39.14, 0.02), listOf("As Salamah"))
        val quds = CityIndex.District("القدس", 10, square(24.74, 46.74, 0.02), listOf("Al Qouds District"))
        val shati = CityIndex.District("الشاطئ", 10, square(21.60, 39.10, 0.02), listOf("Ash Shati"))
        val city = listOf(salamah, quds, shati)
        assertEquals("السلامة", DistrictMatch.find("حي السلامة As Salamah", city)?.name)          // two scripts, no comma
        assertEquals("السلامة", DistrictMatch.find("‏حي السلامة 23545", city)?.name)       // a hidden mark and a post code
        assertEquals("السلامة", DistrictMatch.find("قرب مستشفى الملك فهد حي السلامة جدة", city)?.name) // no commas at all
        assertEquals("الشاطئ", DistrictMatch.find("كورنيش، الشاطي", city)?.name)                // ئ written ي
        assertEquals("القدس", DistrictMatch.find("Al Quds, Riyadh", city)?.name)                 // one letter apart
        assertEquals("السلامة", DistrictMatch.find("حي السلامة (جدة)", city)?.name)
    }

    /** C-05: the driver's own zones, switched off, do not make an unknown destination a refusal. */
    @Test fun c05_switched_off_zones_refuse_nothing() {
        val near = zones(square(24.72, 46.69, 0.02))            // ~3 km from the driver, the driver's own, switched off
        val shared = zones(square(24.94, 46.69, 0.03))          // ~21 km: shared and on, beyond the 15 km «nearby»
        val cfg = EngineConfig(destExcludeZonesEnabled = false, destExcludeZonesJson = near, destExcludeZonesRejectOnUnknown = true,
            governmentZonesEnabled = true, globalDestExcludeZonesJson = shared)
        val out = ZoneEngine(Env(doubleArrayOf(24.75, 46.70))).evaluate(ParsedRide(price = 20.0, minutes = 4, destination = null, addressAmbiguous = true), cfg, false, null)
        assertNull(out.rejectReason)
    }

    /** C-03: heading home, a district is wrong only when the whole of it is off the way, not its centre. */
    @Test fun c03_heading_home_judges_the_whole_district() {
        val district = CityIndex.District("التجربة", 10, listOf(doubleArrayOf(24.72, 46.55), doubleArrayOf(24.72, 46.62),
            doubleArrayOf(24.80, 46.62), doubleArrayOf(24.80, 46.55)))
        val cfg = EngineConfig(smartDestActive = true, smartDestLat = 24.90, smartDestLng = 46.70, smartDestAngle = 45.0)
        val engine = ZoneEngine(Env(doubleArrayOf(24.70, 46.70), listOf(district)))
        val out = engine.evaluate(ParsedRide(price = 20.0, minutes = 4, destination = "حي التجربة"), cfg, false, null)
        assertNull("its centre is ~59° off the way home, its north-east corner ~36°", out.rejectReason)
    }

    /** C-02, C-04, M-10: the answer is the place the address names, by its own specific words. */
    @Test fun c02_c04_m10_the_answer_is_the_named_place() {
        // C-02: three-letter Arabic names are names.
        assertTrue(GeocodeCheck.sameName("طريق الملك فهد", listOf("طريق الملك فهد")))
        assertTrue(GeocodeCheck.sameName("حي الشفا، الرياض", listOf("الشفا")))
        // M-10: across the two scripts, and one compound name however it is split.
        assertTrue(GeocodeCheck.sameName("طريق الملك فهد", listOf("King Fahd Road")))
        assertTrue(GeocodeCheck.sameName("Abdulrahman St", listOf("Abdul Rahman Street")))
        // C-04: a city of Jordan, a kind of place, a shared district: none is the place.
        assertFalse(GeocodeCheck.sameName("شارع مجهول، عمان", listOf("Amman", "Jordan")))
        assertFalse(GeocodeCheck.sameName("Abeer Medical Center, Jeddah", listOf("Saudi German Medical Center")))
        assertFalse(GeocodeCheck.sameName("مطعم البيك، جدة", listOf("مطعم الرومانسية، جدة")))
        assertFalse(GeocodeCheck.sameName("Al Taoubah, Al Salamah, Jeddah", listOf("Al Salamah, Jeddah")))
    }
}
