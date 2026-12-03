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

    /** What follows the decided tap once its ladder answered. */
    enum class AfterTap { RETRY, RETRY_NOW, WAIT, RELEASE }

    /**
     * A tap that was sent is followed by its retries. One that reached nothing ("not_dispatched:<why>") is no tap
     * waiting for a confirmation. While the button it read may only have moved (the card was rebuilt, its bounds were
     * empty, the system refused the touch) the window is read again at once and the same offer is tapped there
     * ([AfterTap.RETRY_NOW]); otherwise the tap is given up ([AfterTap.RELEASE]), so that it is never reported as an
     * offer that vanished after a tap, never confirmed late by a trip the driver took by hand, and the offer can be
     * decided again. A click the ride app still holds ([clickHeld]) may yet land: that tap waits like a sent one.
     */
    fun afterTap(method: String, tapped: PendingRide, hadNode: Boolean, clickHeld: Boolean, retries: Boolean): AfterTap = when {
        !method.startsWith(NOT_DISPATCHED) -> AfterTap.RETRY
        retries && hadNode && method in MOVED && (tapped.price != null || tapped.minutes != null) -> AfterTap.RETRY_NOW
        clickHeld -> AfterTap.WAIT
        else -> AfterTap.RELEASE
    }

    /** The prefix of every ladder outcome that sent no tap (TapLadder). */
    const val NOT_DISPATCHED = "not_dispatched"
    // A card sliding in shows its button off the screen a moment (TapLadder.OFF_SCREEN): it is read and tapped again at
    // once, as a moved button is, not given up for the same-ride cool-down (audit H-2, 2026-11-24).
    // A touch the aim found off the button (TouchAim, Gemini 279 #111) too: the same offer is read again and tapped where it is.
    private val MOVED = setOf(TapLadder.STALE, TapLadder.OFF_SCREEN, "not_dispatched:empty_bounds", "not_dispatched:gesture_refused",
        "not_dispatched:off_target")

    /** What the decided tap does once the smart delay passed: the offer read again, the one read before, or nothing. */
    enum class AfterDelay { TAP_READ_AGAIN, TAP_AS_READ, LEAVE }

    /**
     * After the smart delay the card read before may have moved or become another offer: tap the button read again
     * ([read]) only when it is the same offer. A tap without a button ([hadNode] false) or an offer with no fare and no
     * minutes cannot be compared, and is tapped as it was read.
     */
    fun afterDelay(tapped: PendingRide, current: PendingRide?, read: ParsedRide?, hadNode: Boolean): AfterDelay = when {
        // The tap is no longer the one waiting (confirmed, given up, or another offer taken meanwhile): nothing is sent
        // (audit A1-06: a tap without a button went out after it had been replaced).
        current !== tapped -> AfterDelay.LEAVE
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
