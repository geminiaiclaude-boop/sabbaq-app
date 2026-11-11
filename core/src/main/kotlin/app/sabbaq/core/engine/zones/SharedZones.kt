package app.sabbaq.core.engine.zones

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * The administration's default exclude zones (migrations 0017, 0022) as one driver gets them: the
 * zones of the driver's city and the country-wide ones (no city), without those the driver switched
 * off for themselves. The city is the id of the driver's city map pack, found on the phone.
 */
object SharedZones {
    /** The categories the administration may give a zone, in the order the lists show them. */
    val CATEGORIES = listOf("airport", "hospital", "embassy", "government", "other")

    private val json = Json { ignoreUnknownKeys = true }

    private fun zones(zonesJson: String): List<JsonObject> =
        runCatching { json.parseToJsonElement(zonesJson).jsonArray.mapNotNull { it as? JsonObject } }.getOrDefault(emptyList())

    private fun JsonObject.text(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    fun cityOf(zone: JsonObject): String = zone.text("city")

    fun categoryOf(zone: JsonObject): String = zone.text("category").takeIf { it in CATEGORIES } ?: "other"

    /** Identifies one default zone for the driver's off list: its city and its name. */
    fun key(city: String, name: String): String = city.trim() + "|" + name.trim()

    fun keyOf(zone: JsonObject): String = key(cityOf(zone), zone.text("name"))

    /**
     * The zones [city] gets: its own and the country-wide ones. With the city unknown (no location
     * yet) the engine keeps every zone of the country, so a known excluded place is never missed.
     */
    fun forCity(zonesJson: String, city: String?): String {
        if (city.isNullOrBlank()) return zonesJson
        val all = zones(zonesJson)
        val kept = all.filter { cityOf(it).isEmpty() || cityOf(it) == city }
        return if (kept.size == all.size) zonesJson else JsonArray(kept).toString()
    }

    /** What the zones page lists: only the driver's city and the country-wide zones; none while the city is unknown. */
    fun listedFor(zonesJson: String, city: String?): List<JsonObject> =
        if (city.isNullOrBlank()) emptyList() else zones(zonesJson).filter { cityOf(it).isEmpty() || cityOf(it) == city }

    /**
     * Only the places the driver switched on ([onJson] lists their [key]s): every ready place is off until the driver
     * turns it on (owner, 2026-11-11: «لا شيء شغال افتراضيًا … هو يشغلها أو يتركها واقفة»).
     */
    fun onlyOn(zonesJson: String, onJson: String): String {
        val on = parseOff(onJson)
        if (on.isEmpty()) return "[]"
        return JsonArray(zones(zonesJson).filter { keyOf(it) in on }).toString()
    }

    /** Without the zones the driver switched off ([offJson] lists their [key]s). */
    fun withoutOff(zonesJson: String, offJson: String): String {
        val off = parseOff(offJson)
        if (off.isEmpty()) return zonesJson
        val all = zones(zonesJson)
        val kept = all.filter { keyOf(it) !in off }
        return if (kept.size == all.size) zonesJson else JsonArray(kept).toString()
    }

    fun parseOff(offJson: String): Set<String> =
        runCatching { json.parseToJsonElement(offJson).jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull }.toSet() }.getOrDefault(emptySet())

    fun writeOff(keys: Set<String>): String = JsonArray(keys.sorted().map { JsonPrimitive(it) }).toString()
}
