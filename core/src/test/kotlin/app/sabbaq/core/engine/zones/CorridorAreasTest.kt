package app.sabbaq.core.engine.zones

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 31-07: the corridor drawn on the map is the area the engine's on-the-way check accepts. */
class CorridorAreasTest {
    private val zone = """[{"name":"z","active":true,"points":[[24.80,46.70],[24.80,46.72],[24.82,46.72],[24.82,46.70]]}]"""

    @Test fun points_inside_the_drawn_area_pass_the_check_and_outside_fail() {
        val areas = ZoneGeo.corridorAreas(24.70, 46.71, zone, 1.5, 2.0)
        assertEquals(1, areas.size)
        val a = areas[0]
        val midLat = (a[0][0] + a[1][0] + a[2][0] + a[3][0]) / 4
        val midLng = (a[0][1] + a[1][1] + a[2][1] + a[3][1]) / 4
        assertTrue(ZoneGeo.centroidInCorridor(24.70, 46.71, midLat, midLng, zone, 1.5, 2.0))
        assertFalse("well to the side", ZoneGeo.centroidInCorridor(24.70, 46.71, midLat, midLng + 0.1, zone, 1.5, 2.0))
    }
}
