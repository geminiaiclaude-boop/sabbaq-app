package app.sabbaq.core.engine

/**
 * What the host does with a booked read that came back (`finishBookedRead`, §7).
 *
 * A read ends in one of three ways. A newer booking replaced it: its flag was raised before it began, or while it had
 * seen nothing offer-like, and the newer read answers for the screen. It gave up by itself: the idle budget passed
 * with nothing offer-like, so it is booked once more, without that budget. Or it read the window to the end: it is
 * decided, even when a newer booking arrived meanwhile, because what it read is real and the newer read only follows.
 *
 * Booking a replaced read again made two overlapping reads end each other in turn (each booking raises the other's
 * flag) until one happened to finish first, and a read that had finished was thrown away when the flag came late.
 */
object BookedRead {
    enum class Next { DECIDE, BOOK_AGAIN, DROP }

    /**
     * [began]: the window was read at all; [replaced]: a newer booking raised this read's flag; [gaveUp]: the reader
     * stopped before anything offer-like ([ParsedRide.aborted]).
     */
    fun next(began: Boolean, replaced: Boolean, gaveUp: Boolean): Next = when {
        !began -> Next.DROP
        gaveUp && replaced -> Next.DROP
        gaveUp -> Next.BOOK_AGAIN
        else -> Next.DECIDE
    }
}

/**
 * One screen change on its way through the booked reads: when it was seen and how often it was already read again.
 * Every further read of the same change keeps the counts of the others, so each wait stays within its own limit: a
 * read booked again used to start the price and place waits from zero.
 *
 * [abandons]: reads that gave up on the idle budget; [rereads]: extra reads of a half-read offer (PartialFrame);
 * [priceHolds] and [zoneHolds]: waits for a fare or destination not drawn yet, and for a place still looked up.
 */
data class ReadFrame(
    val detectedAtMs: Long,
    val abandons: Int = 0,
    val rereads: Int = 0,
    val priceHolds: Int = 0,
    val zoneHolds: Int = 0,
) {
    /** The read gave up on the idle budget: the next one runs without it. */
    fun afterAbandon(): ReadFrame = copy(abandons = abandons + 1)
    /** A half-read offer is read again after its pause, with the idle budget back. */
    fun afterReread(): ReadFrame = copy(abandons = 0, rereads = rereads + 1)
    fun afterPriceHold(): ReadFrame = copy(abandons = 0, priceHolds = priceHolds + 1)
    fun afterZoneHold(): ReadFrame = copy(abandons = 0, zoneHolds = zoneHolds + 1)
}
