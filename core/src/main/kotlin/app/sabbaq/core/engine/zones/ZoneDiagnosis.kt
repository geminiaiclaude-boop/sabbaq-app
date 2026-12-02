package app.sabbaq.core.engine.zones

import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.ParsedRide

/**
 * «تشخيص المناطق الجغرافية»: for a destination the driver types, where it lies on the map and what
 * the zone stage actually does with it right now. The engine verdict runs the real [ZoneEngine]
 * on the place cache only (what an offer sees the moment it appears); the map verdict uses the
 * cached point, else the live lookup's point.
 */
object ZoneDiagnosis {
    enum class Where {
        /** No destination zone or exclude zone is on. */
        NO_ZONES,
        /** The destination could not be placed, neither from the cache nor live. */
        UNPLACED,
        INSIDE_EXCLUDE,
        INSIDE_INCLUDE,
        OUTSIDE_INCLUDE,
        /** Placed, outside every exclude zone, and no destination zone is on. */
        CLEAR,
    }

    data class Report(
        val where: Where,
        /** The zone containing the point (exclude first), when there is one. */
        val zoneName: String?,
        /** The point was in the cache already (else it came from the live lookup). */
        val fromCache: Boolean,
        val point: DoubleArray?,
        /** The zone stage's own rejection reason for this destination now, or null when it lets it through. */
        val engineReject: String?,
        /** The zone stage let it through without placing it ("…_fail_open" or the include default). */
        val engineUnplaced: Boolean,
        /** The district the engine placed the destination in, its corners [lat, lng]; null when placed by a point (Gemini
         * 279 #246: the map showed the point alone, never the area the engine judged). */
        val area: List<DoubleArray>? = null,
    ) {
        /** It should pass, yet the engine rejects it now: its address is not in the cache when the offer appears. */
        val rejectedForNoPoint: Boolean get() = engineReject != null && !fromCache && (where == Where.INSIDE_INCLUDE || where == Where.CLEAR)
    }

    /**
     * [cache] is the place cache, [livePoint] the live lookup's answer (null when none or not
     * asked), [driver] the driver's last position, [districts] the city's outlines the live engine places a district by
     * (audit 27 H-04: without them the diagnosis said «not found» for an address the engine placed by its district).
     */
    fun diagnose(config: EngineConfig, destination: String, cache: PoiIndex?, livePoint: DoubleArray?, driver: DoubleArray?,
                 districts: List<CityIndex.District> = emptyList()): Report {
        val includeOn = config.destZonesEnabled && ZoneGeo.hasZones(config.destZonesJson)
        val dLat = driver?.getOrNull(0) ?: 0.0
        val dLng = driver?.getOrNull(1) ?: 0.0
        // The shared zones the engine applies: near the driver only, as ZoneEngine filters them (audit A2-19: the
        // diagnosis showed a far shared zone as «inside» while the engine did not reject).
        val driverKnown = !(dLat == 0.0 && dLng == 0.0)
        val globalJson = if (config.sharedZonesOn && driverKnown) {
            ZoneGeo.nearDriver(config.globalDestExcludeZonesJson, dLat, dLng, config.globalZoneProximityKm)
        } else "[]"
        val excludeOn = (config.destExcludeZonesEnabled && ZoneGeo.hasZones(config.destExcludeZonesJson)) || ZoneGeo.hasZones(globalJson)
        val env = object : ZoneEnvironment {
            override fun driverLocation(): DoubleArray? = driver
            override fun poiIndex(): PoiIndex? = cache
            override fun requestGeocode(text: String) = Unit
            override fun nowMs(): Long = 0L
            override fun districts(): List<CityIndex.District> = districts
        }
        val engine = ZoneEngine(env)
        // The point the engine itself uses (the policy's spelling words, Plus Codes, national addresses), so the map
        // verdict never disagrees with the engine's own about where the destination is.
        // A guess from a near spelling is no place for the engine (rule 1.5): not for the diagnosis either (A2-19).
        val located = engine.locate(destination, dLat, dLng, config)
        val cached = located.point?.takeUnless { located.kind == "text" && located.matchType != "exact" }
        val point = cached ?: livePoint
        val outcome = engine.evaluate(ParsedRide(destination = destination), config, accepted = false, diagnostic = null)
        val unplaced = outcome.rejectReason == null && (outcome.diagnostic == "exclude_zone_unknown_fail_open" || (includeOn && cached == null))

        // The ready places' names too, as the engine reads them (Gemini 279 #228): all of them before the driver's position
        // is known, the near ones after.
        val globalByName = when {
            !config.sharedZonesOn -> "[]"
            driverKnown -> globalJson
            config.policy.decision.aliasWithoutLocation -> config.globalDestExcludeZonesJson
            else -> "[]"
        }
        if (ZoneAliases.matches(destination, globalByName, config.policy.decision)) {
            return Report(Where.INSIDE_EXCLUDE, null, cached != null, point, outcome.rejectReason, false)
        }
        if (!includeOn && !excludeOn) return Report(Where.NO_ZONES, null, cached != null, point, outcome.rejectReason, false)
        // An alias the driver gave a zone places the destination by its name alone, as the engine does (audit 27 H-04):
        // never «unplaced» for an offer the engine turned down by the alias.
        if (excludeOn && config.destExcludeZonesEnabled && ZoneAliases.matches(destination, config.destExcludeZonesJson, config.policy.decision)) {
            return Report(Where.INSIDE_EXCLUDE, null, cached != null, point, outcome.rejectReason, false)
        }
        if (includeOn && ZoneAliases.matches(destination, config.destZonesJson, config.policy.decision)) {
            return Report(Where.INSIDE_INCLUDE, null, cached != null, point, outcome.rejectReason, false)
        }
        if (point == null) return Report(Where.UNPLACED, null, false, null, outcome.rejectReason, unplaced)
        // A district is an area: it is in a zone only when it lies wholly inside, as the engine judges it (H-04).
        located.area?.takeIf { cached != null }?.let { ring ->
            val ownExclude = if (config.destExcludeZonesEnabled) config.destExcludeZonesJson else "[]"
            val ex = maxOf(DistrictMatch.relation(ring, ownExclude), DistrictMatch.relation(ring, globalJson))
            val inc = if (includeOn) DistrictMatch.relation(ring, config.destZonesJson) else 0
            val where = when {
                ex == 1 -> Where.INSIDE_EXCLUDE
                ex == -1 || inc == -1 -> Where.UNPLACED
                inc == 1 -> Where.INSIDE_INCLUDE
                includeOn -> Where.OUTSIDE_INCLUDE
                else -> Where.CLEAR
            }
            return Report(where, null, true, point, outcome.rejectReason, unplaced, area = ring)
        }
        val excludeZone = (ZoneGeo.polygons(config.destExcludeZonesJson).takeIf { config.destExcludeZonesEnabled }.orEmpty() + ZoneGeo.polygons(globalJson))
            .firstOrNull { ZoneGeo.contains(point[0], point[1], it.lats, it.lngs) }
        val includeZone = if (includeOn) ZoneGeo.polygons(config.destZonesJson).firstOrNull { ZoneGeo.contains(point[0], point[1], it.lats, it.lngs) } else null
        val where = when {
            excludeZone != null -> Where.INSIDE_EXCLUDE
            includeZone != null -> Where.INSIDE_INCLUDE
            includeOn -> Where.OUTSIDE_INCLUDE
            else -> Where.CLEAR
        }
        return Report(where, (excludeZone ?: includeZone)?.name, cached != null, point, outcome.rejectReason, unplaced)
    }
}
