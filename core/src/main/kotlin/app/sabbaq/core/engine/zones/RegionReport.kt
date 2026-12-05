package app.sabbaq.core.engine.zones

import app.sabbaq.core.engine.EngineConfig

/**
 * Where a driver works and how their zones stand, for support (owner, 2026-11-09: «the driver page needs the country
 * and city when zones and places go wrong»). Sent every 6 hours as `DEVICE_INFO region`, e.g.
 * `cc=sa,city=riyadh,fix=12,in=2:1,ex=3:1,sh=16:1,pl=1500`: the mobile network's country, the city map pack's id (never coordinates), the position's age in
 * minutes, own include and exclude zones and the shared ones that apply (count:on), and the place cache's size.
 * Then what the phone holds of its city ([CityFiles], owner 2026-11-11: «did the zone and place files reach the phone?»):
 * `nm=4392,ds=180,mp=1,rz=1`.
 */
object RegionReport {
    private val CITY = Regex("[^a-z0-9_-]")
    private val COUNTRY = Regex("^[a-z]{2}$")
    /** The server's detail rule (`^[a-z0-9_.:=,-]{1,96}$`). */
    private const val MAX_DETAIL = 96

    /**
     * What the phone holds of the driver's city: the places in its names file (0 = none for this city), its district
     * outlines, whether its offline map is in place, and the administration's ready zones listed for the city.
     */
    data class CityFiles(val names: Int, val districts: Int, val map: Boolean, val ready: Int)

    fun detail(city: String?, fixAgeMs: Long?, config: EngineConfig, places: Int?, country: String? = null, files: CityFiles? = null): String {
        val parts = ArrayList<String>()
        // The mobile network's country (two letters): most drivers sign in with Google and have no phone number on file.
        country?.lowercase()?.takeIf { COUNTRY.matches(it) }?.let { parts += "cc=$it" }
        parts += "city=" + (city?.lowercase()?.replace(CITY, "")?.take(24)?.ifEmpty { null } ?: "unknown")
        parts += "fix=" + (fixAgeMs?.let { (it / 60_000L).coerceIn(0L, 99_999L).toString() } ?: "none")
        parts += "in=${ZoneGeo.count(config.destZonesJson)}:${if (config.destZonesEnabled) 1 else 0}"
        parts += "ex=${ZoneGeo.count(config.destExcludeZonesJson)}:${if (config.destExcludeZonesEnabled) 1 else 0}"
        val sharedOn = config.sharedZonesOn
        parts += "sh=${ZoneGeo.count(config.globalDestExcludeZonesJson)}:${if (sharedOn) 1 else 0}"
        parts += "pl=" + (places?.coerceIn(0, 9_999_999)?.toString() ?: "none")
        // cc (when known), city, fix, in, ex, sh, pl: never dropped to make room (audit A2-23: counted as seven even
        // without cc, so «pl» could go).
        val base = parts.size
        if (files != null) {
            parts += "nm=" + files.names.coerceIn(0, 99_999)
            parts += "ds=" + files.districts.coerceIn(0, 9_999)
            parts += "mp=" + (if (files.map) 1 else 0)
            parts += "rz=" + files.ready.coerceIn(0, 999)
        }
        // A long city id leaves no room for every file field: the last ones give way, the zone state never does.
        while (parts.size > base && parts.joinToString(",").length > MAX_DETAIL) parts.removeAt(parts.lastIndex)
        return parts.joinToString(",")
    }
}
