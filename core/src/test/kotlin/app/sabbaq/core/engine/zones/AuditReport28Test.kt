package app.sabbaq.core.engine.zones

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit 28 (zones at run time, places and the map): the parts that live in the core. */
class AuditReport28Test {
    private fun fix(atMs: Long, acc: Float?, lat: Double = 24.7, lng: Double = 46.7) = FixChoice.Fix(lat, lng, atMs, acc)

    @Test
    fun m04_a_coarse_or_older_fix_does_not_replace_a_fresh_gps_one() {
        val gps = fix(100_000L, 8f)
        // A network fix taken a minute earlier, 1.2 km wide: kept out (it replaced the GPS fix before).
        assertFalse(FixChoice.better(fix(40_000L, 1_200f), gps))
        // A newer network fix far less accurate than the GPS one: kept out too.
        assertFalse(FixChoice.better(fix(105_000L, 1_200f), gps))
        // Newer and about as good, or more accurate: taken.
        assertTrue(FixChoice.better(fix(105_000L, 30f), gps))
        assertTrue(FixChoice.better(fix(90_000L, 4f), gps))
        // Minutes newer: taken whatever its accuracy, the driver may have moved.
        assertTrue(FixChoice.better(fix(100_000L + FixChoice.SIGNIFICANTLY_NEWER_MS + 1, 1_500f), gps))
        assertTrue(FixChoice.better(fix(1L, null), null))
    }

    @Test
    fun m04_m06_no_position_is_never_saved_as_one() {
        assertFalse(FixChoice.usable(0.0, 0.0))
        assertFalse(FixChoice.usable(Double.NaN, 46.7))
        assertFalse(FixChoice.usable(24.7, Double.POSITIVE_INFINITY))
        assertFalse(FixChoice.usable(124.7, 46.7))
        assertTrue(FixChoice.usable(24.7, 46.7))
        assertFalse(FixChoice.better(fix(200_000L, 3f, 0.0, 0.0), fix(100_000L, 50f)))
    }

    @Test
    fun h05_two_cached_keys_with_one_name_are_one_row() {
        // Two keys, one display name (a street cached under its Arabic and Latin keys): two rows with the same LazyColumn
        // key crashed the names list.
        val cache = Json.parseToJsonElement("""{
            "olaya st":{"name":"طريق العليا","points":[{"lat":24.70,"lng":46.68}]},
            "طريق العليا":{"name":"طريق العليا","points":[{"lat":24.71,"lng":46.69}]},
            "king fahd":{"name":"طريق الملك فهد","points":[{"lat":24.72,"lng":46.70}]}
        }""").jsonObject
        val polygon = listOf(doubleArrayOf(24.6, 46.6), doubleArrayOf(24.6, 46.8), doubleArrayOf(24.8, 46.8), doubleArrayOf(24.8, 46.6))
        val names = ZoneCacheWarm.namesInside(cache, polygon)
        assertEquals(names.map { it.name }.distinct(), names.map { it.name })
        assertEquals(2, names.size)
        assertEquals("both keys' points are kept", 2, names.first { it.name == "طريق العليا" }.points.size)
    }

    @Test
    fun m09_the_watch_forgets_the_last_account() {
        val watch = ExcludeZoneWatch { 1_000L }
        watch.recordAccepted("مطار الملك خالد")
        assertTrue(watch.exportAccepted().isNotEmpty())
        watch.clear()
        assertTrue(watch.exportAccepted().isEmpty())
    }
}
