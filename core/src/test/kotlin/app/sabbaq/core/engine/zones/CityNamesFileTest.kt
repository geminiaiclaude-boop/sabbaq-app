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

    /** The build script's shape: every name of a feature, then its points as lat and lng times 100 000. */
    private val file = """{"v":1,"n":[
        [["شارع العليا","Olaya Street"],[2469000,4668000,2469500,4668500,2475000,4675000]],
        [["مركز المملكة","Kingdom Centre"],[2469100,4668500]],
        [["Far Away Mall"],[2490000,4690000]],
        [["Quote \"and\" م escape"],[2469200,4669000]]
    ]}"""

    @Test fun counts_the_places_the_file_holds() {
        assertEquals(4, ZoneCacheWarm.cityNameGroups(file))
        // A bracket or quote inside a name is text, not a new place.
        assertEquals(2, ZoneCacheWarm.cityNameGroups("""{"v":1,"n":[[["a [[b] \"c\" ]"],[1,2]],[["d"],[3,4,5,6]]]}"""))
        assertEquals(0, ZoneCacheWarm.cityNameGroups("""{"v":1,"n":[]}"""))
    }

    @Test fun names_inside_the_zone_come_from_the_file() {
        val found = ZoneCacheWarm.parseCityNames(file, olaya)!!.associate { it.name to it.points.size }
        assertEquals("the street's two points inside the zone, not the one outside", 2, found["شارع العليا"])
        assertEquals(2, found["Olaya Street"])
        assertEquals(1, found["مركز المملكة"])
        assertEquals(1, found["Kingdom Centre"])
        assertFalse("a place outside the zone is not its name", "Far Away Mall" in found)
        assertEquals("escapes are read", 1, found["Quote \"and\" م escape"])
    }

    @Test fun a_file_of_another_shape_is_not_read() {
        assertNull(ZoneCacheWarm.parseCityNames("""{"elements":[]}""", olaya))
        assertEquals(emptyList<ZoneName>(), ZoneCacheWarm.parseCityNames("""{"v":1,"n":[]}""", olaya))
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
