package app.sabbaq.core.engine.zones

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 32-07: a circle is a 24-corner zone the engine reads, and a broken list is told apart from an empty one. */
class ZoneCircleTest {
    @Test fun a_circle_is_a_drawn_zone_that_holds_its_centre() {
        val pts = ZoneCircle.points(24.7, 46.68, 1.0)
        assertEquals(24, pts.size)
        val json = "[{\"name\":\"c\",\"active\":true,\"points\":[" + pts.joinToString(",") { "[${it.first},${it.second}]" } + "]}]"
        assertTrue(ZoneGeo.hasDrawn(json))
        val poly = ZoneGeo.polygons(json).single()
        assertTrue(ZoneGeo.contains(24.7, 46.68, poly.lats, poly.lngs))
        assertTrue(!ZoneGeo.contains(24.72, 46.68, poly.lats, poly.lngs))
        assertEquals(ZoneIntegrity.VALID, ZoneIntegrity.of(json))
    }

    @Test fun integrity_tells_empty_partial_and_corrupt_apart() {
        assertEquals(ZoneIntegrity.EMPTY, ZoneIntegrity.of(""))
        assertEquals(ZoneIntegrity.EMPTY, ZoneIntegrity.of("[]"))
        assertEquals(ZoneIntegrity.CORRUPT, ZoneIntegrity.of("[{\"points\":"))
        assertEquals(ZoneIntegrity.PARTIAL, ZoneIntegrity.of("[{\"points\":[[1,1],[1,2],[2,2]]},{\"points\":[[1,\"x\"]]}]"))
    }
}
