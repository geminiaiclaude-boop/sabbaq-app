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
    /** What this change waited for so far, sent with its tap (WaitLog). */
    val waits: WaitLog = WaitLog(),
    /** When the read was booked (uptime), for its wait for the reader thread (`qw`); -1 when not booked. */
    val bookedAtUptime: Long = -1L,
) {
    /** The read gave up on the idle budget: the next one runs without it. */
    fun afterAbandon(): ReadFrame = copy(abandons = abandons + 1, waits = waits.read())
    /** A half-read offer is read again after its pause of [delayMs], with the idle budget back. */
    fun afterReread(delayMs: Long = 0L): ReadFrame = copy(abandons = 0, rereads = rereads + 1, waits = waits.reread(delayMs))
    /** A wait of [priceMs] for the fare or [destinationMs] for the destination, whichever was the longer (FramePlan.holdParts). */
    fun afterPriceHold(priceMs: Long = 0L, destinationMs: Long = 0L): ReadFrame =
        copy(abandons = 0, priceHolds = priceHolds + 1, waits = waits.hold(priceMs, destinationMs))
    fun afterZoneHold(ms: Long = 0L): ReadFrame = copy(abandons = 0, zoneHolds = zoneHolds + 1, waits = waits.zone(ms))
}

/**
 * Where an offer's time went between its first screen change and its tap, for the tap's telemetry (owner 2026-11-19:
 * offer to tap took 294 ms at the median and the tap itself 18 ms, with nothing saying what the rest waited for).
 * `ph` the fare's waits, `dh` the destination's, `zh` the place lookup's, `rr` the half-read offer's pauses, `rd` the
 * deciding read, `n` the reads, `sd` the driver's own smart delay; every number in milliseconds, capped at 99 999.
 * The stages before the read (Gemini 279 #25): `el` the event's age when the engine took it, `qw` the booked read's wait
 * for the reader thread, `rm` getting the window's root, `am` the touch's aim check; each only when measured.
 */
