package app.sabbaq.core.engine.zones

import app.sabbaq.core.engine.DecisionEngine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.math.sqrt

/** A street or place name found inside a zone, with its points inside the zone. */
/**
 * A name inside a zone: its points inside, and how many of its other known points lie outside (audit 31-06). A name
 * with points outside (a road that crosses the zone) is no keyword for it: as a keyword it would match offers to the
 * parts outside too.
 */
data class ZoneName(val name: String, val points: List<DoubleArray>, val outside: Int = 0) {
    val crossesZone: Boolean get() = outside > 0
}

/**
 * The reference engine's zone cache warming (`ZH.resolver`, `fragment.factory`): before a zone is
 * switched on, the named streets, amenities, shops, tourism and offices inside it are fetched from
 * OpenStreetMap (Overpass) and stored in the address → point cache, so an offer naming any of them
 * is placed at once. When OpenStreetMap names nothing, up to 24 grid points inside the zone are
 * reverse geocoded instead (60 calls at most). Pure parts; the app does the network.
 */
object ZoneCacheWarm {
    /** `fragment.process`: Overpass servers, tried in order, each by POST then GET, twice over. */
    val OVERPASS_URLS = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
        "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
    )
    const val MAX_CALLS = 60
    const val GRID_MAX = 24

    /** Retries after a warming the map servers did not answer: 30 s, 2 min, 10 min (owner, 2026-11-02). */
    val RETRY_DELAYS_MS = listOf(30_000L, 120_000L, 600_000L)

    /** A warming is done only when it ran and the map servers answered; else it is tried again. */
    fun warmDone(ran: Boolean, serversAnswered: Boolean): Boolean = ran && serversAnswered

    /** A zone's corners as a stored key, to retry its warming after the app restarts. */
    fun cornersKey(polygon: List<DoubleArray>): String =
        polygon.joinToString(";") { app.sabbaq.core.Platform.fixed(it[0], 6) + "," + app.sabbaq.core.Platform.fixed(it[1], 6) }

    /** The corners back from [cornersKey], or null when the key is not a polygon. */
    fun parseCornersKey(key: String): List<DoubleArray>? {
        val pts = key.split(';').map { p -> p.split(',').mapNotNull { it.toDoubleOrNull() } }
        if (pts.size < 3 || pts.any { it.size != 2 }) return null
        return pts.map { doubleArrayOf(it[0], it[1]) }
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val GENERIC = setOf("unnamed road", "unnamed", "no name", "بدون اسم", "بدون اسم.", "road", "street", "طريق", "شارع")
    // The Open Location Code alphabet only (audit 27 N-06: «cafe+bar», «gym+spa» are names and were dropped as codes).
    private val PLUS_CODE = Regex("^[23456789cfghjmpqrvwx]{2,8}\\+[23456789cfghjmpqrvwx]{2,3}$")
    private val NAME_TAGS = listOf("name", "name:en", "name:ar", "int_name")

    /** `ZH.observer`: too short, a generic word, a plus code, or only digits: not a usable name. */
    fun junk(name: String): Boolean {
        val s = name.trim().lowercase()
        if (s.length < 3 || s in GENERIC) return true
        if (PLUS_CODE.matches(s.replace(" ", ""))) return true
        val solid = s.count { !it.isWhitespace() }
        return solid > 0 && s.count { it.isDigit() } == solid
    }

    /** `fragment.factory`: the Overpass query for every named way and place inside [polygon]. */
    fun overpassQuery(polygon: List<DoubleArray>): String {
        val poly = polygon.joinToString(" ") { "${it[0]} ${it[1]}" }
        return """
            [out:json][timeout:25];
            (
              way["highway"]["name"](poly:"$poly");
              node["amenity"]["name"](poly:"$poly");
              way["amenity"]["name"](poly:"$poly");
              node["shop"]["name"](poly:"$poly");
              way["shop"]["name"](poly:"$poly");
              node["tourism"]["name"](poly:"$poly");
              way["tourism"]["name"](poly:"$poly");
              node["office"]["name"](poly:"$poly");
            );
            out geom 1500;
        """.trimIndent()
    }

    /**
     * `fragment.factory` + `fragment.connect`: each name (its `name`, `name:en`, `name:ar` and
     * `int_name`) with the element's points that lie inside [polygon]; elements outside are dropped.
     */
    fun parseOverpass(body: String, polygon: List<DoubleArray>): List<ZoneName> {
        val elements = runCatching { json.parseToJsonElement(body).jsonObject["elements"]?.jsonArray }.getOrNull() ?: return emptyList()
        val byName = LinkedHashMap<String, MutableList<DoubleArray>>()
        val seen = HashSet<String>()
        fun seenPoint(name: String, p: DoubleArray) = seen.add(name + "@" + p[0] + "," + p[1])
        for (e in elements) {
            val o = e as? JsonObject ?: continue
            val tags = o["tags"] as? JsonObject ?: continue
            // One element of another shape is skipped, never the whole answer (audit M-13).
            val lat = (o["lat"] as? JsonPrimitive)?.doubleOrNull
            val lon = (o["lon"] as? JsonPrimitive)?.doubleOrNull
            val pts = if (lat != null && lon != null) {
                if (inside(lat, lon, polygon)) listOf(doubleArrayOf(lat, lon)) else emptyList()
            } else {
                (o["geometry"] as? JsonArray).orEmpty().mapNotNull { g ->
                    val p = g as? JsonObject ?: return@mapNotNull null
                    val a = p["lat"]?.asPrimitive?.doubleOrNull
                    val b = p["lon"]?.asPrimitive?.doubleOrNull
                    if (a == null || b == null || !inside(a, b, polygon)) null else doubleArrayOf(a, b)
                }
            }
            if (pts.isEmpty()) continue
            for (tag in NAME_TAGS) {
                val name = tags[tag]?.asPrimitive?.contentOrNull?.trim().orEmpty()
                if (name.isEmpty()) continue
                val list = byName.getOrPut(name) { ArrayList() }
                for (p in pts) if (seenPoint(name, p)) list += p
            }
        }
        return byName.map { (name, pts) -> ZoneName(name, pts) }
    }

    /**
     * The names inside [polygon] from a city names file (scripts/maps/build_street_names.py:
     * `{"v":1,"n":[[["name","name:ar",…],[lat*1e5,lon*1e5,…]],…]}`), each with its points inside the zone.
     * Read in one pass over the text without building a JSON tree, so a 3 MB city stays light on the phone;
     * null when the text is not such a file.
     */
    fun parseCityNames(body: String, polygon: List<DoubleArray>): List<ZoneName>? =
        // A cut or foreign file is no names file: null, never a throw into the warm-up (audit A2-18).
        try { readCityNames(body, polygon) } catch (e: RuntimeException) { null }

    private fun readCityNames(body: String, polygon: List<DoubleArray>): List<ZoneName>? {
        if (polygon.size < 3) return emptyList()
        val lats = DoubleArray(polygon.size) { polygon[it][0] }
        val lngs = DoubleArray(polygon.size) { polygon[it][1] }
        val minLat = lats.min(); val maxLat = lats.max(); val minLng = lngs.min(); val maxLng = lngs.max()
        val r = CityNamesReader(body)
        if (!r.seekList("n")) return null
        val byName = LinkedHashMap<String, MutableList<DoubleArray>>()
        val seen = HashSet<String>()
        fun seenPoint(name: String, p: DoubleArray) = seen.add(name + "@" + p[0] + "," + p[1])
        val labels = ArrayList<String>(4)
        val points = ArrayList<DoubleArray>()
        while (r.skipSpace() == '[') {
            r.expect('['); r.expect('[')
            labels.clear(); points.clear()
            while (r.skipSpace().let { it != ']' && it != CityNamesReader.END }) { labels += r.string(); r.comma() }
            r.expect(']'); r.comma(); r.expect('[')
            while (r.skipSpace().let { it != ']' && it != CityNamesReader.END }) {
                val lat = r.int() / 1e5; r.comma()
                val lng = r.int() / 1e5; r.comma()
                if (lat in minLat..maxLat && lng in minLng..maxLng && ZoneGeo.contains(lat, lng, lats, lngs)) points += doubleArrayOf(lat, lng)
            }
            r.expect(']'); r.expect(']'); r.comma()
            if (points.isEmpty()) continue
            for (label in labels) {
                val name = label.trim()
                if (name.isEmpty()) continue
                val list = byName.getOrPut(name) { ArrayList() }
                for (p in points) if (seenPoint(name, p)) list += p
            }
        }
        // The list must really close: a file cut off after a comma read as complete, and the warm-up never fetched again
        // (audit 27 H-08).
        if (!r.closesList()) return null
        return byName.map { (name, pts) -> ZoneName(name, pts) }
    }

    /**
     * True when every corner of [polygon] lies in the city pack's [bbox] (west, south, east, north): only then
     * does the city's names file (scripts/maps/build_street_names.py) hold all the zone's names.
     */
    fun cityCovers(bbox: List<Double>, polygon: List<DoubleArray>): Boolean =
        bbox.size == 4 && polygon.size >= 3 && polygon.all { it[1] >= bbox[0] && it[0] >= bbox[1] && it[1] <= bbox[2] && it[0] <= bbox[3] }

    /**
     * How many places (features with their names) a city names file holds, in one pass without a JSON tree: every
     * array opened right inside `n` is one place. Brackets inside names are skipped with their strings.
     */
    fun cityNameGroups(body: String): Int {
        var depth = 0
        var groups = 0
        var inString = false
        var escaped = false
        for (c in body) {
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            // Groups inside the «n» list only: its own «[» is depth 1, a group depth 2 (audit 27 N-06.2: any array two
            // deep anywhere counted, and a stray «]» took the depth below zero).
            when (c) {
                '"' -> inString = true
                '[' -> { depth++; if (depth == 2) groups++ }
                ']' -> depth = (depth - 1).coerceAtLeast(0)
            }
        }
        return groups
    }

    /** The city names file as stored on the phone: «<city>|<savedAt>» on its first line, then the body. */
    fun encodeCityNames(city: String, savedAt: Long, body: String): String = "$city|$savedAt\n$body"

    /** (city, savedAt, body) of a stored names file, or null when it is not one. */
    fun decodeCityNames(text: String): Triple<String, Long, String>? {
        val nl = text.indexOf('\n')
        if (nl <= 0) return null
        val head = text.substring(0, nl).split('|')
        if (head.size != 2) return null
        val at = head[1].toLongOrNull() ?: return null
        val body = text.substring(nl + 1)
        return if (head[0].isNotBlank() && body.trimStart().startsWith("{")) Triple(head[0], at, body) else null
    }

    /**
     * `ZH.dispatch` / `ZH.execute`: the names worth adding — not junk, not already in the cache
     * ([cached] keys) and once each — keyed by the cache's folded key.
     */
    fun newEntries(found: List<ZoneName>, cached: Set<String>): Map<String, ZoneName> {
        val out = LinkedHashMap<String, ZoneName>()
        for (n in found) {
            if (n.points.isEmpty() || junk(n.name)) continue
            val key = DecisionEngine.fold(n.name)
            if (key.isEmpty() || key in cached || key in out) continue
            out[key] = n
        }
        return out
    }

    /**
     * `ZH.adapter`: up to 24 points on a grid inside the zone (step √(area/24)° clamped to
     * 0.0004–0.06°, starting half a step in); the centre alone when no grid point falls inside.
     */
    fun grid(polygon: List<DoubleArray>): List<DoubleArray> {
        if (polygon.size < 3) return emptyList()
        val minLat = polygon.minOf { it[0] }; val maxLat = polygon.maxOf { it[0] }
        val minLng = polygon.minOf { it[1] }; val maxLng = polygon.maxOf { it[1] }
        val step = gridStep(polygon)
        val out = ArrayList<DoubleArray>()
        var lat = minLat + step / 2
        while (lat < maxLat && out.size < GRID_MAX) {
            var lng = minLng + step / 2
            while (lng < maxLng && out.size < GRID_MAX) {
                if (inside(lat, lng, polygon)) out += doubleArrayOf(lat, lng)
                lng += step
            }
            lat += step
        }
        if (out.isEmpty()) {
            val c = doubleArrayOf((minLat + maxLat) / 2, (minLng + maxLng) / 2)
            if (inside(c[0], c[1], polygon)) out += c
            // An L- or C-shaped zone smaller than a step: the box's middle lies outside it. The middle of a triangle of
            // its corners that lies inside stands for it (audit A2-18: such a zone had no point at all).
            // Fanned from the first corner, then every three corners in a row (an ear of a U-shaped zone; audit N-8).
            else (1 until polygon.size - 1).map { Triple(0, it, it + 1) }.plus(polygon.indices.map { i ->
                Triple((i - 1 + polygon.size) % polygon.size, i, (i + 1) % polygon.size) }).firstOrNull { (a, b, c) ->
                val lat = (polygon[a][0] + polygon[b][0] + polygon[c][0]) / 3
                val lng = (polygon[a][1] + polygon[b][1] + polygon[c][1]) / 3
                inside(lat, lng, polygon).also { if (it) out += doubleArrayOf(lat, lng) }
            }
        }
        return out
    }

    /** `ZH.adapter`'s step in degrees: √(bounding area / 24), clamped to 0.0004–0.06°. */
    fun gridStep(polygon: List<DoubleArray>): Double {
        val h = (polygon.maxOf { it[0] } - polygon.minOf { it[0] }).coerceAtLeast(1e-6)
        val w = (polygon.maxOf { it[1] } - polygon.minOf { it[1] }).coerceAtLeast(1e-6)
        return sqrt(h * w / GRID_MAX).coerceIn(4.0e-4, 0.06)
    }

    /** `ZH.handler`: the Places search radius around each grid point, ¾ of a step, 250–1500 m. */
    fun placesRadius(polygon: List<DoubleArray>): Int = (gridStep(polygon) * 111_000.0 * 0.75).toInt().coerceIn(250, 1500)

    /**
     * The cached names with at least one point inside [polygon] (the reference's «كاش هذه
     * المنطقة»): the stored display name when there is one, else the cache key.
     */
    fun namesInside(cache: JsonObject, polygon: List<DoubleArray>): List<ZoneName> {
        if (polygon.size < 3) return emptyList()
        // One row per name (audit 28 H-05: two cached keys with the same display name were two rows with one key, and the
        // names list crashed); their points together.
        val byName = LinkedHashMap<String, MutableList<DoubleArray>>()
        // Every known point of each name, inside or not: a name seen outside too crosses the zone (audit 31-06).
        val outsideByName = HashMap<String, Int>()
        val entries = ArrayList<Pair<String, List<DoubleArray>>>()
        for ((key, value) in cache) {
            val o = value as? JsonObject ?: continue
            val name = o["name"]?.asPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: key
            if (junk(name)) continue
            entries += name to PoiIndex.points(o)
        }
        for ((name, all) in entries) {
            val pts = all.filter { inside(it[0], it[1], polygon) }
            if (pts.isNotEmpty()) byName.getOrPut(name) { ArrayList() } += pts
            if (pts.size < all.size) outsideByName[name] = (outsideByName[name] ?: 0) + (all.size - pts.size)
        }
        return byName.map { (name, pts) -> ZoneName(name, pts, outsideByName[name] ?: 0) }.sortedBy { it.name }
    }

    /** [a] and [b] as one list with one row per name: their points together, the crossing counts added. */
    fun mergeNames(a: List<ZoneName>, b: List<ZoneName>): List<ZoneName> =
        (a + b).groupBy { it.name }.map { (name, rows) -> ZoneName(name, rows.flatMap { it.points }, rows.sumOf { it.outside }) }
            .sortedBy { it.name }

    /**
     * The city's districts (its outlines on the phone, offline) that reach into the zone, by each of their names (audit
     * 31-06: only the address cache was read): a district with corners outside it crosses the zone.
     */
    fun districtsInside(districts: List<CityIndex.District>, polygon: List<DoubleArray>): List<ZoneName> {
        if (polygon.size < 3) return emptyList()
        return districts.flatMap { d ->
            val pts = d.ring.filter { inside(it[0], it[1], polygon) }
            if (pts.isEmpty()) emptyList()
            else (listOf(d.name) + d.alt).filter { it.isNotBlank() && !junk(it) }.map { ZoneName(it, pts, d.ring.size - pts.size) }
        }
    }

    /**
     * «اقتراح كلمات لهذه المنطقة»: names inside the zone that the keyword list ([keywords],
     * comma or newline separated) does not already hold, compared folded.
     */
    /** The names among [inside] fit to be chosen at once: every known point of theirs is inside the zone (audit 31-06). */
    fun safeSuggestions(inside: List<ZoneName>, keywords: String): List<String> {
        val crossing = inside.filter { it.crossesZone }.map { DecisionEngine.fold(it.name) }.toSet()
        return suggestions(inside, keywords).filter { DecisionEngine.fold(it) !in crossing }
    }

    fun suggestions(inside: List<ZoneName>, keywords: String): List<String> {
        val have = keywords.split(*DecisionEngine.LIST_SEPARATORS).map { DecisionEngine.fold(it.trim()) }.filter { it.isNotEmpty() }.toSet()
        val seen = HashSet<String>()
        return inside.map { it.name }.filter { n ->
            val k = DecisionEngine.fold(n)
            k.isNotEmpty() && k !in have && seen.add(k)
        }
    }

    /**
     * `ZH.parser`'s cell: the destination zones and the driver's 2 km square. The road is warmed
     * again only when either changes (`corridor_warm_signature`).
     */
    /** The name of the square [corridorZones] puts on the home point: its way is warmed from the phone's own files only. */
    const val HOME_WAY = "sabbaq:home_way"

    /**
     * The zones whose way from the driver is warmed (Gemini 279 #245): the destination zones when «on the way» is on, and
     * the smart destination's home point as a square of about a kilometre when it is on, so the streets on the way home
     * are named before an offer asks; "[]" when neither. The home square is named [HOME_WAY]: squares on the way home are
     * never asked of a map server, which would learn where the driver lives (security review of #245).
     */
    fun corridorZones(config: app.sabbaq.core.engine.EngineConfig): String {
        val parts = ArrayList<String>()
        if (config.destZonesEnabled && config.destZonesOnTheWayEnabled) {
            runCatching { Json.parseToJsonElement(config.destZonesJson).jsonArray }.getOrNull()?.forEach { parts += it.toString() }
        }
        val la = config.smartDestLat
        val lo = config.smartDestLng
        if (config.smartDestActive && !(la == 0.0 && lo == 0.0) && la in -90.0..90.0 && lo in -180.0..180.0) {
            val d = 0.005
            parts += "{\"name\":\"$HOME_WAY\",\"points\":[[${la - d},${lo - d}],[${la - d},${lo + d}],[${la + d},${lo + d}],[${la + d},${lo - d}]]}"
        }
        return "[" + parts.joinToString(",") + "]"
    }

    fun corridorSignature(zonesJson: String, lat: Double, lng: Double): String {
        val y = app.sabbaq.core.Num.round(lat * 110.54 / 2.0)
        val x = app.sabbaq.core.Num.round(lng * 111.32 * kotlin.math.cos(app.sabbaq.core.Num.toRadians(lat)) / 2.0)
        return "${app.sabbaq.core.Num.digest(zonesJson)}_${y}_$x"
    }

    /** `ZH.parser`: points [corridorKm] × 2 apart (1 km at least). */
    fun corridorStepKm(corridorKm: Double): Double = (corridorKm * 2.0).coerceAtLeast(1.0)

    /** `ZH.controller`: the zone's centre of area (ZoneGeo.areaCentre), not the mean of its corners. */
    fun centroid(polygon: List<DoubleArray>): DoubleArray =
        ZoneGeo.areaCentre(DoubleArray(polygon.size) { polygon[it][0] }, DoubleArray(polygon.size) { polygon[it][1] })
            .let { doubleArrayOf(it.first, it.second) }

    /**
     * `ZH.listener`: up to 20 points every [stepKm] on the straight line from the driver to the
     * zone's centre, short of the centre, leaving out points inside any of [zonesJson]'s zones
     * (those were warmed with the zone). None when the zone is nearer than one step.
     */
    fun corridorPoints(dLat: Double, dLng: Double, cLat: Double, cLng: Double, zonesJson: String, stepKm: Double): List<DoubleArray> {
        if (stepKm <= 0.0) return emptyList()
        val dy = cLat - dLat
        val dx = cLng - dLng
        val km = sqrt((110.54 * dy) * (110.54 * dy) + (kotlin.math.cos(app.sabbaq.core.Num.toRadians(dLat)) * 111.32 * dx).let { it * it })
        if (km < stepKm) return emptyList()
        val out = ArrayList<DoubleArray>()
        for (i in 1..20) {
            val t = i * stepKm / km
            if (t >= 1.0) break
            val lat = dLat + dy * t
            val lng = dLng + dx * t
            if (!ZoneGeo.insideAny(lat, lng, zonesJson)) out += doubleArrayOf(lat, lng)
        }
        return out
    }

    /** `ZH.connect`: the square of half side [km] around a point, as polygon corners. */
    fun box(lat: Double, lng: Double, km: Double): List<DoubleArray> {
        val dLat = km / 110.54
        val dLng = km / (kotlin.math.cos(app.sabbaq.core.Num.toRadians(lat)).coerceAtLeast(0.01) * 111.32)
        return listOf(
            doubleArrayOf(lat - dLat, lng - dLng), doubleArrayOf(lat - dLat, lng + dLng),
            doubleArrayOf(lat + dLat, lng + dLng), doubleArrayOf(lat + dLat, lng - dLng),
        )
    }

    /** `Zh.observer`: point-in-polygon over `[lat, lng]` corners. */
    fun inside(lat: Double, lng: Double, polygon: List<DoubleArray>): Boolean {
        // Ray casting over the list itself, no two arrays per call (audit 27 N-02.2: districtAround called it per district).
        var inside = false
        var j = polygon.size - 1
        for (i in polygon.indices) {
            val yi = polygon[i][0]; val xi = polygon[i][1]; val yj = polygon[j][0]; val xj = polygon[j][1]
            if ((yi > lat) != (yj > lat) && lng < (lat - yi) * (xj - xi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /** The zone's corners from its JSON points (`[[lat, lng], …]`). */
    fun corners(points: JsonArray): List<DoubleArray> = points.mapNotNull { p ->
        val a = p as? JsonArray ?: return@mapNotNull null
        val lat = a.getOrNull(0)?.asPrimitive?.doubleOrNull
        val lng = a.getOrNull(1)?.asPrimitive?.doubleOrNull
        if (lat == null || lng == null) null else doubleArrayOf(lat, lng)
    }
}

/**
 * The administration's zone limit («بلغت الحد الأقصى للمناطق المفعّلة»): how many of the
 * driver's own zones (destination and exclude together) may be switched on at once. 0 = no limit.
 */
object ZoneLimit {
    /** Switching one more zone on is allowed with [activeNow] already on. */
    fun canActivate(activeNow: Int, max: Int): Boolean = max <= 0 || activeNow < max

    /**
     * A zone the driver just drew or redrew: on at once when the limit allows ([activeOthers] counts
     * every other zone already on), never left waiting. Its street names are cached in the background
     * afterwards; until then an address inside it is placed when the order arrives (owner, 2026-11-02:
     * a minute of «preparing» before an avoid zone worked was too slow for the tool).
     */
    fun onSave(activeOthers: Int, max: Int): Boolean = canActivate(activeOthers, max)

    // The zones the engine applies, by its own reading (audit 27 M-09: a zone with broken points counted against the
    // driver's limit though the engine ignores it).
    fun activeCount(vararg zonesJson: String): Int = zonesJson.sumOf { ZoneGeo.count(it) }
}

/** A forward-only reader for the city names file's few JSON shapes: strings with escapes, integers, brackets, commas. */
private class CityNamesReader(private val s: String) {
    private var i = 0

    /** To just inside the list under [key], with any spacing JSON allows around the colon. */
    fun seekList(key: String): Boolean {
        val m = Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*\\[").find(s) ?: return false
        i = m.range.last + 1
        return true
    }

    /** The next character, or [END] past the text (it was «]», so a cut file looked closed). */
    fun skipSpace(): Char {
        while (i < s.length && s[i].isWhitespace()) i++
        return if (i < s.length) s[i] else END
    }

    /** A real «]» here, then the object's end or a next key. */
    fun closesList(): Boolean {
        if (skipSpace() != ']') return false
        i++
        return skipSpace().let { it == '}' || it == ',' }
    }

    companion object {
        const val END = '\u0000'
    }

    fun expect(c: Char) {
        if (skipSpace() != c) throw IllegalArgumentException("expected $c at $i")
        i++
    }

    fun comma() { if (skipSpace() == ',') i++ }

    fun int(): Int {
        skipSpace()
        val start = i
        if (i < s.length && s[i] == '-') i++
        while (i < s.length && s[i].isDigit()) i++
        return s.substring(start, i).toInt()
    }

    fun string(): String {
        expect('"')
        val out = StringBuilder()
        while (true) {
            if (i >= s.length) throw IllegalArgumentException("cut string")
            val c = s[i++]
            when {
                c == '"' -> return out.toString()
                c != '\\' -> out.append(c)
                i >= s.length -> throw IllegalArgumentException("cut escape")
                else -> when (val e = s[i++]) {
                    'u' -> {
                        if (i + 4 > s.length) throw IllegalArgumentException("cut escape")
                        out.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4
                    }
                    'n' -> out.append('\n'); 't' -> out.append('\t'); 'r' -> out.append('\r')
                    'b' -> out.append('\b'); 'f' -> out.append('\u000C')
                    else -> out.append(e)
                }
            }
        }
    }
}
