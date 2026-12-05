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
        if (reason == "failed_pickup_km") {
            val km = ride.pickupKm ?: return null
            return if (ar) "الراكب يبعد ${fmt(km)} كم وحدّك ${fmt(config.maxPickupKm)} كم" else "the rider is ${fmt(km)} km away, your limit ${fmt(config.maxPickupKm)} km"
        }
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
        // The pickup distance limit and the time bypass's ceiling (audit 32-04).
        "km" to { c -> c.pickupKmOn },
        "bm" to { c -> c.bypassTimeEnabled && c.bypassTimeMaxMinutes > 0 },
        // «أقصى بُعد للوجهة» (2026-12-04).
        "dk" to { c -> c.destDistanceOn },
    )

    /** The «x» digits of [flags] as their keys (pu, rt, ru, ws, km, bm) that are on. */
    fun extra(flags: Map<String, String>): Set<String> {
        val digits = flags["x"].orEmpty()
        return EXTRA.mapIndexedNotNull { i, (k, _) -> k.takeIf { digits.getOrNull(i) == '1' } }.toSet()
    }
}

