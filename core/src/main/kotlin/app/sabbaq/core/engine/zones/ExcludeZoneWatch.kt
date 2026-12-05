package app.sabbaq.core.engine.zones

import app.sabbaq.core.engine.DecisionEngine
import app.sabbaq.core.engine.EngineConfig

/**
 * The reference engine's post-accept exclude check (`Mb`): an accepted ride whose destination
 * could not be placed is accepted at once ("exclude_zone_unknown_fail_open"), and the destination
 * keeps being located afterwards. When it turns out to lie inside an active exclude zone the driver
 * is warned, so they can cancel the ride in the ride app.
 *
 * Two paths reach the warning, both here:
 * - right after the accept, attempts at 0 s, then 20 s, 40 s, 120 s and 120 s later
 *   ([RETRY_DELAYS_MS]); the place cache is read on every attempt, the network only on the first two;
 * - whenever the background geocoder places an address that was accepted in the last two hours.
 * Each address warns at most once per 30 minutes. Pure state; the app supplies time and lookups.
 */
class ExcludeZoneWatch(private val nowMs: () -> Long) {
    private val accepted = LinkedHashMap<String, Long>()
    private val warned = LinkedHashMap<String, Long>()

    /** Forgets every accepted ride and warning (another account). */
    fun clear() {
        accepted.clear()
        warned.clear()
    }

    /** `Mb.connect`: exclude zones are on and at least one usable zone applies (own, or the global list unless opted out). */
    fun applies(config: EngineConfig): Boolean =
        (config.destExcludeZonesEnabled && ZoneGeo.hasZones(config.destExcludeZonesJson)) ||
            (config.sharedZonesOn && ZoneGeo.hasZones(config.globalDestExcludeZonesJson))

    /**
     * `Mb.handler`: the point is inside one of those zones, as surely as the zone stage would say it (audit 08 UPG-12):
     * a point nearer the edge than its precision, or a broad one (over 200 m) inside, is no warning; the stage does not
     * reject on it either, and a false «inside an excluded zone» can make the driver cancel a good ride.
     */
    fun inside(config: EngineConfig, lat: Double, lng: Double, precisionM: Double = 0.0, driver: DoubleArray? = null): Boolean {
        fun surely(json: String): Boolean {
            val edge = ZoneGeo.edgeDistance(lat, lng, json) ?: return false
            return edge.inside && edge.km * 1000.0 >= precisionM && precisionM <= BROAD_M
        }
        if (config.destExcludeZonesEnabled && surely(config.destExcludeZonesJson)) return true
        // The shared places the zone stage applies: near the driver, as ZoneEngine filters them (audit 27 M-08).
        val shared = driver?.takeIf { !(it[0] == 0.0 && it[1] == 0.0) }
            ?.let { ZoneGeo.nearDriver(config.globalDestExcludeZonesJson, it[0], it[1], config.globalZoneProximityKm) }
            ?: config.globalDestExcludeZonesJson
        return config.sharedZonesOn && surely(shared)
    }

    /** Remembers an accepted destination for the geocoder path (two hours, 64 entries). */
    @app.sabbaq.core.Synced
    fun recordAccepted(destination: String) {
        val keys = listOfNotNull(DecisionEngine.fold(destination).takeIf { it.isNotEmpty() }, codeKey(destination))
        if (keys.isEmpty()) return
        val now = nowMs()
        for (key in keys) { accepted.remove(key); accepted[key] = now }
        while (accepted.size > MAX_ENTRIES) accepted.remove(accepted.keys.first())
    }

    /**
     * The address's national short code as a key of its own (audit 27 H-05): the geocoder places «…، RRRD2929» by its
     * code alone and reports the code, which matched no accepted destination, so no warning ever followed it.
     */
    private fun codeKey(text: String): String? = PlusCodes.nationalCode(text)?.let { "code:$it" }

    /** One key per place for the warning: its code when it has one, else its folded words. */
    private fun warnKey(text: String): String = codeKey(text) ?: DecisionEngine.fold(text)

