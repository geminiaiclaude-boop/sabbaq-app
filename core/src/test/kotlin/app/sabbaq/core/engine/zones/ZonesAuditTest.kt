package app.sabbaq.core.engine.zones

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The batch-12 audit's zone findings (docs/AUDIT_BATCH12_VERDICTS.md), each failing on the old code. */
class ZonesAuditTest {
    private val square = listOf(doubleArrayOf(24.0, 46.0), doubleArrayOf(24.0, 46.1), doubleArrayOf(24.1, 46.1), doubleArrayOf(24.1, 46.0))

    /** A2-18: the names file read with JSON's spacing, and a cut file is no file, not a throw. */
    @Test fun a2_18_names_file_spacing_and_cuts() {
        val spaced = """{"v": 1, "n": [ [ ["Olaya St"], [2405000, 4605000] ] ]}"""
        assertEquals(listOf("Olaya St"), ZoneCacheWarm.parseCityNames(spaced, square)!!.map { it.name })
        assertNull(ZoneCacheWarm.parseCityNames("""{"v":1,"n":[[["Ola""", square))
        assertNull(ZoneCacheWarm.parseCityNames("""{"v":1,"n":[[["a\u00""", square))
    }

    /** A2-18: an L-shaped zone smaller than one step still has a point inside it. */
    @Test fun a2_18_a_small_l_shape_has_a_point() {
        val l = listOf(doubleArrayOf(24.0, 46.0), doubleArrayOf(24.0, 46.0006), doubleArrayOf(24.0001, 46.0006),
            doubleArrayOf(24.0001, 46.0001), doubleArrayOf(24.0006, 46.0001), doubleArrayOf(24.0006, 46.0))
        val points = ZoneCacheWarm.grid(l)
        assertTrue(points.isNotEmpty())
        assertTrue(points.all { ZoneGeo.contains(it[0], it[1], DoubleArray(l.size) { i -> l[i][0] }, DoubleArray(l.size) { i -> l[i][1] }) })
    }

    /** A2-13: two opposite points give a distance, never NaN; A2-16: a word with a number is no national code. */
    @Test fun a2_13_and_a2_16_edges() {
        assertFalse(ZoneGeo.haversineKm(0.0, 0.0, 0.0, 180.0).isNaN())
        assertNull(PlusCodes.nationalCode("Exit2030"))
        assertEquals("rrrd2929", PlusCodes.nationalCode("RRRD2929"))
    }

    /** A2-19: a place switched on by its id stays on when its name is corrected; one switched on before ids still is. */
    @Test fun a2_19_a_renamed_place_stays_on() {
        val pts = "[[24.0,46.0],[24.0,46.1],[24.1,46.1]]"
        val renamed = """[{"id":"abc123def456","city":"riyadh","name":"King Khalid Airport","points":$pts}]"""
        assertEquals(1, ZoneGeo.polygons(SharedZones.onlyOn(renamed, """["#abc123def456"]""")).size)
        assertEquals(1, ZoneGeo.polygons(SharedZones.onlyOn(renamed, """["riyadh|King Khalid Airport"]""")).size)
        assertEquals(0, ZoneGeo.polygons(SharedZones.onlyOn(renamed, """["riyadh|King Khaled Airport"]""")).size)
        assertEquals("#abc123def456", SharedZones.keyFor("abc123def456", "riyadh", "x"))
    }
}
