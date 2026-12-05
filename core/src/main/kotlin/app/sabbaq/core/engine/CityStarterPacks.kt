package app.sabbaq.core.engine

/**
 * A suggested start for a new driver in a city (Gemini 279 #273, owner 2026-12-03 «ابني»): measured from the fleet's own
 * Jeeny cards (screen samples, 60 days to 2026-12-03, the city from each driver's region report), never written by hand.
 * The fare floor is the city's lower quartile, so only its cheapest quarter of offers is left; the pickup limit is the
 * upper quartile of its pickup minutes. Shown only to a driver with no fare or time condition yet, and applied only by
 * the driver's own tap; nothing is set by itself. A city without enough cards (Amman: no Petra offer yet) has none.
 */
object CityStarterPacks {
    class Pack(val city: String, val minFare: Double, val maxPickupMinutes: Int, val samples: Int)

    private val PACKS = listOf(
        Pack("jeddah", minFare = 6.5, maxPickupMinutes = 11, samples = 342),
        Pack("riyadh", minFare = 7.0, maxPickupMinutes = 10, samples = 150),
        Pack("dammam", minFare = 7.5, maxPickupMinutes = 10, samples = 75),
    )

    /** The fewest cards a city's figures rest on. */
    const val MIN_SAMPLES = 50

    fun forCity(city: String?): Pack? = PACKS.firstOrNull { it.city == city && it.samples >= MIN_SAMPLES }
}
