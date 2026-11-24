import app.sabbaq.core.Bounds
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.EnginePolicy
import app.sabbaq.core.engine.RideApp
import app.sabbaq.core.engine.RideApps
import app.sabbaq.core.engine.SampleReplay
import app.sabbaq.core.engine.zones.PlusCodes
import app.sabbaq.core.engine.zones.PoiIndex
import app.sabbaq.core.engine.zones.ZoneCacheWarm
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Where the engine places each destination of the fleet's real Jeeny offer cards (owner 2026-11-24: every unknown
 * of Sabbaq's has a cause to fix). The place cache is filled from every city's names file over the whole city, as a
 * phone with a zone covering its city has it, and each destination is looked up the way ZoneEngine.locate does:
 * exact, fuzzy (a guess that never rejects), Plus Code, national address, or not found, with the text of every
 * one not found exactly so each can be traced to its cause.
 * Usage: PlaceReplay <samples.json> <policy.json> <names dir> <cities_sa.json>
 */
val NAMED = Regex("^[a-z]+(_[a-z0-9]+)+$")

class City(val id: String, val lat: Double, val lng: Double, val index: PoiIndex, val size: Int)

fun main(args: Array<String>) {
    val policy = EnginePolicy.parse(Json.parseToJsonElement(File(args[1]).readText(Charsets.UTF_8)) as JsonObject).getOrThrow()
    val cfg = EngineConfig(policy = policy)
    val cities = Json.parseToJsonElement(File(args[3]).readText(Charsets.UTF_8)).jsonObject["cities"]!!.jsonArray.mapNotNull { c ->
        val o = c.jsonObject
        val id = o["id"]!!.jsonPrimitive.content
        val f = File(args[2], "$id.json").takeIf { it.isFile } ?: return@mapNotNull null
        val b = o["bbox"]!!.jsonArray.map { it.jsonPrimitive.double }
        val box = listOf(doubleArrayOf(b[1], b[0]), doubleArrayOf(b[1], b[2]), doubleArrayOf(b[3], b[2]), doubleArrayOf(b[3], b[0]))
        val names = ZoneCacheWarm.parseCityNames(f.readText(Charsets.UTF_8), box) ?: return@mapNotNull null
        val entries = ZoneCacheWarm.newEntries(names, emptySet())
        val root = JsonObject(entries.mapValues { (_, n) ->
            JsonObject(mapOf("points" to JsonArray(n.points.map { p -> JsonObject(mapOf("lat" to JsonPrimitive(p[0]), "lng" to JsonPrimitive(p[1]))) })))
        })
        City(id, (b[1] + b[3]) / 2, (b[0] + b[2]) / 2, PoiIndex(root), entries.size)
    }
    println("cities ${cities.size}: " + cities.joinToString { "${it.id}=${it.size}" })
    val samples = Json.parseToJsonElement(File(args[0]).readText(Charsets.UTF_8)).jsonArray
    val outcome = LinkedHashMap<String, Int>()
    val byCity = LinkedHashMap<String, Int>()
    val notExact = ArrayList<String>()
    val seen = HashSet<String>()
    for (r in samples) {
        val o = r.jsonObject
        val texts = ArrayList<String>()
        val nodes = o["nodes"]?.jsonArray?.mapNotNull { n ->
            val m = n.jsonObject
            if (m["c"]?.jsonPrimitive?.contentOrNull == "SabbaqRead") return@mapNotNull null
            val b = m["b"]!!.jsonArray.map { it.jsonPrimitive.int }
            val t = m["t"]?.jsonPrimitive?.contentOrNull
            t?.let { texts += it }
            val named = t != null && NAMED.matches(t)
            SampleReplay.Node(if (named) null else t, m["c"]?.jsonPrimitive?.contentOrNull,
                m["v"]?.jsonPrimitive?.contentOrNull?.ifEmpty { null }, m["k"]?.jsonPrimitive?.boolean ?: false,
                m["e"]?.jsonPrimitive?.boolean ?: true, Bounds(b[0], b[1], b[2], b[3]), m["d"]!!.jsonPrimitive.int, if (named) t else null,
                m["p"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: -1)
        } ?: continue
        if (texts.none { it.startsWith("قبول العرض") || it == "ride_offer_btn_accept" }) continue
        val root = SampleReplay.tree(nodes) ?: continue
        val ride = RideApps.read(RideApp.JEENY, root, maxOf(root.bounds().bottom, 1), cfg, null, { 0L },
            collectAddresses = true, minutesSettled = true, appVersion = o["target_app_version"]?.jsonPrimitive?.contentOrNull)
        val dest = ride?.destination?.takeIf { it.isNotBlank() && ride.acceptNode != null && !ride.addressAmbiguous }
        if (dest == null) { outcome.merge("no_destination_read", 1, Int::plus); continue }
        // One destination once: the phone looks a text up on its first offer and keeps the answer.
        if (!seen.add(dest)) continue
        var best: Pair<City, String>? = null
        for (c in cities) {
            val res = c.index.resolve(dest, c.lat, c.lng, 60.0, policy.skeletonWords)
            val kind = res.matchType ?: continue
            if (res.point == null) continue
            if (best == null || (kind == "exact" && best.second != "exact")) best = c to kind
            if (kind == "exact") break
        }
        val plus = cities.firstNotNullOfOrNull { c -> PlusCodes.resolve(c.lat, c.lng, dest) }
        val code = PlusCodes.nationalCode(dest)
        val kind = when {
            plus != null -> "plus_code"
            best?.second == "exact" -> "exact"
            code != null -> "national_code"
            best != null -> best.second
            else -> "not_found"
        }
        outcome.merge(kind, 1, Int::plus)
        best?.let { byCity.merge(it.first.id, 1, Int::plus) }
        if (kind != "exact" && kind != "plus_code") notExact += "$kind | ${best?.first?.id ?: "-"} | $dest"
    }
    println("destinations (distinct) " + seen.size)
    println("OUTCOME " + outcome.entries.joinToString { "${it.key}=${it.value}" })
    println("CITY " + byCity.entries.joinToString { "${it.key}=${it.value}" })
    notExact.sorted().forEach { println("   $it") }
}
