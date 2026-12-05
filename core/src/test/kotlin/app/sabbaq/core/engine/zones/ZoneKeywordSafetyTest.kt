package app.sabbaq.core.engine.zones

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** Audit report 31-06: a road that also runs outside the zone is never pre-chosen as the zone's keyword. */
class ZoneKeywordSafetyTest {
    private val square = listOf(doubleArrayOf(24.0, 46.0), doubleArrayOf(24.0, 46.1), doubleArrayOf(24.1, 46.1), doubleArrayOf(24.1, 46.0))

    @Test fun a_crossing_road_is_suggested_but_not_safe() {
        val cache = Json.parseToJsonElement("""{
            "olaya": {"name": "Olaya St", "lat": 24.05, "lng": 46.05},
            "king fahd rd": {"name": "King Fahd Rd", "points": [{"lat": 24.05, "lng": 46.05}, {"lat": 24.5, "lng": 46.5}]}
        }""") as JsonObject
        val inside = ZoneCacheWarm.namesInside(cache, square)
        assertEquals(listOf("King Fahd Rd", "Olaya St"), ZoneCacheWarm.suggestions(inside, ""))
        assertEquals(listOf("Olaya St"), ZoneCacheWarm.safeSuggestions(inside, ""))
        assertEquals(1, inside.first { it.name == "King Fahd Rd" }.outside)
    }
}
