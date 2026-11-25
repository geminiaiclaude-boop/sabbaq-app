import app.sabbaq.core.Bounds
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.EnginePolicy
import app.sabbaq.core.engine.RideApp
import app.sabbaq.core.engine.RideApps
import app.sabbaq.core.engine.SampleReplay
import app.sabbaq.core.engine.zones.CityIndex
import app.sabbaq.core.engine.zones.DistrictMatch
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

class City(val id: String, val lat: Double, val lng: Double, val index: PoiIndex, val size: Int, val districts: List<CityIndex.District>)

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
        // The city's district outlines as the phone keeps them (CityIndexStore, maps/sa/districts/<city>.json).
        val ds = File(File(args[2]).parentFile, "districts/$id.json").takeIf { it.isFile }
            ?.let { CityIndex.decodeDistricts(it.readText(Charsets.UTF_8))?.third }.orEmpty()
        City(id, (b[1] + b[3]) / 2, (b[0] + b[2]) / 2, PoiIndex(root), entries.size, ds)
    }
    println("cities ${cities.size}: " + cities.joinToString { "${it.id}=${it.size}/${it.districts.size}d" })
    var districtNanos = 0L
    var districtCalls = 0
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
        val district = if (plus == null && best?.second != "exact") {
            val t0 = System.nanoTime()
            val d = cities.firstNotNullOfOrNull { c -> DistrictMatch.find(dest, c.districts)?.let { c to it } }
            districtNanos += System.nanoTime() - t0; districtCalls++
            d
        } else null
        val kind = when {
            plus != null -> "plus_code"
            best?.second == "exact" -> "exact"
            district != null -> "district"
            code != null -> "national_code"
            best != null -> best.second
            else -> "not_found"
        }
        if (district != null) best = district.first to "district"
        outcome.merge(kind, 1, Int::plus)
        best?.let { byCity.merge(it.first.id, 1, Int::plus) }
        if (kind != "exact" && kind != "plus_code") notExact += "$kind | ${best?.first?.id ?: "-"} | $dest" +
            (district?.let { " => ${it.second.name}" } ?: "")
    }
    println("destinations (distinct) " + seen.size)
    println("OUTCOME " + outcome.entries.joinToString { "${it.key}=${it.value}" })
    println("CITY " + byCity.entries.joinToString { "${it.key}=${it.value}" })
    // The phone holds one city: the cost an offer waits is one search over that city's districts, keys already built.
    cities.maxByOrNull { it.districts.size }?.let { c ->
        val probe = "Bosna Grill بوسنا جريل, As Salamah"
        repeat(2000) { DistrictMatch.find(probe, c.districts) }
        val t0 = System.nanoTime()
        repeat(10000) { DistrictMatch.find(probe, c.districts) }
        println("district search on ${c.id} (${c.districts.size} districts): ${(System.nanoTime() - t0) / 10000 / 1000.0} us per offer")
    }
    notExact.sorted().forEach { println("   $it") }
}