data class WaitLog(val priceMs: Long = 0L, val destinationMs: Long = 0L, val zoneMs: Long = 0L, val rereadMs: Long = 0L, val reads: Int = 1,
                   /** When the fare and the destination waited for actually showed, ms after the offer; -1 when never waited for or never shown. */
                   val priceArrivedMs: Long = -1L, val destinationArrivedMs: Long = -1L,
                   /** A pause waited for the fare / the destination, whichever part its time was counted to (audit N-9). */
                   val priceWaited: Boolean = false, val destinationWaited: Boolean = false,
                   val eventLagMs: Long = -1L, val queueWaitMs: Long = -1L, val rootMs: Long = -1L, val aimMs: Long = -1L) {
    /**
     * The decided frame [ride], [elapsedMs] after the offer: a fare or destination this offer waited for and has now is
     * recorded as arrived then (`pa`, `da`), what the server tunes the waits by (0110). One that never showed stays -1.
     */
    fun arrived(ride: ParsedRide?, elapsedMs: Long): WaitLog = copy(
        priceArrivedMs = if ((priceMs > 0 || priceWaited) && priceArrivedMs < 0 && ride?.price != null) elapsedMs.coerceAtLeast(0L) else priceArrivedMs,
        destinationArrivedMs = if ((destinationMs > 0 || destinationWaited) && destinationArrivedMs < 0 && ride != null && !ride.addressAmbiguous && !ride.destination.isNullOrBlank())
            elapsedMs.coerceAtLeast(0L) else destinationArrivedMs)

    fun read(): WaitLog = copy(reads = reads + 1)
    /** The first measure of a stage is kept: a reread's own queue or root is not this offer's first wait. */
    fun eventLag(ms: Long): WaitLog = if (eventLagMs >= 0) this else copy(eventLagMs = ms.coerceAtLeast(0L))
    fun queued(ms: Long): WaitLog = if (queueWaitMs >= 0) this else copy(queueWaitMs = ms.coerceAtLeast(0L))
    fun root(ms: Long): WaitLog = if (rootMs >= 0) this else copy(rootMs = ms.coerceAtLeast(0L))
    fun aimed(ms: Long): WaitLog = if (ms < 0) this else copy(aimMs = ms)
    fun reread(ms: Long): WaitLog = copy(rereadMs = rereadMs + ms.coerceAtLeast(0L), reads = reads + 1)
    fun zone(ms: Long): WaitLog = copy(zoneMs = zoneMs + ms.coerceAtLeast(0L), reads = reads + 1)
    /** The one pause that waited for both is the longer one's; the other part waited nothing more. */
    fun hold(priceMs: Long, destinationMs: Long): WaitLog {
        // The shorter part waited too: its arrival is still measured (`pa`/`da`), its time is not counted twice.
        val waited = copy(priceWaited = priceWaited || priceMs > 0, destinationWaited = destinationWaited || destinationMs > 0)
        return if (priceMs >= destinationMs) waited.copy(priceMs = this.priceMs + priceMs.coerceAtLeast(0L), reads = reads + 1)
        else waited.copy(destinationMs = this.destinationMs + destinationMs, reads = reads + 1)
    }

    /**
     * The telemetry words, within the server's 96 characters with the tap ladder before them. A fare or destination waited
     * for and never shown says so (`pc=1`, `dc=1`; audit 11 UPG-08): the arrivals alone are cut at the wait in force, so
     * the server's tuning saw only what came in time and could only ever shorten the wait.
     */
    fun detail(readMs: Long, smartDelayMs: Long): String =
        "ph=${c(priceMs)},dh=${c(destinationMs)},zh=${c(zoneMs)},rr=${c(rereadMs)},rd=${c(readMs)},n=${reads.coerceIn(0, 99)},sd=${c(smartDelayMs)}" +
            (if (priceArrivedMs >= 0) ",pa=${c(priceArrivedMs)}" else if (priceMs > 0 || priceWaited) ",pc=1" else "") +
            (if (destinationArrivedMs >= 0) ",da=${c(destinationArrivedMs)}" else if (destinationMs > 0 || destinationWaited) ",dc=1" else "") +
            (if (eventLagMs >= 0) ",el=${c(eventLagMs)}" else "") + (if (queueWaitMs >= 0) ",qw=${c(queueWaitMs)}" else "") +
            (if (rootMs >= 0) ",rm=${c(rootMs)}" else "") + (if (aimMs >= 0) ",am=${c(aimMs)}" else "")

    private fun c(ms: Long) = ms.coerceIn(0L, 99_999L)

    companion object {
        /**
         * From the ride app's event to the tap sent (audit 31-04 «e2e_ms»): the event's lag before the frame plus the frame
         * to the tap. The tap's latency starts at the frame, so a slow event delivery never showed in it. First of the
         * waits, so the 96 characters keep it; nothing when the frame came from no event (a re-read, a timer).
         */
        fun endToEnd(eventLagMs: Long, sinceFrameMs: Long): String =
            if (eventLagMs < 0 || sinceFrameMs < 0) "" else "e2e=${(eventLagMs + sinceFrameMs).coerceIn(0L, 99_999L)},"

        /** The tap ladder's words ("a=…,r=…,ck=…") and then the waits, or the waits alone. */
        fun join(ladder: String?, waits: String): String = fit(if (ladder.isNullOrEmpty()) waits else "$ladder,$waits")

        /** The server keeps 96 characters of a detail: whole words are dropped from the end, never cut in half. */
        const val MAX_DETAIL = 96
        fun fit(detail: String): String {
            if (detail.length <= MAX_DETAIL) return detail
            val cut = detail.lastIndexOf(',', MAX_DETAIL)
            return if (cut > 0) detail.substring(0, cut) else detail.take(MAX_DETAIL)
        }
    }
}
