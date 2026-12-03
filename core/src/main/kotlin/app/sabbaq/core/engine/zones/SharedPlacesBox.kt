package app.sabbaq.core.engine.zones

import app.sabbaq.core.engine.EngineConfig

/**
 * The box the shared places are fetched for (audit 31-09): the driver's active zones, the ones they go to and avoid and
 * the ready places they turned on, with a margin of 0.05° (about 5 km) for addresses at their edges. The server takes
 * three degrees each way at most; zones spread wider (two cities) are cut to the three degrees around the driver.
 * Null when no zone is on: nothing to place.
 */
data class SharedPlacesBox(val minLat: Double, val minLng: Double, val maxLat: Double, val maxLng: Double) {
    /** The same box over and over keeps its «since»; coordinates to 0.01° (about 1 km). */
    val key: String get() = listOf(minLat, minLng, maxLat, maxLng).joinToString(",") { (kotlin.math.round(it * 100) / 100.0).toString() }

    companion object {
        const val MARGIN_DEG = 0.05
        const val MAX_SPAN_DEG = 3.0

        fun of(cfg: EngineConfig, driver: DoubleArray?): SharedPlacesBox? {
            val polygons = buildList {
                if (cfg.destZonesEnabled) addAll(ZoneGeo.polygons(cfg.destZonesJson))
                if (cfg.destExcludeZonesEnabled) addAll(ZoneGeo.polygons(cfg.destExcludeZonesJson))
                if (cfg.sharedZonesOn) addAll(ZoneGeo.polygons(cfg.globalDestExcludeZonesJson))
            }.filter { it.lats.isNotEmpty() }
            if (polygons.isEmpty()) return null
            var minLat = polygons.minOf { it.lats.min() } - MARGIN_DEG
            var maxLat = polygons.maxOf { it.lats.max() } + MARGIN_DEG
            var minLng = polygons.minOf { it.lngs.min() } - MARGIN_DEG
            var maxLng = polygons.maxOf { it.lngs.max() } + MARGIN_DEG
            if (maxLat - minLat > MAX_SPAN_DEG || maxLng - minLng > MAX_SPAN_DEG) {
                // Around the driver (or the middle of the zones when the position is unknown), cut to the server's limit.
                val cLat = driver?.getOrNull(0) ?: ((minLat + maxLat) / 2)
                val cLng = driver?.getOrNull(1) ?: ((minLng + maxLng) / 2)
                val half = MAX_SPAN_DEG / 2
                minLat = maxOf(minLat, cLat - half); maxLat = minOf(maxLat, cLat + half)
                minLng = maxOf(minLng, cLng - half); maxLng = minOf(maxLng, cLng + half)
                if (maxLat <= minLat || maxLng <= minLng) return null
            }
            return SharedPlacesBox(minLat.coerceIn(-90.0, 90.0), minLng.coerceIn(-180.0, 180.0), maxLat.coerceIn(-90.0, 90.0), maxLng.coerceIn(-180.0, 180.0))
        }
    }
}
