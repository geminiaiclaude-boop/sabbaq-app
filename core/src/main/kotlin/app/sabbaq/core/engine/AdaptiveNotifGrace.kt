package app.sabbaq.core.engine

/**
 * How long a notification offer waits for the ride app's window (audit 33-07). The wait exists for what only the window
 * shows: the destination, or a fare or time the notification left out. When no condition needs them, the window adds
 * nothing and the accept goes almost at once; with the screen off the window may never come.
 */
object AdaptiveNotifGrace {
    const val SCREEN_OFF_MS = 60L
    const val LOCKED_MS = 140L

    fun ms(policyGraceMs: Long, a11yConnected: Boolean, ride: ParsedRide, config: EngineConfig, interactive: Boolean, locked: Boolean): Long {
        if (!a11yConnected) return 0L
        val windowNeeded = config.destinationMatters ||
            (ride.price == null && FramePlan.fareMatters(config)) ||
            (ride.minutes == null && (config.timeFilterOn || config.pickupKmOn))
        if (windowNeeded) return policyGraceMs
        return when {
            !interactive -> minOf(SCREEN_OFF_MS, policyGraceMs)
            locked -> minOf(LOCKED_MS, policyGraceMs)
            else -> policyGraceMs
        }
    }
}
