package app.sabbaq.core.engine.zones

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * A zone as a circle around one point (audit 32-07): [SIDES] corners at [radiusKm] around the centre, the polygon every
 * zone already is, so the engine, the place warming and the server's zone rules (`private.zones_ok`) take it as drawn.
 * The same formula as the server's ready places (0154).
 */
object ZoneCircle {
    const val SIDES = 24
    const val MIN_KM = 0.2
    const val MAX_KM = 15.0

    fun points(lat: Double, lng: Double, radiusKm: Double): List<Pair<Double, Double>> {
        val r = radiusKm.coerceIn(MIN_KM, MAX_KM)
        val dLat = r / 110.54
        val dLng = r / (111.32 * cos(lat * PI / 180.0)).coerceAtLeast(1e-6)
        return (0 until SIDES).map { i ->
            val a = 2.0 * PI * i / SIDES
            (lat + dLat * cos(a)) to (lng + dLng * sin(a))
        }
    }
}

/** What a stored zone list is (audit 32-07): nothing, every zone readable, some dropped, or nothing readable at all. */
enum class ZoneIntegrity { EMPTY, VALID, PARTIAL, CORRUPT;
    companion object {
        /**
         * A broken list never turns offers down (rule 1.5: the zone stage accepts what it cannot read); it is said to the
         * driver instead, so a list that silently stopped working is seen and drawn again.
         */
        fun of(zonesJson: String): ZoneIntegrity {
            if (zonesJson.isBlank()) return EMPTY
            val items = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(zonesJson) as? kotlinx.serialization.json.JsonArray }
                .getOrNull() ?: return CORRUPT
            if (items.isEmpty()) return EMPTY
            val usable = items.count { item ->
                val pts = ((item as? kotlinx.serialization.json.JsonObject)?.get("points") as? kotlinx.serialization.json.JsonArray) ?: return@count false
                pts.size >= 3 && pts.all { p ->
                    val a = p as? kotlinx.serialization.json.JsonArray
                    a != null && a.size >= 2 && (a[0] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()?.isFinite() == true &&
                        (a[1] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()?.isFinite() == true
                }
            }
            return when (usable) { items.size -> VALID; 0 -> CORRUPT; else -> PARTIAL }
        }
    }
}
