package app.sabbaq.core.engine

/**
 * When a trip ends, read from the ride app's screens (audit 33-12, Gemini 279 #272): trip screens for [MIN_TRIP_MS] or
 * more, then a ride-app screen that is no trip (home, an offer). A shorter run of trip screens is a glance at a trip
 * page, not a ride; trip screens [STALE_MS] apart are two trips.
 */
class TripLifecycle {
    private var startedAt = 0L
    private var lastTripAt = 0L

    fun tripScreen(nowMs: Long) {
        if (startedAt == 0L || nowMs - lastTripAt > STALE_MS) startedAt = nowMs
        lastTripAt = nowMs
    }

    /** A ride-app screen that is no trip: true once, for a trip of [MIN_TRIP_MS] or more that just ended. */
    fun otherScreen(nowMs: Long): Boolean {
        if (startedAt == 0L) return false
        val ended = lastTripAt - startedAt >= MIN_TRIP_MS && nowMs - lastTripAt in 0..STALE_MS
        startedAt = 0L
        lastTripAt = 0L
        return ended
    }

    companion object {
        const val MIN_TRIP_MS = 90_000L
        const val STALE_MS = 10 * 60_000L
    }
}
