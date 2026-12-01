package app.sabbaq.core

/**
 * What Sabbaq did for the driver, said before and when the subscription ends (audit 33-18): the last 7 days, or the
 * last 30 when the week is empty. Null (no card) when there is nothing real to say: no accept and fewer than three
 * offers turned down for the driver's conditions; a card of zeros would say nothing true.
 */
data class RenewalValueSummary(val days: Int, val accepted: Long, val fares: Double, val turnedDown: Long, val locked: Long) {
    companion object {
        fun of(byDayNewestFirst: List<OfferStatsDay>): RenewalValueSummary? {
            fun sum(n: Int): RenewalValueSummary {
                val d = byDayNewestFirst.take(n)
                return RenewalValueSummary(n, d.sumOf { it.acceptedOffers }, d.sumOf { it.acceptedFare }, d.sumOf { it.rejectedOffers }, d.sumOf { it.lockedAccepts })
            }
            val week = sum(7)
            val pick = if (week.accepted > 0 || week.turnedDown >= 3) week else sum(30)
            return pick.takeIf { it.accepted > 0 || it.turnedDown >= 3 }
        }
    }
}
