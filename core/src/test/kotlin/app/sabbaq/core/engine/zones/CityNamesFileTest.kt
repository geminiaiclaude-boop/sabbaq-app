package app.sabbaq.core.engine.zones

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The city's names file (scripts/maps/build_street_names.py, owner 2026-11-11): a zone takes its street and place
 * names from the phone's copy of its city at once, and only a zone reaching outside the city asks the map servers.
 */
class CityNamesFileTest {
    private val riyadhBox = listOf(46.35, 24.40, 47.10, 25.10)
    private val olaya = listOf(doubleArrayOf(24.70, 46.67), doubleArrayOf(24.70, 46.70), doubleArrayOf(24.68, 46.70), doubleArrayOf(24.68, 46.67))

    /** The build script's shape: only name tags, a way cut to a few points, nodes as one point. */
    private val file = """{"elements":[
        {"tags":{"name":"شارع العليا","name:en":"Olaya Street"},"geometry":[{"lat":24.69,"lon":46.68},{"lat":24.695,"lon":46.685},{"lat":24.75,"lon":46.75}]},
        {"tags":{"name":"برج المملكة"},"lat":24.6912,"lon":46.6853},
        {"tags":{"name":"Far Away Mall"},"lat":24.90,"lon":46.90}
    ]}"""

    @Test fun names_inside_the_zone_come_from_the_file() {
        val found = ZoneCacheWarm.parseOverpass(file, olaya).associate { it.name to it.points.size }
        assertEquals(2, found["شارع العليا"]) // the street's two points inside the zone, not the one outside
        assertEquals(2, found["Olaya Street"])
        assertEquals(1, found["برج المملكة"])
        assertFalse("a place outside the zone is not its name", "Far Away Mall" in found)
    }

    @Test fun only_a_zone_inside_the_city_box_uses_the_file() {
        assertTrue(ZoneCacheWarm.cityCovers(riyadhBox, olaya))
        val reachingOut = olaya + listOf(doubleArrayOf(25.30, 46.70))
        assertFalse(ZoneCacheWarm.cityCovers(riyadhBox, reachingOut))
        assertFalse(ZoneCacheWarm.cityCovers(listOf(46.35, 24.40), olaya))
    }

    @Test fun the_stored_file_keeps_its_city_and_date() {
        val stored = ZoneCacheWarm.encodeCityNames("riyadh", 1_762_800_000_000L, file)
        val back = ZoneCacheWarm.decodeCityNames(stored)!!
        assertEquals("riyadh", back.first)
        assertEquals(1_762_800_000_000L, back.second)
        assertEquals(file, back.third)
        assertNull(ZoneCacheWarm.decodeCityNames("not a names file"))
        assertNull(ZoneCacheWarm.decodeCityNames("riyadh|soon\n{}"))
    }
}
