package app.sabbaq.core.engine

/**
 * «ربحية الرحلة» (audit 33-09): the fare per km of the trip, per minute and per hour of the driver's time, after the
 * ride app's commission. Only a card that prints the trip's length can be judged (Bolt's «مدة الرحلة» row; 284 Jeeny
 * offer samples, 2026-11-30, print none), so a missing fare, trip minutes or trip km leaves the check out, never a
 * rejection and never a pass under «أو» (rule 1.5). A limit at 0 is no limit.
 */
object ProfitabilityEngine {
    sealed class Verdict {
        object Skipped : Verdict()
        object Passed : Verdict()
        data class Rejected(val reason: String) : Verdict()
    }

    /**
     * «إنقاذ الرحلات عالية العائد» (audit 33-09, Gemini 279 #269): the trip's net hourly yield reaches
     * [EngineConfig.highYieldRescueHourly], so the fare and time limits step aside for it. Never an exclusion, a zone,
     * the payment or the rating. A missing fare or trip minutes never rescues (and never rejects: rule 1.5).
     */
    fun highYield(ride: ParsedRide, c: EngineConfig): Boolean {
        if (c.highYieldRescueHourly <= 0.0) return false
        val price = ride.price ?: return false
        val tripMin = ride.tripMinutes?.takeIf { it > 0 } ?: return false
        val minutes = if (c.profitCountsPickup) ride.minutes?.let { tripMin + it } ?: tripMin else tripMin
        val net = price * (1.0 - c.profitCommissionPercent.coerceIn(0.0, 50.0) / 100.0)
        return net / minutes * 60.0 >= c.highYieldRescueHourly
    }

    fun evaluate(ride: ParsedRide, c: EngineConfig): Verdict {
        if (!c.profitOn) return Verdict.Skipped
        val price = ride.price ?: return Verdict.Skipped
        val net = price * (1.0 - c.profitCommissionPercent.coerceIn(0.0, 50.0) / 100.0)
        val km = ride.tripKm?.takeIf { it >= 0.2 }
        val tripMin = ride.tripMinutes?.takeIf { it > 0 }
        // The driver's time: the trip alone, or the trip and the way to the rider (when the card gave both).
        val minutes = tripMin?.let { t -> if (c.profitCountsPickup) ride.minutes?.let { t + it } ?: t else t }
        var judged = false
        if (c.minFarePerKm > 0.0 && km != null) {
            judged = true
            if (net / km < c.minFarePerKm) return Verdict.Rejected("failed_profit_km")
        }
        if (minutes != null && minutes > 0) {
            if (c.minFarePerMinute > 0.0) {
                judged = true
                if (net / minutes < c.minFarePerMinute) return Verdict.Rejected("failed_profit_min")
            }
            if (c.minHourlyRate > 0.0) {
                judged = true
                if (net / minutes * 60.0 < c.minHourlyRate) return Verdict.Rejected("failed_profit_hour")
            }
        }
        return if (judged) Verdict.Passed else Verdict.Skipped
    }
}
