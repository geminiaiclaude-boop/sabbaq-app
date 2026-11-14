package app.sabbaq.core.engine

/**
 * Tapping again while the offer stays on screen. A tap that lands while the card draws can be dropped,
 * and an accessibility click can answer true without reaching the view's touch listener. Each retry
 * reads the window first and taps only the offer that was decided, so it can never accept a new offer
 * nor touch what follows an accepted one.
 */
object PostClickRetry {
    /**
     * Milliseconds after the first tap: every gap up to the window. Bolt's button can answer a click and do
     * nothing for longer, so its window is longer. Both come from the engine policy.
     */
    fun delays(provider: String, timing: EnginePolicy.Timing = EnginePolicy.DEFAULT.timing): LongArray {
        val window = if (provider == "bolt") timing.boltClickRetryWindowMs else timing.clickRetryWindowMs
        val gap = timing.clickRetryGapMs.coerceAtLeast(1L)
        return LongArray((window / gap).toInt().coerceIn(0, MAX_RETRIES)) { (it + 1) * gap }
    }

    const val MAX_RETRIES = 12

    /** The first retry is a real touch: it is what an ignored accessibility click needs. */
    fun usesGesture(attempt: Int): Boolean = attempt % 2 == 0

    /** What the decided tap does once the smart delay passed: the offer read again, the one read before, or nothing. */
    enum class AfterDelay { TAP_READ_AGAIN, TAP_AS_READ, LEAVE }

    /**
     * After the smart delay the card read before may have moved or become another offer: tap the button read again
     * ([read]) only when it is the same offer. A tap without a button ([hadNode] false) or an offer with no fare and no
     * minutes cannot be compared, and is tapped as it was read.
     */
    fun afterDelay(tapped: PendingRide, current: PendingRide?, read: ParsedRide?, hadNode: Boolean): AfterDelay = when {
        !hadNode || (tapped.price == null && tapped.minutes == null) -> AfterDelay.TAP_AS_READ
        sameOffer(tapped, current, read) -> AfterDelay.TAP_READ_AGAIN
        else -> AfterDelay.LEAVE
    }

    fun sameOffer(tapped: PendingRide, current: PendingRide?, read: ParsedRide?): Boolean {
        if (current !== tapped || read?.acceptNode == null || read.isActiveRide) return false
        // A blind turbo tap read nothing, and two offers with no data cannot be told apart.
        if (tapped.price == null && tapped.minutes == null) return false
        if (read.price != tapped.price || read.minutes != tapped.minutes) return false
        return tapped.destination == null || read.destination == null || read.destination == tapped.destination
    }
}
