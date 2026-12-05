package app.sabbaq.core.engine.zones

/**
 * How much longer the road is than the straight line, city by city: the median of road ÷ straight distance over trips
 * 2–60 km long between points on the roads of each Sabbaq city (OSRM driving routes, scripts/maps/road_circuity.py,
 * measured 2026-12-04). «أقصى بُعد للوجهة» reads the driver's road km: the straight line times this factor is the road
 * (owner: the distance by the road, not a line). A city not listed takes the median of all the cities.
 */
object RoadCircuity {
    /** Every city's trips together (494 trips in 26 cities). */
    const val DEFAULT = 1.52

    /**
     * Each city's median leaned toward [DEFAULT] by its count, (n·median + 10·DEFAULT) / (n + 10): a city measured on a
     * few trips (Yanbu 3, Jazan 5) is not decided by them. Al Baha's mountain roads are the longest by far.
     */
    private val BY_CITY = mapOf(
        "riyadh" to 1.43, "jeddah" to 1.61, "makkah" to 1.49, "madinah" to 1.52, "dammam" to 1.47, "ahsa" to 1.53,
        "jubail" to 1.55, "taif" to 1.6, "tabuk" to 1.54, "abha" to 1.59, "qassim" to 1.45, "hail" to 1.53,
        "jazan" to 1.54, "najran" to 1.53, "yanbu" to 1.43, "kharj" to 1.55, "hafr" to 1.53, "arar" to 1.64,
        "sakaka" to 1.5, "baha" to 2.08, "rabigh" to 1.61, "majmaah" to 1.68,
        "amman" to 1.44, "zarqa" to 1.47, "irbid" to 1.43, "aqaba" to 1.53,
    )

    fun of(cityId: String?): Double = cityId?.let { BY_CITY[it] } ?: DEFAULT
}
