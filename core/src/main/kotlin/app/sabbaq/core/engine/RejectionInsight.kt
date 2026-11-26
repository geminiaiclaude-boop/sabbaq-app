package app.sabbaq.core.engine

import kotlin.math.abs

/**
 * What a price or time rejection says, so the administration can tell a normal rejection (the
 * offer really was outside the driver's limits) from a reading problem (2026-11-02: 53 of 60
 * offers rejected and no way to see why).
 *
 * The server never receives a fare or a limit: the telemetry reason only carries which side of
 * the limit the value fell, how far in coarse bands, and where the fare was read from. The phone
 * alone keeps the actual values, for the driver's own decision log.
 */
object RejectionInsight {
    /** How far outside the limit, as a percentage band of the limit: 10, 25, 50 or 99 (more). */
    fun gapBand(value: Double, limit: Double): Int {
        if (limit <= 0.0) return 99
        val pct = abs(value - limit) / limit * 100.0
        return when {
            pct <= 10.0 -> 10
            pct <= 25.0 -> 25
            pct <= 50.0 -> 50
            else -> 99
        }
    }

    /** "lo" below the minimum, "hi" above the maximum, with the gap band; null when inside. */
    private fun side(value: Double?, min: Double, max: Double): String? = when {
        value == null -> "none"
        min > 0.0 && value < min -> "lo-" + gapBand(value, min)
        max > 0.0 && value > max -> "hi-" + gapBand(value, max)
        else -> null
    }

    /**
     * The telemetry reason of a rejection: the decision reason, then for a price or time failure
     * "p-<side>-<gap>-<source>" and "t-<side>-<gap>" (e.g. "failed_price.p-lo-25-cur"). No value
     * leaves the phone. Other reasons are returned unchanged.
     */
    fun telemetryReason(reason: String, ride: ParsedRide, config: EngineConfig): String {
        if (!reason.startsWith("failed_")) return reason
        val parts = mutableListOf(reason)
        if ("price" in reason) side(ride.price, config.minPrice, config.maxPrice)?.let { parts += "p-$it-" + ride.priceSource.ifEmpty { "na" } }
        if ("time" in reason) side(ride.minutes?.toDouble(), config.minTime.toDouble(), config.maxTime.toDouble())?.let { parts += "t-$it" }
        // Over the server's 48 characters the base is shortened, never the bands: cutting the end lost the time band
        // («failed_price_time_destination.p-lo-99-near.t-hi-99»).
        val full = parts.joinToString(".")
        if (full.length <= 48) return full
        parts[0] = reason.replace("destination", "dest")
        return parts.joinToString(".").take(48)
    }

    /** The driver's own line in the decision log: the value read and the limit it missed (phone only). */
    fun localNote(reason: String, ride: ParsedRide, config: EngineConfig, ar: Boolean): String? {
        if (!reason.startsWith("failed_")) return null
        val notes = mutableListOf<String>()
        if ("price" in reason) {
            val p = ride.price
            notes += when {
                p == null -> if (ar) "لم تُقرأ الأجرة" else "the fare was not read"
                config.minPrice > 0.0 && p < config.minPrice -> if (ar) "الأجرة ${fmt(p)} أقل من حدّك ${fmt(config.minPrice)}" else "fare ${fmt(p)} below your minimum ${fmt(config.minPrice)}"
                config.maxPrice > 0.0 && p > config.maxPrice -> if (ar) "الأجرة ${fmt(p)} أعلى من حدّك ${fmt(config.maxPrice)}" else "fare ${fmt(p)} above your maximum ${fmt(config.maxPrice)}"
                else -> if (ar) "الأجرة ${fmt(p)}" else "fare ${fmt(p)}"
            }
        }
        if ("time" in reason) {
            val m = ride.minutes
            notes += when {
                m == null -> if (ar) "لم يُقرأ وقت الوصول" else "the pickup time was not read"
                config.minTime > 0 && m < config.minTime -> if (ar) "الوصول $m د أقل من حدّك ${config.minTime}" else "pickup $m min below your minimum ${config.minTime}"
                config.maxTime > 0 && m > config.maxTime -> if (ar) "الوصول $m د أكثر من حدّك ${config.maxTime}" else "pickup $m min above your maximum ${config.maxTime}"
                else -> if (ar) "الوصول $m د" else "pickup $m min"
            }
        }
        return notes.joinToString(if (ar) "، " else ", ").ifEmpty { null }
    }

    private fun fmt(v: Double): String = if (v % 1.0 == 0.0) v.toLong().toString() else app.sabbaq.core.Platform.fixed(v, 2)

    /** One row of the administration's 7-day tally of rejection reasons (server `reject_insight`). */
    data class Tally(val reason: String, val count: Long)

    enum class Verdict { NORMAL, NEAR_LIMIT, READING_SUSPECT, NOT_ENOUGH }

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

/**
 * Which of the driver's conditions are on, as 0/1 flags and no value (DEVICE_INFO "conditions"):
 * the administration sees why offers are rejected without asking the driver (2026-11-03: a
 * driver's offers were all refused by his own «reject when the destination is unknown» switch).
 */
object ConditionFlags {
    fun of(c: EngineConfig): String = listOf(
        "pr" to c.priceFilterOn, "tm" to c.timeFilterOn, "inc" to c.includeOn, "exc" to c.excludeOn,
        "zi" to c.destZonesEnabled, "ze" to c.destExcludeZonesEnabled, "sd" to c.smartDestActive,
        "nd" to c.snipingNoDest, "pay" to (c.paymentFilterMode != PaymentMode.ALL), "or" to (c.logicMode == LogicMode.OR),
        "iu" to c.destIncludeRejectOnUnknown, "eu" to c.destExcludeRejectOnUnknown,
        "zu" to c.destZonesRejectOnUnknown, "zxu" to c.destExcludeZonesRejectOnUnknown, "gzo" to !c.sharedZonesOn,
        // The driver's own smart delay before every tap: a slow tap that is the driver's choice, not the engine's.
        "dl" to (c.smartDelayEnabled && c.smartDelayMaxMs > 0),
    ).joinToString(",") { (k, on) -> "$k=${if (on) 1 else 0}" } + ",x=" + EXTRA.joinToString("") { (_, on) -> if (on(c)) "1" else "0" }

    /**
     * The conditions that reject too, past the 96 characters a flag per key would take (audit 08 UPG-12): the payment
     * and rating «reject when not known», the rating limit and «wait & save» excluded, one digit each in «x», in this
     * order. A reader that knows no «x» ignores it.
     */
    private val EXTRA: List<Pair<String, (EngineConfig) -> Boolean>> = listOf(
        "pu" to { c -> c.paymentRejectOnUnknown && c.paymentFilterMode != PaymentMode.ALL },
        "rt" to { c -> c.ratingFilterEnabled && c.minRating > 0.0 },
        "ru" to { c -> c.ratingRejectOnUnknown && c.ratingFilterEnabled && c.minRating > 0.0 },
        "ws" to { c -> c.waitSaveFilterMode == WaitSaveMode.EXCLUDE },
    )

    /** The «x» digits of [flags] as their keys (pu, rt, ru, ws) that are on. */
    fun extra(flags: Map<String, String>): Set<String> {
        val digits = flags["x"].orEmpty()
        return EXTRA.mapIndexedNotNull { i, (k, _) -> k.takeIf { digits.getOrNull(i) == '1' } }.toSet()
    }
}

