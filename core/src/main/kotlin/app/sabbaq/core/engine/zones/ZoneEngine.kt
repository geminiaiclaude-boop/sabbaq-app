package app.sabbaq.core.engine.zones

import app.sabbaq.core.engine.DecisionEngine
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.ParsedRide

/** What the zone stage needs from the device: the driver's position, the place cache, the geocoder queue. */
interface ZoneEnvironment {
    /** Last known driver position (lat, lng), or null. */
    fun driverLocation(): DoubleArray?
    /** How old [driverLocation] is, or null when unknown. */
    fun driverFixAgeMs(): Long? = null
    fun poiIndex(): PoiIndex?
    /** Queue an address (or a national short address) for geocoding into the place cache. */
    fun requestGeocode(text: String)
    fun nowMs(): Long
    /** The city's district outlines on the phone, already in memory (never read from disk while an offer waits). */
    fun districts(): List<CityIndex.District> = emptyList()
    /** How much longer the road is than the straight line in the driver's city ([RoadCircuity]); 1 = the line. */
    fun roadFactor(): Double = 1.0
}

/** `aI`: where the destination was placed and why it was excluded. */
data class ZoneEvidence(
    val lat: Double,
    val lng: Double,
    val pointKind: String,
    val precisionM: Double,
    val distanceM: Double,
    val source: String,
)

/** The zone stage's verdict: a rejection reason, or null to let the offer through. */
data class ZoneOutcome(val rejectReason: String?, val diagnostic: String?, val evidence: ZoneEvidence? = null)

/**
 * The reference engine's geographic stage of `C0798b9.process` (smali b9 lines 3340–7000): smart
 * destination ("heading home"), include zones with the on-the-way and map-direction rescues,
 * the driver's exclude zones and the shared exclude zones, each unknown handled by its own
 * reject-on-unknown switch. Exclude verdicts are remembered per destination for 10 minutes.
 */
