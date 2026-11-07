package app.sabbaq.core.engine

/**
 * Tapping again while the offer stays on screen. A tap that lands while the card draws can be dropped,
 * and an accessibility click can answer true without reaching the view's touch listener. Each retry
 * reads the window first and taps only the offer that was decided, so it can never accept a new offer
 * nor touch what follows an accepted one.
 */
object PostClickRetry {
    /** Milliseconds after the first tap. */
    val DELAYS_MS = longArrayOf(60L, 130L, 220L)

    /** Bolt's button can answer a click and do nothing for longer: up to ten tries, 65 ms apart. */
    private val BOLT_DELAYS_MS = LongArray(9) { (it + 1) * 65L }

    fun delays(provider: String): LongArray = if (provider == "bolt") BOLT_DELAYS_MS else DELAYS_MS

    /** The first retry is a real touch: it is what an ignored accessibility click needs. */
    fun usesGesture(attempt: Int): Boolean = attempt % 2 == 0

    fun sameOffer(tapped: PendingRide, current: PendingRide?, read: ParsedRide?): Boolean {
        if (current !== tapped || read?.acceptNode == null || read.isActiveRide) return false
        // A blind turbo tap read nothing, and two offers with no data cannot be told apart.
        if (tapped.price == null && tapped.minutes == null) return false
        if (read.price != tapped.price || read.minutes != tapped.minutes) return false
        return tapped.destination == null || read.destination == null || read.destination == tapped.destination
    }
}
