package app.sabbaq.core.engine

/**
 * The paths the first accept pays for on a cold phone (the gesture path's first use, the readers' code) are warmed when
 * the service connects; after a quiet spell the system may have let them go cold again (Gemini 279 #35). They are warmed
 * again after [idle] with no event from the ride app, and when the phone is unlocked. The idle time is the policy's
 * (`timing.rewarm_idle_ms`, schema 17), 0 = never again after the first warm-up.
 */
object ReWarm {
    const val IDLE_MS = 300_000L
    /** How often the idle check looks: a quarter of the shortest idle the policy allows to matter. */
    const val CHECK_MS = 60_000L
    /** An unlock moments after a warm-up warms nothing again. */
    const val UNLOCK_GAP_MS = 30_000L

    /** [now], [lastRideEvent] and [lastWarm] on one monotonic clock. */
    fun idleDue(now: Long, lastRideEvent: Long, lastWarm: Long, idle: Long): Boolean =
        idle > 0L && now - lastRideEvent >= idle && now - lastWarm >= idle

    fun unlockDue(now: Long, lastWarm: Long, idle: Long): Boolean = idle > 0L && now - lastWarm >= UNLOCK_GAP_MS
}