class ZoneEngine(
    private val env: ZoneEnvironment,
    /** The live engine's count of where destinations were placed and how fast (0119); null for the diagnosis and the simulator. */
    private val lookups: PlaceLookupStats? = null,
    /** A monotonic clock in nanoseconds for [lookups]. */
    private val nanoTime: () -> Long = { env.nowMs() * 1_000_000L },
) {

    // The place cache the verdict was made with (M-04: a destination the geocoder placed meanwhile kept the old «unknown»
    // verdict for its ten minutes).
    private class Verdict(val atMs: Long, val zonesHash: String, val excluded: Boolean, val reason: String?, val cleared: Boolean, val evidence: ZoneEvidence?,
                          val index: PoiIndex? = null)
    private class Resolved(val index: PoiIndex, val text: String, val latKey: Long, val lngKey: Long, val maxKm: Double,
                           val words: SkeletonWords, val coords: ResolvedCoords)

    private val verdicts = app.sabbaq.core.Platform.concurrentMap<String, Verdict>()
    @app.sabbaq.core.Shared private var lastResolved: Resolved? = null

    /** [accepted] is the price/time/destination result so far; [diagnostic] the decision's diagnostic. */
    fun evaluate(ride: ParsedRide, config: EngineConfig, accepted: Boolean, diagnostic: String?): ZoneOutcome {
        val dest = ride.destination
        val hasDest = !ride.addressAmbiguous && !dest.isNullOrBlank()
        val loc = env.driverLocation()
        val dLat = loc?.getOrNull(0) ?: 0.0
        val dLng = loc?.getOrNull(1) ?: 0.0
        val driverKnown = !(dLat == 0.0 && dLng == 0.0)

        val globalJson = if (config.sharedZonesOn && driverKnown) {
            ZoneGeo.nearDriver(config.globalDestExcludeZonesJson, dLat, dLng, config.globalZoneProximityKm)
        } else "[]"
        val userExclude = config.destExcludeZonesEnabled && driverKnown && ZoneGeo.hasZones(config.destExcludeZonesJson)
        val globalOn = ZoneGeo.hasZones(globalJson)
        val includeOn = config.destZonesEnabled && ZoneGeo.hasZones(config.destZonesJson)
        val smartOn = config.smartDestActive && driverKnown && !(config.smartDestLat == 0.0 && config.smartDestLng == 0.0)
        val distanceOn = config.destDistanceOn && driverKnown
        val needCoords = smartOn || includeOn || userExclude || globalOn || distanceOn

        // With only exclude zones in play, a verdict remembered for this destination, place and lists answers before any
        // place lookup (audit I-3): the lookup's answer could not change it.
        if (hasDest && !smartOn && !includeOn && !distanceOn && (userExclude || globalOn)) {
            val early = rememberedVerdict(dest!!, dLat, dLng, userExclude, config, globalJson)
            if (early != null && early.excluded) return ZoneOutcome(early.reason, diagnostic, early.evidence)
            if (early != null && early.cleared) return ZoneOutcome(null, diagnostic)
        }

        val located = if (hasDest && needCoords) {
            val started = nanoTime()
            locate(dest!!, dLat, dLng, config).also { l ->
                lookups?.record(dest, PlaceLookupStats.outcomeOf(l), (nanoTime() - started) / 1_000L)
            }
        } else null
        var coords: DoubleArray? = located?.point
        val matchType: String? = located?.matchType
        val precision = located?.precisionM ?: 500.0
        val pointKind = located?.kind ?: "text"
        var queued = false
        fun queueOnce(text: String) { if (!queued) { env.requestGeocode(text); queued = true } }
        located?.pendingCode?.let { env.requestGeocode(it.uppercase()); queued = true }
        if (hasDest && coords == null && needCoords) queueOnce(dest!!)
        // A fuzzy text match is a guess: include zones and smart destination treat it as unknown, never as a rejection.
        val loose = pointKind == "text" && matchType != "exact"
        val firm = coords?.takeUnless { loose }

        if (smartOn && hasDest) {
            val c = firm
            val area = located?.area
            if (area != null) {
                // A district is an area, not its centre (audit 27 C-03, rule 5): wrong only when the driver is outside it
                // and every corner of it lies off the way home; otherwise it decides nothing and the street is looked up.
                val aLat = DoubleArray(area.size) { area[it][0] }
                val aLng = DoubleArray(area.size) { area[it][1] }
                val allWrong = !ZoneGeo.contains(dLat, dLng, aLat, aLng) && area.all { p ->
                    !ZoneGeo.sameDirection(dLat, dLng, p[0], p[1], config.smartDestLat, config.smartDestLng, config.smartDestAngle)
                }
                if (allWrong) return ZoneOutcome("wrong_direction", diagnostic)
                queueOnce(dest!!)
            } else if (c != null) {
                if (!ZoneGeo.sameDirection(dLat, dLng, c[0], c[1], config.smartDestLat, config.smartDestLng, config.smartDestAngle)) {
                    return ZoneOutcome("wrong_direction", diagnostic)
                }
            } else queueOnce(dest!!)
        }

        // «أقصى بُعد للوجهة»: only a place found (a firm point, or a district every corner of which lies beyond the limit)
        // refuses; a guess or no place lets the offer through and is looked up for the next one (rule 1.5). It never waits:
        // the offer is decided now, as fast as without it. A tempting fare takes the ride however far.
        if (distanceOn && hasDest && !fareTakesAnyDistance(ride, config)) {
            val area = located?.area
            val c = firm
            // The driver writes road km; the straight line times the city's measured road factor is that road.
            val road = env.roadFactor().takeIf { it.isFinite() }?.coerceIn(1.0, 3.0) ?: 1.0
            val far = when {
                area != null -> area.isNotEmpty() && area.all { p -> ZoneGeo.haversineKm(dLat, dLng, p[0], p[1]) * road > config.destMaxKm }
                c != null -> ZoneGeo.haversineKm(dLat, dLng, c[0], c[1]) * road > config.destMaxKm
                else -> false
            }
            if (far) return ZoneOutcome("dest_too_far", diagnostic)
            if (c == null) queueOnce(dest!!)
        }

        var diag = diagnostic
        if (!hasDest) {
            if (includeOn && config.destZonesRejectOnUnknown) return ZoneOutcome("dest_zone_unknown_reject", diagnostic)
            if ((userExclude || globalOn) && config.destExcludeZonesRejectOnUnknown && excludeZoneNearby(userExclude, config, globalJson, dLat, dLng)) {
                return ZoneOutcome("dest_exclude_zone_unknown_reject", "exclude_zone_unknown")
            }
            if (userExclude || globalOn) diag = "exclude_zone_unknown_fail_open"
            return ZoneOutcome(null, diag)
        }
        // A name the driver gave an avoided zone needs no position: it rejects before the driver's location is known.
        val rules = config.policy.decision
        if (config.destExcludeZonesEnabled && (rules.aliasWithoutLocation || userExclude) && ZoneAliases.matches(dest, config.destExcludeZonesJson, rules)) {
            return ZoneOutcome("dest_excluded_zone", diag)
        }
        // The ready places' names too, before the driver's position is known (they are the driver's city's already;
        // only their distance needs the position): a named airport was accepted while the GPS was off (audit M-9).
        if (config.sharedZonesOn && !driverKnown && rules.aliasWithoutLocation &&
            ZoneAliases.matches(dest, config.globalDestExcludeZonesJson, rules)) {
            return ZoneOutcome("dest_global_excluded_zone", diag)
        }
        // The ready places near the driver by name, where the driver's own are (audit 27 M-04: checked after the include
        // zones, a named airport was refused as «outside the zones I go to» instead).
        if (globalOn && ZoneAliases.matches(dest, globalJson, rules)) return ZoneOutcome("dest_global_excluded_zone", diag)

        if (includeOn && !ZoneAliases.matches(dest, config.destZonesJson, rules)) {
            val area = located?.area
            val areaIn = area?.let { DistrictMatch.relation(it, config.destZonesJson) }
            val c = firm?.takeUnless { areaIn == -1 }
            if (c != null) {
                val inside = if (areaIn != null) areaIn == 1 else ZoneGeo.insideAny(c[0], c[1], config.destZonesJson)
                var onTheWay = false
                if (!inside && config.destZonesOnTheWayEnabled && driverKnown) {
                    // The straight line to the destination: no route service is wired, so a route budget never turned the
                    // check off (audit A2-12: a positive budget disabled it).
                    val route = listOf(doubleArrayOf(dLat, dLng), c)
                    val crosses = ZoneGeo.routeCrossesZone(config.destZonesJson, route)
                    val near = ZoneGeo.nearestPoint(c[0], c[1], config.destZonesJson)
                    val nearOk = near != null && !near.inside && near.km <= config.travelOvershootKm &&
                        ZoneGeo.sameDirection(dLat, dLng, c[0], c[1], near.lat, near.lng, config.travelAngleTolDeg)
                    val corridor = ZoneGeo.centroidInCorridor(dLat, dLng, c[0], c[1], config.destZonesJson,
                        config.corridorHalfWidthKm, config.travelOvershootKm)
                    onTheWay = crosses || nearOk || corridor
                }
                if (!inside && !onTheWay && direction(config, dLat, dLng, ride) != DirectionVerdict.INSIDE_DIRECTION) {
                    return ZoneOutcome("outside_dest_zone", diag)
                }
            } else {
                queueOnce(dest!!)
                // The map's markers are a guess at the way, not the destination: the screen map may be turned to the car's
                // heading, and an unknown destination never rejects by a guess (rule 1.5; Gemini 279 #24). Pointing away
                // is the unknown destination it is: only the driver's «reject when unknown» rejects it, under its own name.
                when (direction(config, dLat, dLng, ride)) {
                    DirectionVerdict.INSIDE_DIRECTION -> Unit
                    DirectionVerdict.OUTSIDE_DIRECTION, DirectionVerdict.INCONCLUSIVE ->
                        if (config.destZonesRejectOnUnknown) return ZoneOutcome("dest_zone_unknown_reject", diag)
                }
            }
        }

        if (!userExclude && !globalOn) return ZoneOutcome(null, diag)
        val key = verdictKey(dest, dLat, dLng)
        val zonesHash = verdictHash(userExclude, config, globalJson)
        val now = env.nowMs()
        val cached = rememberedVerdict(dest, dLat, dLng, userExclude, config, globalJson)
        if (cached != null && cached.excluded) return ZoneOutcome(cached.reason, diag, cached.evidence)
        if (cached != null && cached.cleared) return ZoneOutcome(null, diag)

        var reason: String? = null
        var source: String? = null
        var distanceM: Double? = null
        var conclusive = true
        if (userExclude) {
            val r = located?.area?.let { DistrictMatch.relation(it, config.destExcludeZonesJson) to null }
                ?: classify(coords, pointKind, matchType, precision, config.destExcludeZonesJson)
            when (r.first) {
                -1 -> conclusive = false
                1 -> { reason = "dest_excluded_zone"; source = "user"; distanceM = r.second }
            }
            if (r.first == -1) queueOnce(dest!!)
        }
        if (reason == null && globalOn) {
            val r = located?.area?.let { DistrictMatch.relation(it, globalJson) to null }
                ?: classify(coords, pointKind, matchType, precision, globalJson)
            when (r.first) {
                -1 -> { conclusive = false; queueOnce(dest!!) }
                1 -> { reason = "dest_global_excluded_zone"; source = "global"; distanceM = r.second }
            }
        }
        if (reason != null) {
            val c = coords
            val evidence = c?.let {
                ZoneEvidence(it[0], it[1], if (pointKind == "text") (matchType ?: "unresolved") else pointKind,
                    precision, distanceM ?: 0.0, source ?: "unknown")
            }
            if (accepted) remember(key, Verdict(now, zonesHash, true, reason, false, evidence, env.poiIndex()))
            return ZoneOutcome(reason, diag, evidence)
        }
        if (conclusive && coords != null) {
            remember(key, Verdict(now, zonesHash, false, null, true, null, env.poiIndex()))
            return ZoneOutcome(null, diag)
        }
        if (coords == null) queueOnce(dest!!)
        if (config.destExcludeZonesRejectOnUnknown && excludeZoneNearby(userExclude, config, globalJson, dLat, dLng)) {
            return ZoneOutcome("dest_exclude_zone_unknown_reject", "exclude_zone_unknown")
        }
        return ZoneOutcome(null, "exclude_zone_unknown_fail_open")
    }

    private fun fareTakesAnyDistance(ride: ParsedRide, config: EngineConfig): Boolean =
        config.destMaxKmFareOverride > 0.0 && (ride.price ?: -1.0) >= config.destMaxKmFareOverride

    private fun verdictKey(dest: String, dLat: Double, dLng: Double) = "${DecisionEngine.fold(dest)}@${(dLat * 10).toLong()},${(dLng * 10).toLong()}"

    // Everything the verdict was made from, written out (audit A2-12: two hash codes could meet, and a switch or the
    // proximity changing kept the old verdict).
    // A fingerprint, not the lists themselves (audit 27 H-07.1: the whole zone JSON, up to 100 KB, was copied into a new
    // string twice an offer and kept in every remembered verdict). Two independent 64-bit sums and the lengths, worked out
    // once per list: no two lists the driver could hold meet (A2-12's collision).
    private fun verdictHash(userExclude: Boolean, config: EngineConfig, globalJson: String) =
        "$userExclude|${config.destExcludeProximityMaxKm}|${fingerprint(config.destExcludeZonesJson)}|${fingerprint(globalJson)}"

    @app.sabbaq.core.Shared private var printed: Pair<String, String>? = null
    @app.sabbaq.core.Shared private var printedGlobal: Pair<String, String>? = null

    private fun fingerprint(json: String): String {
        val memo = if (json === printed?.first) printed else if (json === printedGlobal?.first) printedGlobal else null
        memo?.let { return it.second }
        var a = -0x340d631b7bdddcdbL
        var b = 0x7b2a3c4d5e6f7081L
        for (c in json) {
            a = (a xor c.code.toLong()) * 0x100000001b3L
            b = (b + c.code.toLong()) * -0x61c8864680b583ebL
        }
        val out = "${json.length}:${a.toULong().toString(16)}:${b.toULong().toString(16)}"
        if (printed?.first !== json) { printedGlobal = printed; printed = json to out }
        return out
    }

    // A clock set back is no fresh verdict: only an age from zero to the TTL is.
    private fun rememberedVerdict(dest: String, dLat: Double, dLng: Double, userExclude: Boolean, config: EngineConfig, globalJson: String): Verdict? =
        verdicts[verdictKey(dest, dLat, dLng)]?.takeIf {
            // A verdict the place cache could change (not excluded: unknown or cleared) is the cache's of then (audit 27
            // M-04); a destination found inside an excluded zone stays so for its ten minutes, as the reference keeps it.
            it.zonesHash == verdictHash(userExclude, config, globalJson) && (it.excluded || it.index === env.poiIndex()) &&
                env.nowMs() - it.atMs in 0 until config.policy.zones.verdictTtlMs
        }

    /** Forget remembered exclude verdicts (after the driver edits a zone list). */
    fun clear() {
        verdicts.clear()
        lastResolved = null
    }

    private fun direction(config: EngineConfig, dLat: Double, dLng: Double, ride: ParsedRide): DirectionVerdict =
        if (config.destZonesBearingEnabled) {
            ZoneGeo.directionFromMarkers(dLat, dLng, ride.markers, config.destZonesJson, config.destZonesBearingMarginDeg)
        } else DirectionVerdict.INCONCLUSIVE

    /**
     * An exclude zone in force (own or shared) lies within 15 km of the driver. The driver's own zones count only while
     * their switch is on (audit 27 C-05: zones the driver turned off refused offers as «unknown, a zone nearby»).
     */
    private fun excludeZoneNearby(userExclude: Boolean, config: EngineConfig, globalJson: String, dLat: Double, dLng: Double): Boolean =
        (userExclude && ZoneGeo.hasZones(ZoneGeo.nearDriver(config.destExcludeZonesJson, dLat, dLng, config.policy.zones.unknownExcludeRadiusKm))) ||
            ZoneGeo.hasZones(ZoneGeo.nearDriver(globalJson, dLat, dLng, config.policy.zones.unknownExcludeRadiusKm))

    /**
     * `b9.execute`: 1 inside an exclude zone, 0 clearly outside (or no zones), -1 undecided — no
     * point, a fuzzy text match, a point closer to the edge than its precision, or a broad point inside.
     */
    private fun classify(coords: DoubleArray?, pointKind: String, matchType: String?, precisionM: Double, zonesJson: String): Pair<Int, Double?> {
        coords ?: return -1 to null
        val edge = ZoneGeo.edgeDistance(coords[0], coords[1], zonesJson) ?: return 0 to null
        val edgeM = edge.km * 1000.0
        val undecided = (pointKind == "text" && matchType != "exact") || edgeM < precisionM || (edge.inside && precisionM > 200.0)
        return if (undecided) -1 to edgeM else (if (edge.inside) 1 else 0) to edgeM
    }

    /** The last address lookup is reused while the cache, text, driver (0.01°) and radius are unchanged (`Y8`). */
    /**
     * Where the engine places [dest]: the place cache's point, a Plus Code over it, or a national short address from the
     * cache. [pendingCode] is a national address the cache does not hold yet (the caller asks for it); with no exact text
     * match its point is unknown until then. One source for [evaluate] and the zone diagnosis.
     */
    class Located(val point: DoubleArray?, val kind: String, val matchType: String?, val precisionM: Double, val pendingCode: String?,
                  /** The district outline when the destination was placed by the district its address names. */
                  val area: List<DoubleArray>? = null)

    /**
     * The minutes to [pickup] when Jeeny has not written them yet («يبعُد  دقائق»), as a range ([PickupEstimate]): only
     * from a fresh driver position and a firm place (a code or an exact name; a guess or a district gives none). With
     * no range the offer waits for Jeeny's number as before.
     */
    fun pickupMinutes(pickup: String, config: EngineConfig): IntRange? {
        val loc = env.driverLocation() ?: return null
        val dLat = loc.getOrNull(0) ?: return null
        val dLng = loc.getOrNull(1) ?: return null
        if (dLat == 0.0 && dLng == 0.0) return null
        val age = env.driverFixAgeMs() ?: return null
        if (age !in 0..PickupEstimate.MAX_FIX_AGE_MS) return null
        val l = locate(pickup, dLat, dLng, config)
        val p = l.point?.takeUnless { l.area != null || (l.kind == "text" && l.matchType != "exact") }
        // Not placed yet: looked up as a destination is (the same geocoder queue; privacy policy «عنوان الالتقاط», owner
        // 2026-12-04), so the next card from that place is decided at once; this one waits for Jeeny's number.
        if (p == null) {
            env.requestGeocode(l.pendingCode?.uppercase() ?: pickup)
            return null
        }
        val road = env.roadFactor().takeIf { it.isFinite() }?.coerceIn(1.0, 3.0) ?: 1.0
        val km = ZoneGeo.haversineKm(dLat, dLng, p[0], p[1])
        val spreadKm = l.precisionM.coerceIn(0.0, 5_000.0) / 1000.0
        return PickupEstimate.range((km - spreadKm).coerceAtLeast(0.0) * road, (km + spreadKm) * road)
    }

    fun locate(dest: String, dLat: Double, dLng: Double, config: EngineConfig): Located {
        // The codes first: a Plus Code or a cached national address is the place, and the name search (a near-spelling
        // walk) is not run for it (audit 27 H-07.2).
        val plus = PlusCodes.resolve(dLat, dLng, dest)
        if (plus != null) return Located(doubleArrayOf(plus.lat, plus.lng), "plus_code", null, plus.precisionM, null)
        val code = PlusCodes.nationalCode(dest)
        val hit = code?.let { env.poiIndex()?.nationalCode(it, dLat, dLng) }
        if (hit != null) return Located(hit, "natl_code", null, 40.0, null)
        var coords: DoubleArray? = null
        var matchType: String? = null
        var precision = 500.0
        env.poiIndex()?.let { index ->
            val r = resolve(index, dest, dLat, dLng, config.destExcludeProximityMaxKm, config.policy.skeletonWords)
            coords = r.point; matchType = r.matchType; precision = r.precisionM
        }
        // The district only when no exact place was found for this very lookup (audit 27 H-01: a shared field read twice
        // could be another thread's lookup).
        val exact = coords != null && matchType == "exact"
        if (code == null) return (if (exact) null else byDistrict(dest, null)) ?: Located(coords, "text", matchType, precision, null)
        return if (!exact) byDistrict(dest, code) ?: byCodeDistrict(code)
            ?: Located(null, "natl_code_pending", matchType, precision, code)
            else Located(coords, "text", matchType, precision, code)
    }

    /**
     * The name found no place: the district the address names («Bosna Grill, As Salamah», «…، حي المروة، جدة») from the
     * outlines on the phone, an area that decides a zone only when it lies wholly inside or outside it. Only after an
     * exact name failed, over the city's ~150 districts in memory: the offer waits under a millisecond for it.
     */
    /**
     * A national short address whose building is not cached yet: its first four letters name its district, so another
     * cached code of the same four letters places it in the district outline around that one (one district only).
     */
    private fun byCodeDistrict(code: String): Located? {
        val districts = env.districts()
        if (districts.isEmpty()) return null
        val around = env.poiIndex()?.nationalPrefix(code).orEmpty().mapNotNull { CityIndex.districtAround(districts, it[0], it[1]) }
        val d = around.distinctBy { it.name }.singleOrNull()?.takeIf { it.ring.isNotEmpty() } ?: return null
        val (centre, radiusM) = DistrictMatch.centre(d.ring)
        return Located(centre, "district", "exact", radiusM, code, d.ring)
    }

    private fun byDistrict(dest: String, code: String?): Located? {
        // A district parsed with no corners places nothing (audit 27 M-01): unplaced, never a point at 0,0.
        val d = DistrictMatch.find(dest, env.districts())?.takeIf { it.ring.isNotEmpty() } ?: return null
        val (centre, radiusM) = DistrictMatch.centre(d.ring)
        return Located(centre, "district", "exact", radiusM, code, d.ring)
    }

    private fun resolve(index: PoiIndex, text: String, dLat: Double, dLng: Double, maxKm: Double, words: SkeletonWords): ResolvedCoords {
        val latKey = (dLat * 100).toLong()
        val lngKey = (dLng * 100).toLong()
        lastResolved?.let { r ->
            if (r.index === index && r.text == text && r.latKey == latKey && r.lngKey == lngKey && r.maxKm == maxKm && r.words == words) return r.coords
        }
        val coords = runCatching { index.resolve(text, dLat, dLng, maxKm, words) }.getOrElse { ResolvedCoords(null, null, 500.0) }
        lastResolved = Resolved(index, text, latKey, lngKey, maxKm, words, coords)
        return coords
    }

    private fun remember(key: String, verdict: Verdict) {
        // The oldest out, not all 500 at once (audit 27 M-07).
        if (verdicts.size >= MAX_VERDICTS) verdicts.entries.minByOrNull { it.value.atMs }?.let { verdicts.remove(it.key) }
        verdicts[key] = verdict
    }

    companion object {
        private const val MAX_VERDICTS = 500
    }
}
