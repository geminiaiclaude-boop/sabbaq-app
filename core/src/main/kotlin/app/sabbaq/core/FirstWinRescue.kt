package app.sabbaq.core

/**
 * «لماذا لم يأتِك قبول بعد؟» (audit 33-16): a driver monitoring for [MIN_MONITORING_MS] with no confirmed accept today
 * is told the first cause the phone itself shows, in this order: no supported ride app installed, another tapping
 * service on, every offer turned down by the conditions, taps sent but never confirmed, Jeeny without notification
 * access. Nothing when none shows: no guess is put on screen.
 */
object FirstWinRescue {
    const val MIN_MONITORING_MS = 20 * 60_000L
    /** A card the driver dismissed stays away this long (Gemini 279 #276). */
    const val COOLDOWN_MS = 6 * 60 * 60_000L

    /** True while a dismissal made at [dismissedAtMs] still holds. */
    fun cooling(dismissedAtMs: Long, nowMs: Long): Boolean = dismissedAtMs > 0L && nowMs - dismissedAtMs in 0 until COOLDOWN_MS

    /**
     * The driver's conditions loosened one step when they turned down every offer today (Gemini 279 #276): the lowest fare
     * down a fifth and the longest pickup up three minutes (60 at most); each only when it is on. The driver takes it
     * with one tap and can put the old back.
     */
    fun relaxed(c: app.sabbaq.core.engine.EngineConfig): app.sabbaq.core.engine.EngineConfig = c.copy(
        minPrice = if (c.priceEnabled && c.minPrice > 0.0) kotlin.math.floor(c.minPrice * 0.8) else c.minPrice,
        maxTime = if (c.timeEnabled && c.maxTime > 0) minOf(c.maxTime + 3, 60) else c.maxTime,
    )

    enum class Cause { NO_RIDE_APP, OTHER_TAPPER, CONDITIONS_TOO_STRICT, TAPS_UNCONFIRMED, NOTIFICATION_ACCESS }

    data class Inputs(
        val monitoringMs: Long, val acceptedToday: Long, val seenToday: Long, val matchedToday: Long, val rejectedToday: Long,
        val unconfirmedToday: Int, val rideAppInstalled: Boolean, val otherTappers: Int, val notificationAccessMissing: Boolean,
    )

    fun cause(i: Inputs): Cause? {
        if (i.monitoringMs < MIN_MONITORING_MS || i.acceptedToday > 0) return null
        return when {
            !i.rideAppInstalled -> Cause.NO_RIDE_APP
            i.otherTappers > 0 -> Cause.OTHER_TAPPER
            i.seenToday >= 5 && i.matchedToday == 0L && i.rejectedToday >= 5 -> Cause.CONDITIONS_TOO_STRICT
            i.unconfirmedToday >= 3 -> Cause.TAPS_UNCONFIRMED
            i.notificationAccessMissing -> Cause.NOTIFICATION_ACCESS
            else -> null
        }
    }
}
