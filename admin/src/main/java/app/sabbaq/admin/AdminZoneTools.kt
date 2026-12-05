package app.sabbaq.admin

import app.sabbaq.core.engine.zones.ZoneCorners
import app.sabbaq.core.engine.zones.ZoneGeo
import app.sabbaq.core.maps.MapPack
import app.sabbaq.ui.EditableZone
import app.sabbaq.ui.map.GeoPoint
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The zone list's tools before publishing (audit 20 §8.9, §8.11, §8.12): standard GeoJSON in and out (geojson.io, QGIS),
 * each outline cut to the corners a zone may have and given the city whose map box holds it, and a place tried against the
 * draft to see which zones it falls in.
 */
object AdminZoneTools {
    private val json = Json { ignoreUnknownKeys = true }

    data class Imported(val zones: List<EditableZone>, val skipped: Int)

    /**
     * The polygons of a GeoJSON text (a FeatureCollection, a Feature, a Polygon or a MultiPolygon: each polygon's outer
     * ring), as zones; null when the text is not GeoJSON. A ring under 3 distinct corners is skipped and counted.
     */
    fun importGeoJson(text: String, cities: List<MapPack>, categories: List<String>): Imported? {
        val root = runCatching { json.parseToJsonElement(text.trim()) as? JsonObject }.getOrNull() ?: return null
        val type = root.str("type") ?: return null
        val features: List<JsonObject> = when (type) {
            "FeatureCollection" -> (root["features"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            "Feature" -> listOf(root)
            "Polygon", "MultiPolygon" -> listOf(buildJsonObject { put("type", "Feature"); put("geometry", root) })
            else -> return null
        }
        var skipped = 0
        val out = ArrayList<EditableZone>()
        features.forEachIndexed { n, f ->
            val geometry = f["geometry"] as? JsonObject
            val props = f["properties"] as? JsonObject
            val rings: List<JsonArray> = when (geometry?.str("type")) {
                "Polygon" -> listOfNotNull((geometry["coordinates"] as? JsonArray)?.firstOrNull() as? JsonArray)
                "MultiPolygon" -> (geometry["coordinates"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonArray)?.firstOrNull() as? JsonArray }
                else -> { skipped++; emptyList() }
            }
            rings.forEachIndexed { r, ring ->
                // GeoJSON writes [longitude, latitude] and closes the ring with its first corner again.
                val corners = ring.mapNotNull { p ->
                    val a = p as? JsonArray
                    val lng = (a?.getOrNull(0) as? JsonPrimitive)?.doubleOrNull
                    val lat = (a?.getOrNull(1) as? JsonPrimitive)?.doubleOrNull
                    if (lat != null && lng != null && lat in -90.0..90.0 && lng in -180.0..180.0) lat to lng else null
                }.let { if (it.size > 1 && it.first() == it.last()) it.dropLast(1) else it }.distinct()
                if (corners.size < 3) { skipped++; return@forEachIndexed }
                val fitted = ZoneCorners.fit(corners)
                val name = listOf("name:ar", "name_ar", "name", "name:en", "name_en", "title").firstNotNullOfOrNull { props?.str(it)?.trim()?.ifBlank { null } }
                    ?: "zone ${n + 1}" + if (rings.size > 1) "-${r + 1}" else ""
                val category = props?.str("category")?.takeIf { it in categories } ?: "other"
                out += EditableZone(name.take(80), active = true, points = fitted.map { GeoPoint(it.first, it.second) },
                    city = props?.str("city")?.takeIf { c -> cities.any { it.id == c } } ?: cityOf(fitted, cities), category = category)
            }
        }
        return Imported(out, skipped)
    }

    /** The city whose map box holds the outline's centre, else none (the whole country). */
    fun cityOf(points: List<Pair<Double, Double>>, cities: List<MapPack>): String {
        if (points.isEmpty()) return ""
        val lat = points.sumOf { it.first } / points.size
        val lng = points.sumOf { it.second } / points.size
        return cities.firstOrNull { it.bbox.size == 4 && lng in it.bbox[0]..it.bbox[2] && lat in it.bbox[1]..it.bbox[3] }?.id.orEmpty()
    }

    /** The list as a GeoJSON FeatureCollection, its fields kept in the properties so importing it back loses nothing. */
    fun exportGeoJson(zones: List<EditableZone>): String = buildJsonObject {
        put("type", "FeatureCollection")
        putJsonArray("features") {
            zones.filter { it.points.size >= 3 }.forEach { z ->
                add(buildJsonObject {
                    put("type", "Feature")
                    putJsonObject("properties") {
                        put("name", z.name); put("city", z.city); put("category", z.category.ifBlank { "other" })
                        if (z.id.isNotBlank()) put("id", z.id)
                        if (z.aliases.isNotEmpty()) putJsonArray("aliases") { z.aliases.forEach { add(it) } }
                    }
                    putJsonObject("geometry") {
                        put("type", "Polygon")
                        putJsonArray("coordinates") {
                            addJsonArray {
                                (z.points + z.points.first()).forEach { p -> addJsonArray { add(p.longitude); add(p.latitude) } }
                            }
                        }
                    }
                })
            }
        }
    }.toString()

    /** «24.7136, 46.6753», Arabic digits too, or a maps link with «@lat,lng» or «q=lat,lng». */
    fun parsePoint(text: String): Pair<Double, Double>? {
        val t = AdminInputs.normalizeDigits(text).replace('٫', '.').replace('،', ',')
        val m = Regex("(-?\\d{1,2}(?:\\.\\d+)?)\\s*,\\s*(-?\\d{1,3}(?:\\.\\d+)?)").find(t) ?: return null
        val lat = m.groupValues[1].toDoubleOrNull() ?: return null
        val lng = m.groupValues[2].toDoubleOrNull() ?: return null
        return if (lat in -90.0..90.0 && lng in -180.0..180.0) lat to lng else null
    }

    /** The zones of the draft (switched on or not) whose outline holds the point, by their index. */
    fun zonesAt(lat: Double, lng: Double, zones: List<EditableZone>): List<Int> = zones.indices.filter { i ->
        val z = zones[i]
        z.points.size >= 3 && ZoneGeo.contains(lat, lng, DoubleArray(z.points.size) { z.points[it].latitude }, DoubleArray(z.points.size) { z.points[it].longitude })
    }

    /** The zones whose name or one of whose other names is a whole word of [text] (a destination as a ride app writes it). */
    fun zonesNamed(text: String, zones: List<EditableZone>): List<Int> {
        val words = norm(text)
        if (words.isBlank()) return emptyList()
        return zones.indices.filter { i ->
            (listOf(zones[i].name) + zones[i].aliases).map(::norm).any { n -> n.length >= 2 && (" $words ").contains(" $n ") }
        }
    }

    private fun norm(s: String): String = s.lowercase().replace(Regex("[\\p{P}\\p{S}]"), " ").replace(Regex("\\s+"), " ").trim()

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
}
