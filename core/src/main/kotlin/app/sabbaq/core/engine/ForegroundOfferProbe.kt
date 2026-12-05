package app.sabbaq.core.engine

/**
 * The foreground offer probe (Gemini 279 #42): while the ride app is in front and has sent no accessibility event for a
 * period, its window is read anyway, so an offer drawn without an event is still seen. Production, 30 days to
 * 2026-12-01: of 102 offers drivers accepted by hand that Sabbaq never saw, 17 came after two minutes with no event
 * from the phone at all. Off unless the policy sets `timing.probe_interval_ms` (schema 15): a read every few tens of
 * milliseconds costs battery a phone must show first. A probe never replaces a read in flight or booked: it only reads
 * when nothing else does.
 */
object ForegroundOfferProbe {
    const val MIN_INTERVAL_MS = 45L
    /** How often an off probe looks at the policy again. */
    const val OFF_RECHECK_MS = 5_000L

    /** The period in force: 0 = off; anything under the floor is the floor, so no policy can make it spin. */
    fun interval(policyMs: Long): Long = if (policyMs <= 0L) 0L else policyMs.coerceIn(MIN_INTERVAL_MS, 1_000L)

    /** Whether a probe read runs now. */
    fun due(intervalMs: Long, nowMs: Long, lastRideEventMs: Long, rideInFront: Boolean, readBusy: Boolean, tapPending: Boolean): Boolean =
        intervalMs > 0L && rideInFront && !readBusy && !tapPending && nowMs - lastRideEventMs >= intervalMs
}
