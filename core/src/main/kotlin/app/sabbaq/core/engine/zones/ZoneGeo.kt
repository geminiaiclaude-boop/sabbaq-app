package app.sabbaq.core.engine.zones

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** The element as a JSON value, or null for an object or list (audit 27 M-03: one odd element threw and dropped the whole list). */
internal val kotlinx.serialization.json.JsonElement.asPrimitive: kotlinx.serialization.json.JsonPrimitive? get() = this as? kotlinx.serialization.json.JsonPrimitive

/** One polygon of a zones JSON: `[{"name","active","points":[[lat,lng],…]}]` (the reference engine format). */
class ZonePolygon(val name: String, val lats: DoubleArray, val lngs: DoubleArray) {
    // Its box, once: a point outside it is outside the zone without walking the edges (audit A2-21).
    internal val minLat = lats.minOrNull() ?: 0.0
    internal val maxLat = lats.maxOrNull() ?: 0.0
    internal val minLng = lngs.minOrNull() ?: 0.0
    internal val maxLng = lngs.maxOrNull() ?: 0.0

    fun mayContain(lat: Double, lng: Double): Boolean = lat in minLat..maxLat && lng in minLng..maxLng

    /** Its centre of area, once (audit 27 N-03: worked out again for every zone on every offer). */
    val centre: Pair<Double, Double> by lazy { ZoneGeo.areaCentre(lats, lngs) }
}

/** Distance from a point to the nearest zone edge, and whether the point lies inside (`Zh.encoder`). */
data class EdgeDistance(val km: Double, val inside: Boolean)

/** Nearest point on any zone (`Zh.provider`). */
data class NearestZonePoint(val km: Double, val lat: Double, val lng: Double, val inside: Boolean)

/** The reference engine's travel direction relative to the zones (`To`). */
enum class DirectionVerdict { INSIDE_DIRECTION, OUTSIDE_DIRECTION, INCONCLUSIVE }

/**
 * The reference engine's zone geometry (`Zh`, `Xr0`, `Zi.connect`, `item.handler`), ported from smali.
 * Distances use the same flat projection: 110 540 m per degree of latitude and
 * 111 320 × cos(lat) m per degree of longitude.
 */
object ZoneGeo {
    private const val M_PER_DEG_LAT = 110540.0
    private const val M_PER_DEG_LNG = 111320.0
    private val json = Json { ignoreUnknownKeys = true }
    private val parsed = app.sabbaq.core.Platform.concurrentMap<String, List<ZonePolygon>>()
    private val nearby = app.sabbaq.core.Platform.concurrentMap<String, String>()

    // The shared list's digest once per list, not once per offer (M-07: SHA-256 over up to 100 KB on every offer).
    @app.sabbaq.core.Shared private var lastDigest: Pair<String, String>? = null

    private fun digestOf(json: String): String {
        lastDigest?.let { (s, d) -> if (s === json) return d }
        return app.sabbaq.core.Num.digest(json).also { lastDigest = json to it }
    }

    /** Active polygons with at least 3 valid points (`Zh.controller`, cached by JSON text, 8 entries). */
    fun polygons(zonesJson: String): List<ZonePolygon> {
        parsed[zonesJson]?.let { return it }
        val out = ArrayList<ZonePolygon>()
        runCatching {
            for (item in json.parseToJsonElement(zonesJson).jsonArray) {
                val obj = item as? JsonObject ?: continue
                if (obj.bool("active") == false) continue
                val points = obj["points"] as? JsonArray ?: continue
                if (points.size < 3) continue
                val lats = DoubleArray(points.size)
                val lngs = DoubleArray(points.size)
                var ok = true
                for (i in points.indices) {
                    val p = points[i] as? JsonArray
                    val lat = p?.getOrNull(0)?.asPrimitive?.doubleOrNull
                    val lng = p?.getOrNull(1)?.asPrimitive?.doubleOrNull
                    if (p == null || p.size < 2 || lat == null || lng == null) { ok = false; break }
                    lats[i] = lat; lngs[i] = lng
                }
                if (ok) out += ZonePolygon(obj.str("name").orEmpty(), lats, lngs)
            }
        }
        // One entry out, not all of them (audit 27 M-07: the destination, avoid, shared and near-driver lists are more
        // than eight, and clearing all at the ninth parsed every list again on the next offer).
        if (parsed.size >= 32) parsed.keys.firstOrNull()?.let { parsed.remove(it) }
        parsed[zonesJson] = out
        return out
    }

