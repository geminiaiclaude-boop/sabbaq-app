package app.sabbaq.admin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * A country's default zones edited as text, as the removed web panel allowed
 * (2026-11-02): the same rules as the server's `private.zones_ok`, so a bad paste is refused
 * here with the zone and the reason instead of a bare server rejection.
 */
object AdminZoneText {
    /** The built-in tabs: SharedZones' own list, one source (audit 20 D-03). */
    val CATEGORIES = app.sabbaq.core.engine.zones.SharedZones.CATEGORIES
    private val CITY = Regex("^[a-z0-9_-]{1,40}$")

    /** Null when [text] is a valid zone list, else why not (Arabic or English); [categories] are the tabs a zone may take. */
    fun problem(text: String, ar: Boolean, categories: Collection<String> = CATEGORIES): String? {
        val root: JsonElement = runCatching { Json.parseToJsonElement(text.trim().ifEmpty { "[]" }) }.getOrNull()
            ?: return if (ar) "المحتوى ليس JSON صالحًا." else "The content is not valid JSON."
        val zones = root as? JsonArray ?: return if (ar) "المناطق يجب أن تكون قائمة JSON." else "The zones must be a JSON list."
        if (zones.size > AdminZones.MAX_ZONES) return if (ar) "${AdminZones.MAX_ZONES} منطقة على الأكثر لكل دولة." else "At most ${AdminZones.MAX_ZONES} zones per country."
        zones.forEachIndexed { i, e ->
            val label = if (ar) "المنطقة ${i + 1}" else "Zone ${i + 1}"
            val z = e as? JsonObject ?: return if (ar) "$label: يجب أن تكون كائنًا." else "$label: must be an object."
            val name = (z["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            if (name == null || name.length !in 1..60) return if (ar) "$label: الاسم من 1 إلى 60 حرفًا." else "$label: the name has 1 to 60 characters."
            z["active"]?.let { a -> if ((a as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == null) return if (ar) "$label: active يجب أن تكون true أو false." else "$label: active must be true or false." }
            z["city"]?.let { c ->
                val city = (c as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (city == null || !CITY.matches(city)) return if (ar) "$label: city معرّف المدينة بحروف إنجليزية صغيرة مثل riyadh، أو احذفه لكل الدولة." else "$label: city is a lowercase city id such as riyadh; leave it out for the whole country."
            }
            z["category"]?.let { c ->
                val cat = (c as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (cat !in categories) return if (ar) "$label: category واحد من ${categories.joinToString(" أو ")}." else "$label: category is one of ${categories.joinToString(", ")}."
            }
            val points = z["points"] as? JsonArray
            if (points == null || points.size !in 3..100) return if (ar) "$label: من 3 إلى 100 نقطة." else "$label: 3 to 100 points."
            points.forEach { p ->
                val pair = p as? JsonArray
                val lat = (pair?.getOrNull(0) as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
                val lng = (pair?.getOrNull(1) as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
                if (pair == null || pair.size != 2 || lat == null || lng == null || !lat.isFinite() || !lng.isFinite() || kotlin.math.abs(lat) > 90 || kotlin.math.abs(lng) > 180) {
                    return if (ar) "$label: كل نقطة [خط العرض, خط الطول] بأرقام صحيحة المدى." else "$label: every point is [latitude, longitude] with numbers in range."
                }
            }
        }
        return null
    }
}
