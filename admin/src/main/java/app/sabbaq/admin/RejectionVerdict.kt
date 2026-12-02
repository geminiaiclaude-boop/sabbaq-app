package app.sabbaq.admin

/**
 * The administration's reading of a driver's 7-day rejection tally (server `reject_insight`): the reasons the phone
 * sends carry their side and distance band only (RejectionInsight in the core makes them), and this turns their counts
 * into sentences and a verdict. In the administration app alone (audit 23 A-10: it was in the shared core).
 */
object RejectionVerdict {
    /** One row of the administration's 7-day tally of rejection reasons (server `reject_insight`). */
    data class Tally(val reason: String, val count: Long)

    enum class Verdict { NORMAL, NEAR_LIMIT, READING_SUSPECT, NOT_ENOUGH, PAYMENT_MOST }

    /**
     * The same tallies as plain counts, so the administration reads sentences instead of codes: how many offers
     * were cheaper or dearer than the driver's limits, farther or nearer, not read at all, how many were within
     * 10 % of the limit, and how many fares came from a number without a currency sign.
     */
    data class Summary(
        val fareBelow: Long, val fareAbove: Long, val fareUnread: Long,
        val timeAbove: Long, val timeBelow: Long, val timeUnread: Long,
        val nearLimit: Long, val bareFare: Long,
    ) {
        val total: Long get() = fareBelow + fareAbove + fareUnread + timeAbove + timeBelow + timeUnread
    }

    fun summarize(tallies: List<Tally>): Summary {
        var fb = 0L; var fa = 0L; var fu = 0L; var ta = 0L; var tb = 0L; var tu = 0L; var near = 0L; var bare = 0L
        for (t in tallies) for (part in t.reason.split('.').drop(1)) {
            val bits = part.split('-')
            val price = bits.firstOrNull() == "p"
            if (!price && bits.firstOrNull() != "t") continue
            when (bits.getOrNull(1)) {
                "lo" -> if (price) fb += t.count else tb += t.count
                "hi" -> if (price) fa += t.count else ta += t.count
                "none" -> if (price) fu += t.count else tu += t.count
                else -> continue
            }
            if (bits.getOrNull(2) == "10") near += t.count
            if (price && bits.getOrNull(3) == "bare") bare += t.count
        }
        return Summary(fb, fa, fu, ta, tb, tu, near, bare)
    }

    /**
     * The administration's reading of a driver's rejections: suspect when many fares were taken
     * from a number without a currency sign or not read at all; near the limit when most misses
     * are within 10 %; normal otherwise. Fewer than 5 explained rejections say nothing yet.
     */
    fun verdict(tallies: List<Tally>): Verdict {
        // Most rejections by the payment condition (Gemini 279 #107): 60 % or more of them, 5 at least.
        val payment = tallies.filter { it.reason.startsWith("payment_not_") || it.reason == "payment_unknown_reject" }.sumOf { it.count }
        val every = tallies.sumOf { it.count }
        if (payment >= 5 && payment * 10 >= every * 6) return Verdict.PAYMENT_MOST
        val price = tallies.flatMap { t -> t.reason.split('.').filter { it.startsWith("p-") }.map { it to t.count } }
        val time = tallies.flatMap { t -> t.reason.split('.').filter { it.startsWith("t-") }.map { it to t.count } }
        val all = price + time
        val total = all.sumOf { it.second }
        if (total < 5) return Verdict.NOT_ENOUGH
        val suspect = price.filter { (p, _) -> p.endsWith("-bare") || p.startsWith("p-none") }.sumOf { it.second } +
            time.filter { it.first == "t-none" }.sumOf { it.second }
        if (suspect * 4 >= total) return Verdict.READING_SUSPECT
        val near = all.filter { (p, _) -> p.split('-').getOrNull(2) == "10" }.sumOf { it.second }
        return if (near * 2 >= total) Verdict.NEAR_LIMIT else Verdict.NORMAL
    }
}
