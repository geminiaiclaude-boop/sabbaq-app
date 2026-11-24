package app.sabbaq.core.engine

/**
 * A half-read offer frame: the ride app draws an offer in steps, so a read can land between them
 * (the field data of 2026-11-02 had misses with 5 nodes read, and a fare that was on the very same
 * screen a moment later). Such a frame is read again shortly, a fixed small number of times; a
 * screen that only shows a balance or a map is never re-read.
 */
object PartialFrame {
    /** Waits for a destination's place, at most [ZONE_HOLDS] × [ZONE_HOLD_MS]. */
    const val ZONE_HOLD_MS = 250L
    const val ZONE_HOLDS = 3

    /**
     * The destination was read but its place on the map was still being looked up when the offer was decided, so the
     * driver's «reject when unknown» turned it down (283 offers in 14 days, 2026-11-13): Sabbaq's own lookup was late,
     * not the driver's condition. The decision waits for the place instead; after the last wait it decides as before.
     */
    fun zoneHoldMs(rejectReason: String?, holds: Int, holdMs: Long = ZONE_HOLD_MS, maxHolds: Int = ZONE_HOLDS): Long =
        if (holds < maxHolds && rejectReason in ZONE_UNKNOWN) holdMs else 0L

    private val ZONE_UNKNOWN = setOf("dest_exclude_zone_unknown_reject", "dest_zone_unknown_reject")

    /** Delays of the extra reads after a half-read frame, in order: the policy's built-in value, one source (FramePlan uses the policy's). */
    val REREAD_DELAYS_MS: LongArray get() = EnginePolicy.Timing().rereadDelaysMs.toLongArray()

    /**
     * Whether a card that shows its accept button and fare but no minutes number («يبعُد دقائق») has waited long enough
     * to be decided with unknown minutes. Counting re-reads of one frame was not enough: Jeeny's map redraws all the
     * time, every redraw starts a new frame at zero re-reads, and such a card stayed a miss until it went (Jeeny 24.1.0,
     * 2026-11-17: no offer of 744 in 72 hours took the unknown-minutes path, 38 cards missed in a day by one driver).
     * Settled once the frame used every re-read, or once the card has shown no minutes for [waitMs] (the re-reads' sum).
     */
    fun minutesSettled(rereads: Int, maxRereads: Int, missingSinceMs: Long, nowMs: Long, waitMs: Long): Boolean =
        rereads >= maxRereads || (missingSinceMs > 0L && nowMs - missingSinceMs >= waitMs)

    /** When a card with its accept and fare first showed no minutes: kept while it still does, cleared otherwise. */
    fun minutesMissingSince(previousMs: Long, missReason: String?, missDetail: String?, nowMs: Long): Long {
        val seen = flags(missDetail)
        // A strong accept word only (the unknown-minutes read needs one too): a screen with a weak word («عرض») left the
        // clock running, and the real card after it was taken at once with unknown minutes (audit A1-17).
        val stillMissing = missReason == "no_minutes" && seen["a"] == 1 && seen["as"] == 1 && seen["t"] != 1
        return when {
            !stillMissing -> 0L
            previousMs > 0L -> previousMs
            else -> nowMs
        }
    }

    /** How long an offer with no fare yet is held when the driver has a fare condition: fares can draw after the button. */
    const val PRICE_HOLD_MS = 120L
    const val BOLT_PRICE_HOLD_MS = 150L

    /**
     * The wait left before deciding on an offer whose fare was not read, 0 to decide now. Only a driver's
     * fare condition can be broken by a late fare; after the hold the missing fare rejects nothing.
     */
    fun priceHoldMs(hasAccept: Boolean, price: Double?, priceFilterOn: Boolean, elapsedMs: Long, holdMs: Long = PRICE_HOLD_MS): Long {
        if (!hasAccept || price != null || !priceFilterOn) return 0L
        return (holdMs - elapsedMs.coerceAtLeast(0L)).coerceAtLeast(0L)
    }

    /** How long a card may take to draw its addresses after its fare, time and accept control. */
    const val DESTINATION_HOLD_MS = 250L

