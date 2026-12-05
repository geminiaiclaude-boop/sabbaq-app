package app.sabbaq.core.engine

/**
 * One count per offer for every stage of the driver's funnel: seen, matched, turned down (owner 2026-11-19: «عدم تناسق في
 * الأرقام»). «Seen» used a key with the accept button's position, which moves while the card slides in, so one offer could
 * count twice; «turned down» counted each redraw the flow decided again; the two never agreed (7 days in the field: one
 * driver 406 seen against 416 decided, another 354 against 337).
 *
 * An offer here is its fare, minutes and destination, any of which may still be missing on an early frame: a frame that
 * agrees with a recent offer on every field both have, and shares at least one, is that offer. Each offer is counted seen
 * once, matched once, and turned down once only when it closes without a match (60 s after its last frame, or when pushed
 * out), so seen = matched + turned down + undecided holds for every driver. Undecided offers (held by a cooldown, a tap
 * waiting for its confirmation, monitoring off) are counted as such.
 */
class OfferLedger(private val sameOfferMs: Long = SAME_OFFER_MS, private val capacity: Int = CAPACITY) {
    enum class Decision { NONE, REJECTED, MATCHED }

    /** What one offer's close tells the counters; [rejectReason] and [rejectTelemetry] are the first turn-down's. */
    data class Closed(val decision: Decision, val provider: String, val rejectReason: String?, val rejectTelemetry: String?)

    private class Entry(
        val provider: String, var price: Long?, var minutes: Int?, var destination: String?,
        var lastAtMs: Long, var decision: Decision = Decision.NONE, var rejectReason: String? = null, var rejectTelemetry: String? = null,
    )

    private val lock = Any()
    private val entries = ArrayList<Entry>()

    /** A frame of an offer was read: true when it is a new offer. [closed] receives the offers this frame closed. */
    fun seen(ride: ParsedRide, nowMs: Long, closed: (Closed) -> Unit): Boolean {
        val out = ArrayList<Closed>()
        val fresh = app.sabbaq.core.Platform.locked(lock) { touch(ride, nowMs, out).second }
        out.forEach(closed)
        return fresh
    }

    /**
     * The flow turned the offer down; counted only if it closes without a match. True when the offer is new, so the
     * caller counts it seen as well (a decision never comes before a read in the flow, but the ledger keeps the sum).
     */
    fun rejected(ride: ParsedRide, reason: String, telemetryReason: String, nowMs: Long, closed: (Closed) -> Unit): Boolean {
        val out = ArrayList<Closed>()
        val fresh = app.sabbaq.core.Platform.locked(lock) {
            val (entry, isNew) = touch(ride, nowMs, out)
            if (entry.decision == Decision.NONE) {
                entry.decision = Decision.REJECTED
                entry.rejectReason = reason
                entry.rejectTelemetry = telemetryReason
            }
            isNew
        }
        out.forEach(closed)
        return fresh
    }

    /** A tap went out for the offer: first tells the caller to count it matched once; new tells it to count it seen too. */
    data class Match(val first: Boolean, val new: Boolean)

    fun matched(ride: ParsedRide, nowMs: Long, closed: (Closed) -> Unit): Match {
        val out = ArrayList<Closed>()
        val match = app.sabbaq.core.Platform.locked(lock) {
            val (entry, isNew) = touch(ride, nowMs, out)
            val first = entry.decision != Decision.MATCHED
            entry.decision = Decision.MATCHED
            Match(first, isNew)
        }
        out.forEach(closed)
        return match
    }

    /** Closes the offers whose last frame is older than the same-offer window (a periodic call, a trip, a stop). */
    fun flush(nowMs: Long, all: Boolean = false, closed: (Closed) -> Unit) {
        val out = ArrayList<Closed>()
        app.sabbaq.core.Platform.locked(lock) {
            val it = entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (all || nowMs - e.lastAtMs !in 0..sameOfferMs) { it.remove(); out += close(e) }
            }
        }
        out.forEach(closed)
    }

    /** The open offers, for a test or a diagnosis. */
    fun open(): Int = app.sabbaq.core.Platform.locked(lock) { entries.size }

    private fun touch(ride: ParsedRide, nowMs: Long, out: MutableList<Closed>): Pair<Entry, Boolean> {
        val it = entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (nowMs - e.lastAtMs !in 0..sameOfferMs) { it.remove(); out += close(e) }
        }
        // In thousandths: the dinar has three decimals, and 2.750 and 2.754 are two fares (audit A1-15).
        val price = ride.price?.let { kotlin.math.round(it * 1000).toLong() }
        val destination = ride.destination?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && !ride.addressAmbiguous }
        val match = entries.lastOrNull { e -> same(e, ride.provider, price, ride.minutes, destination, nowMs) }
            ?: entries.lastOrNull { e -> corrected(e, ride.provider, price, ride.minutes, destination) }
        if (match != null) {
            // The newest reading of the card stands (a fare or minutes the reader corrected between frames).
            match.price = price ?: match.price
            match.minutes = ride.minutes ?: match.minutes
            match.destination = match.destination ?: destination
            match.lastAtMs = nowMs
            entries.remove(match); entries.add(match)
            return match to false
        }
        val entry = Entry(ride.provider, price, ride.minutes, destination, nowMs)
        entries.add(entry)
        while (entries.size > capacity) out += close(entries.removeAt(0))
        return entry to true
    }

    private fun same(e: Entry, provider: String, price: Long?, minutes: Int?, destination: String?, nowMs: Long): Boolean {
        if (e.provider != provider) return false
        var shared = 0
        var partial = false
        fun field(a: Any?, b: Any?): Boolean { if (a == null || b == null) { if (a != b) partial = true; return true }; shared++; return a == b }
        if (!field(e.price, price) || !field(e.minutes, minutes) || !field(e.destination, destination)) return false
        // A field one reading has and the other lacks is a card still being drawn: within seconds, the same card; later,
        // another offer with the same minutes, not swallowed by the first (audit N-3).
        if (partial && nowMs - e.lastAtMs !in 0..PARTIAL_MERGE_MS) return false
        return shared > 0
    }

    /**
     * The same card read a little differently between frames (fare 25 → 25.50 as its decimals are drawn, minutes off by
     * one or two as the map settles): one offer when provider and destination agree, the fare's whole riyals agree and the
     * minutes are within [MINUTES_SLACK]. Without a destination on both, only [same] holds, so two offers are not merged.
     */
    private fun corrected(e: Entry, provider: String, price: Long?, minutes: Int?, destination: String?): Boolean {
        if (e.provider != provider || e.destination == null || destination == null || e.destination != destination) return false
        val ep = e.price; val em = e.minutes
        if (ep != null && price != null && ep / 1000 != price / 1000) return false
        if (em != null && minutes != null && kotlin.math.abs(em - minutes) > MINUTES_SLACK) return false
        return true
    }

    private fun close(e: Entry) = Closed(e.decision, e.provider, e.rejectReason, e.rejectTelemetry)

    companion object {
        /** An offer card stays seconds on screen; a frame this long after an offer's last one is another offer. */
        const val SAME_OFFER_MS = 60_000L
        const val CAPACITY = 16
        const val MINUTES_SLACK = 2
        /** How long a card is drawn in stages (the fare and addresses a moment after the minutes): a partial reading's window. */
        const val PARTIAL_MERGE_MS = 10_000L
    }
}