    /** The accepted destinations still inside the two-hour window, to keep across a restart of the process. */
    @app.sabbaq.core.Synced
    fun exportAccepted(): Map<String, Long> = accepted.filterValues { nowMs() - it in 0..ACCEPT_WINDOW_MS }

    @app.sabbaq.core.Synced
    fun restoreAccepted(saved: Map<String, Long>) {
        saved.entries.filter { nowMs() - it.value in 0..ACCEPT_WINDOW_MS }.sortedBy { it.value }.forEach { (k, at) ->
            if (k !in accepted) accepted[k] = at
        }
        while (accepted.size > MAX_ENTRIES) accepted.remove(accepted.keys.first())
    }

    /** `Mb.execute`: [destination] was accepted within the last two hours. */
    @app.sabbaq.core.Synced
    fun acceptedRecently(destination: String): Boolean {
        val at = accepted[DecisionEngine.fold(destination)] ?: codeKey(destination)?.let { accepted[it] } ?: return false
        return nowMs() - at in 0..ACCEPT_WINDOW_MS
    }

    /** `Mb.observer`: true the first time an address warns in 30 minutes, and records it. */
    @app.sabbaq.core.Synced
    fun claimWarning(destination: String): Boolean {
        val key = warnKey(destination)
        if (key.isEmpty()) return false
        val now = nowMs()
        warned[key]?.let { if (now - it in 0 until WARN_DEDUPE_MS) return false }
        // A key already there is renewed, not a reason to drop another (M-08).
        if (key !in warned && warned.size >= MAX_ENTRIES) warned.minByOrNull { it.value }?.let { warned.remove(it.key) }
        warned[key] = now
        return true
    }

    /** What the attempt after an accept should do next. */
    sealed class Step {
        /** Warn the driver now. */
        object Warn : Step()
        /** Placed outside every exclude zone, or nothing applies: stop. */
        object Done : Step()
        /** Not placed yet: try again after [delayMs]. */
        data class Retry(val delayMs: Long) : Step()
    }

    /**
     * One attempt (`Mb.process`): [point] is where the cache or the network placed [destination]
     * on attempt [attempt] (0-based), or null when it is still unknown.
     */
    fun attempt(config: EngineConfig, destination: String, attempt: Int, point: DoubleArray?, precisionM: Double = 0.0,
                driver: DoubleArray? = null): Step = when {
        // A negative attempt is no attempt (audit 27 M-08).
        !applies(config) || attempt < 0 -> Step.Done
        point == null -> if (attempt < RETRY_DELAYS_MS.size) Step.Retry(RETRY_DELAYS_MS[attempt]) else Step.Done
        inside(config, point[0], point[1], precisionM, driver) && claimWarning(destination) -> Step.Warn
        else -> Step.Done
    }

    /** The geocoder path (`Mb.listener`): a freshly placed address that was accepted recently. */
    /** [driver]: the shared places near the driver only, as the zone stage applies them (audit 27 M-08). */
    fun onPlaced(config: EngineConfig, address: String, lat: Double, lng: Double, precisionM: Double = 0.0, driver: DoubleArray? = null): Boolean =
        address.isNotBlank() && applies(config) && inside(config, lat, lng, precisionM, driver) && acceptedRecently(address) && claimWarning(address)

    companion object {
        /** `Mb.connect` delays between attempts. */
        val RETRY_DELAYS_MS = longArrayOf(20_000L, 40_000L, 120_000L, 120_000L)
        /** Attempts that may also ask the network (the reference: `i < 2`). */
        const val NETWORK_ATTEMPTS = 2
        const val ACCEPT_WINDOW_MS = 2 * 60 * 60_000L
        const val WARN_DEDUPE_MS = 30 * 60_000L
        /** A point broader than this inside a zone is undecided, as in ZoneEngine.classify. */
        const val BROAD_M = 200.0
        /** The precision of a point the place cache cannot place exactly: ZoneEngine's for an unplaced address. */
        const val UNKNOWN_PRECISION_M = 500.0
        private const val MAX_ENTRIES = 64
    }
}