    /**
     * The wait left before deciding on an offer read without its destination, 0 to decide now (owner, 2026-11-11). Jeeny
     * draws the two addresses a moment after the fare and the accept button: deciding on that first frame rejected the
     * offer as «destination unknown» for a driver who rejects unknown destinations (263 times in 14 days in the field),
     * and could tap one heading into an avoided zone for one who does not. Only when a rule needs the destination; a card
     * that never shows one is decided after the hold as before.
     */
    fun destinationHoldMs(hasAccept: Boolean, destinationMissing: Boolean, destinationMatters: Boolean, elapsedMs: Long,
                          holdMs: Long = DESTINATION_HOLD_MS): Long {
        if (!hasAccept || !destinationMissing || !destinationMatters) return 0L
        return (holdMs - elapsedMs.coerceAtLeast(0L)).coerceAtLeast(0L)
    }

    /**
     * True when the miss is an offer that was seen in part: the accept control with a missing
     * fare or time, or fare and time without the accept control. Never on a trip screen.
     */
    fun worthRereading(reason: String, detail: String?): Boolean {
        val seen = flags(detail)
        if (seen["t"] == 1) return false
        return when (reason) {
            // Bolt's and Petra's «no_data»: their accept control drawn before the fare and the minutes.
            "no_minutes", "no_price", "no_data" -> seen["a"] == 1
            "no_accept" -> seen["p"] == 1 && seen["m"] == 1
            else -> false
        }
    }

    /**
     * True when the final read shows no sign of an offer: only a weak accept word («تأكيد» in a trip's
     * confirm dialog, field data of 2026-11-06), or only a fare (the wallet or earnings page). Such a
     * screen is no missed offer, no learning sample, and does not end a trip.
     */
    fun notAnOffer(reason: String, detail: String?, weakAcceptNotOffer: Boolean = true): Boolean {
        val seen = flags(detail)
        if (!weakAcceptNotOffer && reason == "no_minutes") return seen["p"] == 0 && seen["m"] == 0 && seen["a"] == 1 && seen["as"] != 1
        return when (reason) {
            // Every ride app's offer button carries an explicit accept word; a weak one («confirm», «عرض») beside a
            // balance or a fare is Jeeny's home, earnings or trip-history page (field data 2026-11-13: 12 of 12).
            "no_minutes" -> seen["m"] == 0 && seen["a"] == 1 && seen["as"] != 1
            "no_accept" -> seen["p"] == 1 && seen["m"] == 0
            else -> false
        }
    }

    /** The `p=,m=,a=` detail a reader gives with its miss (what it saw: the fare, the minutes, the accept control). */
    fun seen(price: Boolean, minutes: Boolean, accept: Boolean): String =
        "p=${if (price) 1 else 0},m=${if (minutes) 1 else 0},a=${if (accept) 1 else 0}"

    /** The reader's `p=1,m=0,a=1,…` detail as numbers; anything else is ignored. */
    fun flags(detail: String?): Map<String, Int> = detail.orEmpty().split(',').mapNotNull { part ->
        val k = part.substringBefore('=', "")
        val v = part.substringAfter('=', "").toIntOrNull()
        if (k.isEmpty() || v == null) null else k to v
    }.toMap()
}

/**
 * A start that failed only because something on the phone was missing (2026-11-11: a new driver tapped start three
 * times before turning Accessibility on, finished the setup later, and Sabbaq never ran: 32 685 offers, none taken).
 * The driver's wish to run is kept for [TTL_MS] and Sabbaq starts by itself once the phone is ready; any stop the
 * driver chose, or the account leaving, forgets it.
 */
object PendingStart {
    const val TTL_MS = 48L * 3_600_000

    /** A failed start keeps the wish; an automatic retry that fails again keeps the first one's time. */
    fun remembers(cause: String): Boolean =
        cause.startsWith("bubble_fail.") || cause.startsWith("tile_fail.") || cause == "start_failed" || cause.startsWith("auto_fail.")

    fun forgets(cause: String): Boolean =
        cause in setOf("driver_stop", "bubble_stop", "tile_stop", "notification_stop", "signed_out", "session_refused")

    fun due(pendingAtMs: Long, nowMs: Long, wanted: Boolean): Boolean =
        !wanted && pendingAtMs > 0 && nowMs >= pendingAtMs && nowMs - pendingAtMs <= TTL_MS
}

