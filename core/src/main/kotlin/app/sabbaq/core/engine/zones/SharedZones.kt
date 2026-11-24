package app.sabbaq.core.engine.zones

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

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

    /** A tab the administration added beside the built-in ones (migration 0121): its id and its name in both languages. */
    data class Category(val id: String, val ar: String, val en: String)

    /** The server's rules for the administration's tabs (private.zone_categories_ok, 0121). */
    const val MAX_CUSTOM_CATEGORIES = 30
    const val MAX_CATEGORY_NAME = 30
    private val CATEGORY_ID = Regex("^[a-z0-9_-]{1,30}$")

    fun validCategoryId(id: String): Boolean = CATEGORY_ID.matches(id) && id !in CATEGORIES

    /** The administration's tabs from the policy; a malformed, built-in or repeated one is left out. */
    fun customCategories(categoriesJson: String): List<Category> =
        runCatching { json.parseToJsonElement(categoriesJson).jsonArray }.getOrNull().orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val c = Category(o.text("id"), o.text("ar"), o.text("en"))
            c.takeIf { validCategoryId(it.id) && it.ar.length in 1..MAX_CATEGORY_NAME && it.en.length in 1..MAX_CATEGORY_NAME }
        }.distinctBy { it.id }.take(MAX_CUSTOM_CATEGORIES)

    fun writeCategories(list: List<Category>): String =
        JsonArray(list.map { c -> buildJsonObject { put("id", c.id); put("ar", c.ar.trim()); put("en", c.en.trim()) } }).toString()

    /** Every tab in its order: the built-in ones, then the administration's, and «other» last. */
    fun order(custom: List<Category>): List<String> = CATEGORIES.filter { it != "other" } + custom.map { it.id } + "other"

    /** A zone's tab among [known] (from [order]); a missing or unknown one is «other», as an older phone shows it. */
    fun categoryOf(category: String, known: Collection<String>): String = category.trim().takeIf { it in known } ?: "other"

    /** Identifies one default zone for the driver's off list: its city and its name. */
    fun key(city: String, name: String): String = city.trim() + "|" + name.trim()

    fun keyOf(zone: JsonObject): String = key(cityOf(zone), zone.text("name"))

    /**
     * The zone's lasting id, given when the administration saves it (AdminZones.withIds); blank for a zone saved
     * before ids. A place switched on by its id stays on when its name is corrected (audit A2-19: a spelling fix
     * turned it off for every driver).
     */
    fun idOf(zone: JsonObject): String = zone.text("id").takeIf { ZONE_ID.matches(it) }.orEmpty()

    private val ZONE_ID = Regex("^[a-z0-9]{6,32}$")

    /** The key the driver's list stores for a place: «#id» when it has one, else its city and name. */
    fun keyFor(id: String, city: String, name: String): String = if (ZONE_ID.matches(id)) "#$id" else key(city, name)

    /** Every key a stored list may hold for [zone]: its id's, and its city and name's from before ids. */
    fun keysOf(zone: JsonObject): List<String> = listOfNotNull(idOf(zone).takeIf { it.isNotEmpty() }?.let { "#$it" }, keyOf(zone))

    /** The same, for a place the screens hold by its fields. */
    fun keysFor(id: String, city: String, name: String): List<String> =
        listOfNotNull(id.takeIf { ZONE_ID.matches(it) }?.let { "#$it" }, key(city, name))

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
        return JsonArray(zones(zonesJson).filter { z -> keysOf(z).any { it in on } }).toString()
    }

    /** Without the zones the driver switched off ([offJson] lists their [key]s). */
    fun withoutOff(zonesJson: String, offJson: String): String {
        val off = parseOff(offJson)
        if (off.isEmpty()) return zonesJson
        val all = zones(zonesJson)
        val kept = all.filter { z -> keysOf(z).none { it in off } }
        return if (kept.size == all.size) zonesJson else JsonArray(kept).toString()
    }

    fun parseOff(offJson: String): Set<String> =
        runCatching { json.parseToJsonElement(offJson).jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull }.toSet() }.getOrDefault(emptySet())

    fun writeOff(keys: Set<String>): String = JsonArray(keys.sorted().map { JsonPrimitive(it) }).toString()
}
