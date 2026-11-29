package app.sabbaq.admin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.abs
import kotlin.math.cos

/**
 * What a zone list would do before it is published to every driver of a country (audit 20 H-03). A list passed when
 * one of its zones was drawn, so a crossed outline (whose inside the ray test gets wrong), a zero-area one, a point
 * outside the country or with latitude and longitude swapped, reached the fleet. Those are refused; a zone larger than
 * a district or a name twice in one city is said in the confirmation, with what is added, changed and removed.
 */
object AdminZoneGeometry {
    /** Rough boxes of the two countries (latitude, longitude): a point outside one is a slip of the finger or swapped. */
    private val BOUNDS = mapOf("SA" to (16.0..33.0 to 34.0..56.0), "JO" to (29.0..34.0 to 34.0..40.0))
    /** Larger than this is a city, not a place (km²): said, not refused (an airport zone may be large). */
    const val LARGE_KM2 = 500.0
    private val json = Json { ignoreUnknownKeys = true }

    /** [errorAt] holds, for each error, the index of its zone in the list (-1 for none), to open that zone from it. */
    data class Check(val errors: List<String>, val warnings: List<String>, val errorAt: List<Int> = emptyList()) {
        /** The zones with an error, each once. */
        val badZones: Set<Int> get() = errorAt.filter { it >= 0 }.toSet()
    }
    data class Diff(val added: Int, val changed: Int, val removed: Int)

    private class Zone(val key: String, val name: String, val city: String, val points: List<Pair<Double, Double>>, val raw: JsonObject)

    private fun zones(text: String): List<Zone> = runCatching { json.parseToJsonElement(text.ifBlank { "[]" }) as JsonArray }.getOrNull().orEmpty()
        .mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val name = (o["name"] as? JsonPrimitive)?.content.orEmpty().trim()
            val pts = (o["points"] as? JsonArray).orEmpty().mapNotNull { p ->
                val a = p as? JsonArray
                val lat = (a?.getOrNull(0) as? JsonPrimitive)?.doubleOrNull
                val lng = (a?.getOrNull(1) as? JsonPrimitive)?.doubleOrNull
                if (lat != null && lng != null) lat to lng else null
            }
            val id = app.sabbaq.core.engine.zones.SharedZones.idOf(o)
            Zone(id.ifEmpty { "name:" + name.lowercase() }, name, (o["city"] as? JsonPrimitive)?.content.orEmpty(), pts, o)
        }

    fun check(text: String, country: String, ar: Boolean): Check {
        val errors = ArrayList<String>()
        val errorAt = ArrayList<Int>()
        val warnings = ArrayList<String>()
        val box = BOUNDS[country]
        val list = zones(text)
        list.forEachIndexed { i, z ->
            val label = z.name.ifEmpty { if (ar) "المنطقة ${i + 1}" else "Zone ${i + 1}" }
            if (z.points.size < 3) return@forEachIndexed
            if (box != null) {
                val out = z.points.filterNot { (lat, lng) -> lat in box.first && lng in box.second }
                if (out.isNotEmpty()) {
                    val swapped = out.all { (lat, lng) -> lng in box.first && lat in box.second }
                    errorAt += i
                    errors += if (swapped) (if (ar) "«$label»: خط العرض والطول مقلوبان (النقطة [خط العرض, خط الطول])." else "«$label»: latitude and longitude are swapped (a point is [latitude, longitude]).")
                        else (if (ar) "«$label»: ${out.size} من نقاطها خارج الدولة." else "«$label»: ${out.size} of its points are outside the country.")
                }
            }
            val km2 = areaKm2(z.points)
            if (km2 * 1_000_000 < 1.0 || crosses(z.points)) errorAt += i
            if (km2 * 1_000_000 < 1.0) errors += if (ar) "«$label»: مساحتها صفر (نقاط متطابقة أو على خط واحد)." else "«$label»: it has no area (points on one spot or one line)."
            else if (crosses(z.points)) errors += if (ar) "«$label»: حدودها تتقاطع مع نفسها؛ أعد رسمها بلا تقاطع." else "«$label»: its outline crosses itself; draw it again without a crossing."
            else if (km2 > LARGE_KM2) warnings += if (ar) "«$label»: مساحتها ${km2.toInt()} كم²، أكبر من حي." else "«$label»: ${km2.toInt()} km², larger than a district."
        }
        list.groupBy { it.city to it.name.lowercase() }.filter { it.key.second.isNotEmpty() && it.value.size > 1 }.forEach { (k, v) ->
            warnings += if (ar) "«${v.first().name}» مكررة ${v.size} مرات${if (k.first.isNotEmpty()) " في ${k.first}" else ""}." else "«${v.first().name}» appears ${v.size} times${if (k.first.isNotEmpty()) " in ${k.first}" else ""}."
        }
        return Check(errors, warnings, errorAt)
    }

    /** What the new list adds, changes and removes against the loaded one (a zone is its lasting id, else its name). */
    fun diff(base: String, next: String): Diff {
        val before = zones(base).associateBy { it.key }
        val after = zones(next).associateBy { it.key }
        return Diff(added = after.keys.count { it !in before }, removed = before.keys.count { it !in after },
            changed = after.count { (k, z) -> before[k]?.let { it.raw != z.raw } == true })
    }

    /** The outline's area in km², on a local flat projection (fine at a zone's size). */
    internal fun areaKm2(points: List<Pair<Double, Double>>): Double {
        if (points.size < 3) return 0.0
        val lat0 = points.sumOf { it.first } / points.size
        val kx = 111.320 * cos(Math.toRadians(lat0))
        val ky = 110.540
        var s = 0.0
        for (i in points.indices) {
            val (la1, lo1) = points[i]
            val (la2, lo2) = points[(i + 1) % points.size]
            s += (lo1 * kx) * (la2 * ky) - (lo2 * kx) * (la1 * ky)
        }
        return abs(s) / 2
    }

    /** Whether two edges that do not share a corner cross. */
    internal fun crosses(points: List<Pair<Double, Double>>): Boolean {
        val n = points.size
        if (n < 4) return false
        fun edge(i: Int) = points[i] to points[(i + 1) % n]
        for (i in 0 until n) for (j in i + 1 until n) {
            if (j == i + 1 || (i == 0 && j == n - 1)) continue
            val (a, b) = edge(i)
            val (c, d) = edge(j)
            if (properCross(a, b, c, d)) return true
        }
        return false
    }

    private fun orient(a: Pair<Double, Double>, b: Pair<Double, Double>, c: Pair<Double, Double>): Double =
        (b.second - a.second) * (c.first - a.first) - (b.first - a.first) * (c.second - a.second)

    private fun properCross(a: Pair<Double, Double>, b: Pair<Double, Double>, c: Pair<Double, Double>, d: Pair<Double, Double>): Boolean {
        val o1 = orient(a, b, c); val o2 = orient(a, b, d); val o3 = orient(c, d, a); val o4 = orient(c, d, b)
        return o1 * o2 < 0 && o3 * o4 < 0
    }
}