/**
 * When an offer seen while monitoring is off may remind the driver (PausedOfferReminder): the first time after a stop
 * once 30 minutes passed since the last reminder, then again every hour while offers keep coming. One reminder per
 * stop was not enough: a driver stayed stopped a whole day of offers after it (2026-11-12, 25 661 offers blocked).
 */
object PausedReminderPolicy {
    const val GAP_MS = 30L * 60_000
    const val REPEAT_GAP_MS = 60L * 60_000

    fun due(shownSinceStop: Boolean, lastAtMs: Long, nowMs: Long, subscriptionEndsAtMs: Long, wallNowMs: Long, disclosureAccepted: Boolean): Boolean =
        disclosureAccepted && subscriptionEndsAtMs > wallNowMs &&
            (lastAtMs == 0L || nowMs - lastAtMs >= if (shownSinceStop) REPEAT_GAP_MS else GAP_MS)
}

/**
 * Offers the driver accepted by hand that Sabbaq did not take. When the ride app moves to a trip
 * screen with no Sabbaq tap and no condition rejection just before it, the driver accepted an
 * offer themselves: if a half-read offer was the last thing seen, the reader missed it (its
 * screen is the strongest learning sample there is); if nothing was seen at all, the offer never
 * reached the reader. A trip already under way when monitoring starts is never counted.
 */
class MissedOfferWatch(private val windowMs: Long = WINDOW_MS) {
    data class Missed(val reason: String, val detail: String?)

    /** Null until a screen that is not a trip was seen, so a trip in progress at the start is ignored. */
    private var onTrip: Boolean? = null
    private var lastTapAt = NEVER
    private var lastRejectAt = NEVER
    private var lastOfferAt = NEVER
    private var lastMissAt = NEVER
    private var lastMissReason: String? = null
    private var lastMissDetail: String? = null
    private var lastTripAt = NEVER
    private var lastFailedAt = NEVER

    @app.sabbaq.core.Synced fun offerSeen(now: Long) { onTrip = false; lastOfferAt = now }
    @app.sabbaq.core.Synced fun tapped(now: Long) { lastTapAt = now }
    @app.sabbaq.core.Synced fun rejected(now: Long) { lastRejectAt = now }

    /** A read found no ride-app window to read (`root_unavailable`, `other_app`): an offer shown then was not read. */
    @app.sabbaq.core.Synced fun failed(now: Long) { lastFailedAt = now }

    /** A screen of the ride app that is not a trip: [reason] is the reader's miss, an offer one or not. */
    @app.sabbaq.core.Synced fun screen(now: Long, reason: String, detail: String?) {
        onTrip = false
        if (reason !in NOT_OFFERS) {
            lastMissAt = now
            lastMissReason = reason
            lastMissDetail = detail
        }
    }

    /** The reader saw a trip in progress; returns the missed offer when this trip began without Sabbaq. */
    @app.sabbaq.core.Synced fun tripScreen(now: Long): Missed? {
        val before = onTrip
        val previousTrip = lastTripAt
        onTrip = true
        lastTripAt = now
        if (before != false) return null
        fun recent(at: Long) = at != NEVER && now - at in 0..windowMs
        if (recent(lastTapAt)) return null
        val missRecent = recent(lastMissAt)
        if (recent(lastRejectAt) && (!missRecent || lastRejectAt >= lastMissAt)) return null
        if (missRecent) return Missed("manual_accept:" + lastMissReason, lastMissDetail)
        if (recent(lastOfferAt)) return null
        // Back on a trip Sabbaq saw minutes ago, with no offer since: the driver looked at another screen mid-trip
        // (field data 2026-11-13..16: a trip screen 2 minutes before every one of these «unseen» accepts).
        if (previousTrip != NEVER && now - previousTrip in 0..TRIP_GAP_MS) return null
        // The ride app showed something no read could reach (the lock screen's offer, another app on top): its offer.
        if (recent(lastFailedAt)) return Missed("manual_accept:no_window", null)
        return Missed("manual_accept:unseen", null)
    }

    companion object {
        const val WINDOW_MS = 90_000L
        /** A trip seen again this soon, with no offer between, is the same trip. */
        const val TRIP_GAP_MS = 180_000L
        private const val NEVER = Long.MIN_VALUE
        /** Reader results that are not an offer at all. */
        val NOT_OFFERS = setOf("not_offer_screen", "online_screen", "trip_screen")
    }
}
