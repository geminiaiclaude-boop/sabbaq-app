package app.sabbaq.core.engine.zones

import kotlin.math.ceil
import kotlin.math.floor

/**
 * Jeeny 24.1 draws the offer card with «يبعُد  دقائق» before its route arrives, and in most offers the number never
 * comes before the offer ends (fleet 2026-11-21..12-04: 119 cards with no minutes and no distance; 54 offers rejected by
 * the time condition on that alone, 16 of them then accepted by hand). Sabbaq estimates the minutes itself: the road
 * distance to the pickup (straight line × the city's road factor, [RoadCircuity]) at the slowest and the fastest speeds
 * Jeeny's own cards show. A range the driver's time condition takes whole, or refuses whole, decides the offer now;
 * anything between waits for Jeeny's number as before (owner 2026-12-04: «سباق يجب ان يعالج شروط السايق»).
 */
object PickupEstimate {
    /**
     * Metres per minute on Jeeny's cards that show both the minutes and the distance to the rider (fleet samples, 50
     * cards, 2026-12-04): the slowest and the fastest of them all (191 and 969, median 518), not percentiles, so the
     * estimate never says «surely within» or «surely beyond» for a pickup slower or faster than any card has shown.
     */
    const val SLOW_M_PER_MIN = 190.0
    const val FAST_M_PER_MIN = 970.0

    /** A position older than this may be far from the driver: no estimate from it. */
    const val MAX_FIX_AGE_MS = 10L * 60_000L

    /** The minutes for a road between [lowKm] and [highKm]; null for an impossible span. */
    fun range(lowKm: Double, highKm: Double): IntRange? {
        if (!lowKm.isFinite() || !highKm.isFinite() || lowKm < 0.0 || highKm < lowKm || highKm > 200.0) return null
        val first = floor(lowKm * 1000.0 / FAST_M_PER_MIN).toInt()
        val last = ceil(highKm * 1000.0 / SLOW_M_PER_MIN).toInt().coerceAtLeast(first)
        return first..last
    }

    /**
     * The minutes to decide with when the whole [range] passes the time condition ([minTime]..[maxTime], 0 = open), or
     * fails it on one side; null when the range crosses a bound (no decision from the estimate).
     */
    fun settle(range: IntRange, minTime: Double, maxTime: Double): Int? {
        val lowOk = minTime <= 0.0 || range.first >= minTime
        val highOk = maxTime <= 0.0 || range.last <= maxTime
        return when {
            lowOk && highOk -> range.last
            maxTime > 0.0 && range.first > maxTime -> range.first
            minTime > 0.0 && range.last < minTime -> range.last
            else -> null
        }
    }
}
