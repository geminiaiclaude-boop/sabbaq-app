package app.sabbaq.core.engine

/**
 * The reference engine's `isSnipingAllowedNow` (reference engine notesA11y 900–961): the driver's
 * own switches and the subscription end date saved on the device, checked against the wall
 * clock — never a network call or a live session. Setting the clock back more than two hours
 * below the newest time ever seen stops it; a smaller jump only re-anchors that time.
 */
object SnipingGate {
    const val CLOCK_TAMPER_THRESHOLD_MS = 2L * 60 * 60 * 1000

    data class Result(val allowed: Boolean, val reason: String?, val newestSeenMs: Long)

    /**
     * [subscriptionEndsAtMs] is saved from every licence answer that confirmed the subscription;
     * 0 means none was ever confirmed on this device, which is refused.
     */
    fun check(
        monitoringWanted: Boolean,
        disclosureAccepted: Boolean,
        subscriptionEndsAtMs: Long,
        newestSeenMs: Long,
        nowMs: Long,
        /** The administration's minimum version is above this build (Sabbaq's update channel). */
        updateRequired: Boolean = false,
        /**
         * The build is not the genuine signed Sabbaq (resigned/repackaged, or debuggable/under a
         * debugger): a reverse-engineered copy. A real signed release is never any of these, so this
         * never refuses a legitimate driver, and it leaves the engine off for a tampered one.
         */
        tampered: Boolean = false,
        /** How far behind the newest server time the clock may be (policy «decision.clock_tamper_hours»). */
        clockTamperMs: Long = CLOCK_TAMPER_THRESHOLD_MS,
        /**
         * The server's time carried by the monotonic clock ([TrustedClock]), null without an anchor for this boot.
         * With it the paid period ends by the later of the two clocks, so a clock held or set back does not stretch it,
         * and the newest-seen time moves with it alone, so a clock set ahead by mistake and put right refuses nothing.
         */
        trustedNowMs: Long? = null,
    ): Result {
        if (tampered) return Result(false, "app_tampered", newestSeenMs)
        if (!disclosureAccepted) return Result(false, "disclosure_required", newestSeenMs)
        if (!monitoringWanted) return Result(false, "service_paused", newestSeenMs)
        if (updateRequired) return Result(false, "update_required", newestSeenMs)
        if (nowMs <= 0L) return Result(false, "clock_tampered", newestSeenMs)
        // With the server's time the clock is judged by it alone, and the newest-seen time is the server's: a clock set
        // ahead offline and put right no longer refused a paying driver until real time caught up (audit M-7, rule 1.6).
        val behind = if (trustedNowMs != null) trustedNowMs - nowMs else newestSeenMs - nowMs
        if (behind > clockTamperMs) return Result(false, "clock_tampered", trustedNowMs ?: newestSeenMs)
        val newest = trustedNowMs ?: maxOf(newestSeenMs, nowMs)
        val effectiveNow = if (trustedNowMs != null) maxOf(nowMs, trustedNowMs) else nowMs
        if (subscriptionEndsAtMs <= 0L) return Result(false, "subscription_unknown", newest)
        if (effectiveNow > subscriptionEndsAtMs) return Result(false, "subscription_expired", newest)
        return Result(true, null, newest)
    }
}