    /** `Zh.callback`: the JSON holds at least one usable zone. */
    fun hasZones(zonesJson: String): Boolean = polygons(zonesJson).isNotEmpty()

    /** How many usable (active, drawn) zones the JSON holds. */
    fun count(zonesJson: String): Int = polygons(zonesJson).size

    /** At least one zone is drawn (3+ points), switched on or not: an on list may wait for its zones' warming. */
    fun hasDrawn(zonesJson: String): Boolean = runCatching {
        json.parseToJsonElement(zonesJson).jsonArray.any { ((it as? JsonObject)?.get("points") as? JsonArray)?.size?.let { n -> n >= 3 } == true }
    }.getOrDefault(false)

    /** The name of the first zone of [zonesJson] holding the point, or null (audit 31-08: the alert names it). */
    fun zoneNameAt(lat: Double, lng: Double, zonesJson: String): String? =
        polygons(zonesJson).firstOrNull { contains(lat, lng, it.lats, it.lngs) }?.name?.takeIf { it.isNotBlank() }

    /** Ray-casting point-in-polygon (`Zh.factory`). */
    fun contains(lat: Double, lng: Double, lats: DoubleArray, lngs: DoubleArray): Boolean {
        var inside = false
        var j = lats.size - 1
        for (i in lats.indices) {
            val yi = lats[i]; val xi = lngs[i]; val yj = lats[j]; val xj = lngs[j]
            if ((yi > lat) != (yj > lat) && lng < (lat - yi) * (xj - xi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /** `Zh.listener`: the point is inside any zone. */
    fun insideAny(lat: Double, lng: Double, zonesJson: String): Boolean =
        polygons(zonesJson).any { it.mayContain(lat, lng) && contains(lat, lng, it.lats, it.lngs) }

    /** `Zh.encoder`: distance to the nearest edge of any zone, null when there are no zones. */
    fun edgeDistance(lat: Double, lng: Double, zonesJson: String): EdgeDistance? {
        val zones = polygons(zonesJson)
        if (zones.isEmpty()) return null
        // The box first, as insideAny does: the full test only for a zone whose box holds the point (audit I-3).
        val inside = zones.any { it.mayContain(lat, lng) && contains(lat, lng, it.lats, it.lngs) }
        // Never zero (a pole), as CityIndex keeps it: no division by it (audit M-13).
        val kx = (cos(app.sabbaq.core.Num.toRadians(lat)) * M_PER_DEG_LNG).coerceAtLeast(1.0)
        var best = Double.MAX_VALUE
        // A zone whose box is already farther than the nearest edge found cannot be nearer (audit 27 N-03).
        for (z in zones) if (boxDistanceM(lat, lng, z, kx) < best) best = min(best, nearestOnPolygon(lat, lng, z, kx).first)
        return EdgeDistance(best / 1000.0, inside)
    }

    /** `Zh.provider`: the nearest point on any zone (the point itself when inside one). */
    fun nearestPoint(lat: Double, lng: Double, zonesJson: String): NearestZonePoint? {
        val zones = polygons(zonesJson)
        if (zones.isEmpty()) return null
        if (zones.any { it.mayContain(lat, lng) && contains(lat, lng, it.lats, it.lngs) }) return NearestZonePoint(0.0, lat, lng, true)
        // Never zero (a pole), as CityIndex keeps it: no division by it (audit M-13).
        val kx = (cos(app.sabbaq.core.Num.toRadians(lat)) * M_PER_DEG_LNG).coerceAtLeast(1.0)
        var best = Double.MAX_VALUE
        var bestLat = lat
        var bestLng = lng
        for (z in zones) {
            if (boxDistanceM(lat, lng, z, kx) >= best) continue
            val (d, dx, dy) = nearestOnPolygon(lat, lng, z, kx)
            if (d < best) { best = d; bestLng = dx / kx + lng; bestLat = dy / M_PER_DEG_LAT + lat }
        }
        return NearestZonePoint(best / 1000.0, bestLat, bestLng, false)
    }

    /** The distance (m) from (lat,lng) to the zone's box: never more than to its outline, so a bound to skip it by. */
    private fun boxDistanceM(lat: Double, lng: Double, z: ZonePolygon, kx: Double): Double {
        val dy = (maxOf(z.minLat - lat, 0.0, lat - z.maxLat)) * M_PER_DEG_LAT
        val dx = (maxOf(z.minLng - lng, 0.0, lng - z.maxLng)) * kx
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    /** Smallest distance (m) from (lat,lng) to the polygon outline, with the offset (x,y m) of that point. */
    private fun nearestOnPolygon(lat: Double, lng: Double, z: ZonePolygon, kx: Double): Triple<Double, Double, Double> {
        var best = Double.MAX_VALUE
        var bx = 0.0
        var by = 0.0
        var j = z.lats.size - 1
        for (i in z.lats.indices) {
            val ax = (z.lngs[j] - lng) * kx
            val ay = (z.lats[j] - lat) * M_PER_DEG_LAT
            val ex = (z.lngs[i] - lng) * kx - ax
            val ey = (z.lats[i] - lat) * M_PER_DEG_LAT - ay
            val len2 = ex * ex + ey * ey
            val t = if (len2 <= 0.0) 0.0 else ((-ax * ex - ay * ey) / len2).coerceIn(0.0, 1.0)
            val px = ax + ex * t
            val py = ay + ey * t
            val d = sqrt(px * px + py * py)
            if (d < best) { best = d; bx = px; by = py }
            j = i
        }
        return Triple(best, bx, by)
    }

    /**
     * `Zh.dispatch`: keep inactive or malformed entries and the active zones within [maxKm] of the
     * driver; [maxKm] ≤ 0 keeps everything. Cached by JSON hash and the driver rounded to 0.02°.
     */
    fun nearDriver(zonesJson: String, lat: Double, lng: Double, maxKm: Double): String {
        if (zonesJson.isBlank() || zonesJson == "[]" || maxKm <= 0.0) return zonesJson
        val key = "${digestOf(zonesJson)}|${app.sabbaq.core.Num.round(lat * 50.0) / 50.0}|${app.sabbaq.core.Num.round(lng * 50.0) / 50.0}|$maxKm"
        nearby[key]?.let { return it }
        val kept = runCatching {
            val all = json.parseToJsonElement(zonesJson).jsonArray
            JsonArray(all.filter { item ->
                val obj = item as? JsonObject ?: return@filter false
                if (obj.bool("active") == false) return@filter true
                val points = obj["points"] as? JsonArray
                if (points == null || points.size < 3) return@filter true
                distanceToOutlineKm(points, lat, lng) <= maxKm
            }).toString()
        }.getOrElse { return zonesJson }
        if (nearby.size >= 32) nearby.keys.firstOrNull()?.let { nearby.remove(it) }
        nearby[key] = kept
        return kept
    }

    /** `Zh.adapter`: 0 inside, else the outline distance in km; malformed points count as infinitely far. */
    private fun distanceToOutlineKm(points: JsonArray, lat: Double, lng: Double): Double {
        val lats = DoubleArray(points.size)
        val lngs = DoubleArray(points.size)
        for (i in points.indices) {
            val p = points[i] as? JsonArray ?: return Double.MAX_VALUE
            lats[i] = p.getOrNull(0)?.asPrimitive?.doubleOrNull ?: return Double.MAX_VALUE
            lngs[i] = p.getOrNull(1)?.asPrimitive?.doubleOrNull ?: return Double.MAX_VALUE
        }
        if (contains(lat, lng, lats, lngs)) return 0.0
        // Never zero (a pole), as CityIndex keeps it: no division by it (audit M-13).
        val kx = (cos(app.sabbaq.core.Num.toRadians(lat)) * M_PER_DEG_LNG).coerceAtLeast(1.0)
        return nearestOnPolygon(lat, lng, ZonePolygon("", lats, lngs), kx).first / 1000.0
    }

    /**
     * `Zh.builder`: the route (lat,lng points) enters a zone — a single point inside one, or a
     * segment that crosses or touches a zone edge.
     */
    fun routeCrossesZone(zonesJson: String, route: List<DoubleArray>): Boolean {
        if (route.isEmpty()) return false
        if (route.size == 1) return insideAny(route[0][0], route[0][1], zonesJson)
        val zones = polygons(zonesJson)
        for (s in 0 until route.size - 1) {
            val aLat = route[s][0]; val aLng = route[s][1]
            val bLat = route[s + 1][0]; val bLng = route[s + 1][1]
            val kx = (M_PER_DEG_LNG * cos(app.sabbaq.core.Num.toRadians(aLat))).coerceAtLeast(1.0)   // as elsewhere (N-06.4)
            val bx = (bLng - aLng) * kx
            val by = (bLat - aLat) * M_PER_DEG_LAT
            for (z in zones) {
                // A segment whose box misses the zone's box meets none of its edges (Gemini 279 #106): every edge was crossed
                // against every segment of the route.
                if (maxOf(aLat, bLat) < z.minLat || minOf(aLat, bLat) > z.maxLat || maxOf(aLng, bLng) < z.minLng || minOf(aLng, bLng) > z.maxLng) continue
                if ((z.mayContain(aLat, aLng) && contains(aLat, aLng, z.lats, z.lngs)) || (z.mayContain(bLat, bLng) && contains(bLat, bLng, z.lats, z.lngs))) return true
                var j = z.lats.size - 1
                for (i in z.lats.indices) {
                    val px = (z.lngs[j] - aLng) * kx; val py = (z.lats[j] - aLat) * M_PER_DEG_LAT
                    val qx = (z.lngs[i] - aLng) * kx; val qy = (z.lats[i] - aLat) * M_PER_DEG_LAT
                    val d1 = cross(px, py, qx, qy, 0.0, 0.0)
                    val d2 = cross(px, py, qx, qy, bx, by)
                    val d3 = cross(0.0, 0.0, bx, by, px, py)
                    val d4 = cross(0.0, 0.0, bx, by, qx, qy)
                    if (((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0))) return true
                    if (d1 == 0.0 && onSegment(px, py, qx, qy, 0.0, 0.0)) return true
                    if (d2 == 0.0 && onSegment(px, py, qx, qy, bx, by)) return true
                    if (d3 == 0.0 && onSegment(0.0, 0.0, bx, by, px, py)) return true
                    if (d4 == 0.0 && onSegment(0.0, 0.0, bx, by, qx, qy)) return true
                    j = i
                }
            }
        }
        return false
    }

    private fun cross(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double): Double =
        (cy - ay) * (bx - ax) - (cx - ax) * (by - ay)

    private fun onSegment(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double): Boolean =
        cx <= maxOf(ax, bx) && minOf(ax, bx) <= cx && cy <= maxOf(ay, by) && minOf(ay, by) <= cy

    /**
     * `Zh.handler`: the destination lies on the way to some zone's centroid: within [corridorKm] of the
     * driver→centroid line, and no further than [overshootKm] past the centroid (the destination is projected on that
     * line; audit A2-13: this said the reverse).
     */
    /**
     * The polygon's centre of area (the shoelace centroid): the corners' average leans to the side drawn with many
     * points, a curved road of forty against two straight sides (audit N-8). The average when the area is nil.
     */
    fun areaCentre(lats: DoubleArray, lngs: DoubleArray): Pair<Double, Double> {
        val n = lats.size
        if (n < 3) return lats.average() to lngs.average()
        var a = 0.0; var cx = 0.0; var cy = 0.0
        val x0 = lngs[0]; val y0 = lats[0]
        for (i in 0 until n) {
            val j = (i + 1) % n
            val xi = lngs[i] - x0; val yi = lats[i] - y0; val xj = lngs[j] - x0; val yj = lats[j] - y0
            val cross = xi * yj - xj * yi
            a += cross; cx += (xi + xj) * cross; cy += (yi + yj) * cross
        }
        if (kotlin.math.abs(a) < 1e-12) return lats.average() to lngs.average()
        return (cy / (3 * a) + y0) to (cx / (3 * a) + x0)
    }

    fun centroidInCorridor(
        dLat: Double, dLng: Double, tLat: Double, tLng: Double, zonesJson: String, corridorKm: Double, overshootKm: Double,
    ): Boolean {
        val zones = polygons(zonesJson)
        if (zones.isEmpty()) return false
        val kx = (cos(app.sabbaq.core.Num.toRadians(dLat)) * M_PER_DEG_LNG).coerceAtLeast(1.0)
        val tx = (tLng - dLng) * kx
        val ty = (tLat - dLat) * M_PER_DEG_LAT
        val corridorM = corridorKm * 1000.0
        val overshootM = overshootKm * 1000.0
        for (z in zones) {
            val (cLat, cLng) = z.centre
            val cx = (cLng - dLng) * kx
            val cy = (cLat - dLat) * M_PER_DEG_LAT
            val len2 = cy * cy + cx * cx
            if (len2 <= 1.0) continue
            val t = (ty * cy + tx * cx) / len2
            val tMax = overshootM / sqrt(len2) + 1.0
            if (t < 0.0 || t > tMax) continue
            val ox = tx - cx * t
            val oy = ty - cy * t
            if (sqrt(oy * oy + ox * ox) <= corridorM) return true
        }
        return false
    }

    /**
     * The areas [centroidInCorridor] accepts, one per zone (audit 31-07): the rectangle from the driver towards the zone's
     * centre, [overshootKm] past it, [corridorKm] each side, in the same flat frame the check uses, so the map shows
     * exactly what the engine counts as on the way. Each is four corners [lat, lng].
     */
    fun corridorAreas(dLat: Double, dLng: Double, zonesJson: String, corridorKm: Double, overshootKm: Double): List<List<DoubleArray>> {
        val kx = (cos(app.sabbaq.core.Num.toRadians(dLat)) * M_PER_DEG_LNG).coerceAtLeast(1.0)
        val corridorM = corridorKm * 1000.0
        val out = ArrayList<List<DoubleArray>>()
        for (z in polygons(zonesJson)) {
            val (cLat, cLng) = z.centre
            val cx = (cLng - dLng) * kx
            val cy = (cLat - dLat) * M_PER_DEG_LAT
            val len = sqrt(cy * cy + cx * cx)
            if (len <= 1.0) continue
            val far = 1.0 + overshootKm * 1000.0 / len
            // Unit normal to the driver-to-centre axis, scaled to the corridor's half width.
            val nx = -cy / len * corridorM
            val ny = cx / len * corridorM
            fun at(x: Double, y: Double) = doubleArrayOf(dLat + y / M_PER_DEG_LAT, dLng + x / kx)
            out += listOf(at(nx, ny), at(cx * far + nx, cy * far + ny), at(cx * far - nx, cy * far - ny), at(-nx, -ny))
        }
        return out
    }

    /** Initial great-circle bearing in degrees 0–360 (`Xr0.connect`). */
    fun bearing(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val p1 = app.sabbaq.core.Num.toRadians(lat1)
        val p2 = app.sabbaq.core.Num.toRadians(lat2)
        val dl = app.sabbaq.core.Num.toRadians(lng2 - lng1)
        val deg = app.sabbaq.core.Num.toDegrees(atan2(cos(p2) * sin(dl), sin(p2) * cos(p1) - cos(dl) * (cos(p2) * sin(p1))))
        return (deg + 360.0) % 360.0
    }

    /** `Xr0.resolver`: from (lat,lng), points A and B lie within [toleranceDeg] of the same bearing. */
    fun sameDirection(lat: Double, lng: Double, aLat: Double, aLng: Double, bLat: Double, bLng: Double, toleranceDeg: Double): Boolean {
        var diff = abs(bearing(lat, lng, aLat, aLng) - bearing(lat, lng, bLat, bLng))
        if (diff > 180.0) diff = 360.0 - diff
        return diff <= toleranceDeg
    }

    /** The point [km] from (lat, lng) along [bearingDeg] on the sphere, [lat, lng]. */
    fun destinationPoint(lat: Double, lng: Double, bearingDeg: Double, km: Double): DoubleArray {
        val d = km / 6371.0
        val b = app.sabbaq.core.Num.toRadians(bearingDeg)
        val p1 = app.sabbaq.core.Num.toRadians(lat)
        val l1 = app.sabbaq.core.Num.toRadians(lng)
        val p2 = kotlin.math.asin((sin(p1) * cos(d) + cos(p1) * sin(d) * cos(b)).coerceIn(-1.0, 1.0))
        val l2 = l1 + atan2(sin(b) * sin(d) * cos(p1), cos(d) - sin(p1) * sin(p2))
        return doubleArrayOf(app.sabbaq.core.Num.toDegrees(p2), (app.sabbaq.core.Num.toDegrees(l2) + 540.0) % 360.0 - 180.0)
    }

    /**
     * The smart destination's cone from the driver (Gemini 279 #245): where a destination lies within [angleDeg] of the
     * home point's bearing, the rule [sameDirection] applies, drawn to [reachKm]. The driver's point first, then the
     * arc, one corner every 10° or less. Empty when the driver stands on the home point (no bearing).
     */
    fun directionCone(dLat: Double, dLng: Double, hLat: Double, hLng: Double, angleDeg: Double, reachKm: Double): List<DoubleArray> {
        if (haversineKm(dLat, dLng, hLat, hLng) < 0.05 || reachKm <= 0.0) return emptyList()
        val axis = bearing(dLat, dLng, hLat, hLng)
        val half = angleDeg.coerceIn(0.0, 180.0)
        val steps = kotlin.math.max(2, kotlin.math.ceil(half * 2.0 / 10.0).toInt())
        val out = ArrayList<DoubleArray>(steps + 2)
        out += doubleArrayOf(dLat, dLng)
        for (i in 0..steps) out += destinationPoint(dLat, dLng, axis - half + 2.0 * half * i / steps, reachKm)
        return out
    }

    /**
     * How many of [rings] (districts' corners) lie on the way home from the driver, by the engine's rule for a located
     * district (ZoneEngine): off the way only when the driver is outside it and every corner is off the cone.
     */
    fun onTheWayCount(dLat: Double, dLng: Double, hLat: Double, hLng: Double, angleDeg: Double, rings: List<List<DoubleArray>>): Int =
        rings.count { r ->
            r.isNotEmpty() && (contains(dLat, dLng, DoubleArray(r.size) { r[it][0] }, DoubleArray(r.size) { r[it][1] }) ||
                r.any { p -> sameDirection(dLat, dLng, p[0], p[1], hLat, hLng, angleDeg) })
        }

    /** Kilometres from a point to the centre of a zone's corners ([lat, lng] each), or null without corners. */
    fun centreKm(points: List<DoubleArray>, lat: Double, lng: Double): Double? {
        if (points.isEmpty()) return null
        // The centre of area, as every other zone centre (audit 27 M-01: the corners' average leaned to a curved side).
        val (cLat, cLng) = areaCentre(DoubleArray(points.size) { points[it][0] }, DoubleArray(points.size) { points[it][1] })
        return haversineKm(lat, lng, cLat, cLng)
    }

    /** Great-circle distance in km (`item.handler`). */
    fun haversineKm(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val dLat = app.sabbaq.core.Num.toRadians(lat2 - lat1) / 2.0
        val dLng = app.sabbaq.core.Num.toRadians(lng2 - lng1) / 2.0
        // Rounding can carry a just past 1 for two opposite points: sqrt(1 - a) was NaN (audit A2-13).
        val a = (sin(dLng) * sin(dLng) * cos(app.sabbaq.core.Num.toRadians(lat2)) * cos(app.sabbaq.core.Num.toRadians(lat1)) + sin(dLat) * sin(dLat))
            .coerceIn(0.0, 1.0)
        return atan2(sqrt(a), sqrt(1.0 - a)) * 12742.0
    }

    /**
     * `Zi.connect`: the travel direction read from the offer map's markers. Markers within 15 % of
     * the widest spread are grouped; the biggest group (≥ 2) is the route start, the marker
     * farthest from it (≥ half the spread) the end, and the screen bearing start→end (north up)
     * is compared with the arc each zone covers as seen from the driver.
     */
    fun directionFromMarkers(driverLat: Double, driverLng: Double, markers: List<IntArray>, zonesJson: String, marginDeg: Double): DirectionVerdict {
        if (driverLat == 0.0 && driverLng == 0.0) return DirectionVerdict.INCONCLUSIVE
        val n = markers.size
        if (n < 3) return DirectionVerdict.INCONCLUSIVE
        var spread = 0.0
        for (i in 0 until n) for (j in i + 1 until n) spread = maxOf(spread, dist(markers[i], markers[j]))
        if (spread < 1.0) return DirectionVerdict.INCONCLUSIVE
        val parent = IntArray(n) { it }
        fun root(x: Int): Int { var r = x; while (parent[r] != r) r = parent[r]; var c = x; while (parent[c] != c) { val nx = parent[c]; parent[c] = r; c = nx }; return r }
        for (i in 0 until n) for (j in i + 1 until n) if (dist(markers[i], markers[j]) <= 0.15 * spread) parent[root(i)] = root(j)
        val groups = (0 until n).groupBy { root(it) }.values
        val group = groups.maxByOrNull { it.size } ?: return DirectionVerdict.INCONCLUSIVE
        val inGroup = BooleanArray(n).also { g -> group.forEach { g[it] = true } }
        if (group.size < 2) return DirectionVerdict.INCONCLUSIVE
        if (groups.count { it.size == group.size } > 1) return DirectionVerdict.INCONCLUSIVE
        val sx = group.sumOf { markers[it][0].toDouble() } / group.size
        val sy = group.sumOf { markers[it][1].toDouble() } / group.size
        var far = -1.0
        var end: DoubleArray? = null
        for (i in 0 until n) {
            if (inGroup[i]) continue
            val dx = markers[i][0] - sx
            val dy = markers[i][1] - sy
            val d2 = dx * dx + dy * dy
            if (d2 > far) { far = d2; end = doubleArrayOf(markers[i][0].toDouble(), markers[i][1].toDouble()) }
        }
        if (end == null || sqrt(far) < spread * 0.5) return DirectionVerdict.INCONCLUSIVE
        val travel = (app.sabbaq.core.Num.toDegrees(atan2(end[0] - sx, -(end[1] - sy))) + 360.0) % 360.0
        val zones = polygons(zonesJson)
        if (zones.isEmpty()) return DirectionVerdict.INCONCLUSIVE
        // A driver inside a destination zone heads anywhere into it: no bearing
        // says «outside» then (audit 27 H-06: the bearings of a zone around the driver span every way, and a concave one
        // could still leave a «gap» that read a good offer as leaving the zone).
        if (zones.any { z -> z.mayContain(driverLat, driverLng) && contains(driverLat, driverLng, z.lats, z.lngs) }) return DirectionVerdict.INCONCLUSIVE
        var anyOutside = false
        for (z in zones) {
            // A corner on the driver has no bearing (atan2(0, 0) read as north): left out (audit A2-13).
            val b = z.lats.indices.filter { haversineKm(driverLat, driverLng, z.lats[it], z.lngs[it]) > 0.005 }
                .map { bearing(driverLat, driverLng, z.lats[it], z.lngs[it]) }.sorted()
            if (b.size < 3) continue
            var gapStart = b.last()
            var gap = ((b.first() - gapStart) + 360.0) % 360.0
            for (i in 0 until b.size - 1) {
                val g = b[i + 1] - b[i]
                if (g > gap) { gap = g; gapStart = b[i] }
            }
            if (360.0 - gap > 170.0) continue
            val offset = (((travel - gapStart) % 360.0) + 360.0) % 360.0
            val inside = offset >= gap || min(offset, gap - offset) <= marginDeg
            if (inside) return DirectionVerdict.INSIDE_DIRECTION
            anyOutside = true
        }
        return if (anyOutside) DirectionVerdict.OUTSIDE_DIRECTION else DirectionVerdict.INCONCLUSIVE
    }

    private fun dist(a: IntArray, b: IntArray): Double {
        val dx = (a[0] - b[0]).toDouble()
        val dy = (a[1] - b[1]).toDouble()
        return sqrt(dx * dx + dy * dy)
    }

    private fun JsonObject.bool(key: String): Boolean? = (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.booleanOrNull
    private fun JsonObject.str(key: String): String? = (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
}
