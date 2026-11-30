package app.sabbaq.core.engine.zones

import app.sabbaq.core.engine.EngineConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 31-09: the shared places are fetched for the driver's active zones, within the server's three degrees. */
class SharedPlacesBoxTest {
    private val riyadh = """[{"name":"a","active":true,"points":[[24.6,46.6],[24.6,46.8],[24.8,46.8],[24.8,46.6]]}]"""
    private val jeddah = """[{"name":"b","active":true,"points":[[21.4,39.1],[21.4,39.3],[21.6,39.3],[21.6,39.1]]}]"""

    @Test fun no_zone_on_fetches_nothing() {
        assertNull(SharedPlacesBox.of(EngineConfig(), null))
        assertNull(SharedPlacesBox.of(EngineConfig(destZonesJson = riyadh), null))
    }

    @Test fun the_box_holds_the_zones_with_their_margin() {
        val b = SharedPlacesBox.of(EngineConfig(destZonesEnabled = true, destZonesJson = riyadh), null)!!
        assertEquals(24.55, b.minLat, 1e-9)
        assertEquals(46.85, b.maxLng, 1e-9)
    }

    @Test fun zones_in_two_cities_are_cut_around_the_driver() {
        val b = SharedPlacesBox.of(EngineConfig(destZonesEnabled = true, destZonesJson = riyadh,
            destExcludeZonesEnabled = true, destExcludeZonesJson = jeddah), doubleArrayOf(24.7, 46.7))!!
        assertTrue(b.maxLat - b.minLat <= SharedPlacesBox.MAX_SPAN_DEG + 1e-9)
        assertTrue(b.maxLng - b.minLng <= SharedPlacesBox.MAX_SPAN_DEG + 1e-9)
        assertTrue("the driver's city is in it", b.minLat <= 24.6 && b.maxLng >= 46.8)
    }
}
