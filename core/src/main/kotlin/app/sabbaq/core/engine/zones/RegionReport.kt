package app.sabbaq.core.engine.zones

import app.sabbaq.core.engine.EngineConfig

/**
 * Where a driver works and how their zones stand, for support (owner, 2026-11-09: «the driver page needs the country
 * and city when zones and places go wrong»). Sent every 6 hours as `DEVICE_INFO region`, e.g.
 * `city=riyadh,fix=12,in=2:1,ex=3:1,sh=16:1,pl=1500`: the city map pack's id (never coordinates), the position's age in
 * minutes, own include and exclude zones and the shared ones that apply (count:on), and the place cache's size.
 */
object RegionReport {
    private val CITY = Regex("[^a-z0-9_-]")

    fun detail(city: String?, fixAgeMs: Long?, config: EngineConfig, places: Int?): String {
        val parts = ArrayList<String>()
        parts += "city=" + (city?.lowercase()?.replace(CITY, "")?.take(24)?.ifEmpty { null } ?: "unknown")
        parts += "fix=" + (fixAgeMs?.let { (it / 60_000L).coerceIn(0L, 99_999L).toString() } ?: "none")
        parts += "in=${ZoneGeo.count(config.destZonesJson)}:${if (config.destZonesEnabled) 1 else 0}"
        parts += "ex=${ZoneGeo.count(config.destExcludeZonesJson)}:${if (config.destExcludeZonesEnabled) 1 else 0}"
        val sharedOn = config.destExcludeZonesEnabled && !config.globalDestExcludeOptOut
        parts += "sh=${ZoneGeo.count(config.globalDestExcludeZonesJson)}:${if (sharedOn) 1 else 0}"
        parts += "pl=" + (places?.coerceIn(0, 9_999_999)?.toString() ?: "none")
        return parts.joinToString(",")
    }
}
