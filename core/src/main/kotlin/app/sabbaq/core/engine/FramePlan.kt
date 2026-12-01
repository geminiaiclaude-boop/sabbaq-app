package app.sabbaq.core.engine

/**
 * What the host does with a frame it has read, before deciding (EngineHost.finishBookedRead): wait for a fare or a
 * destination drawn a moment later ([holdMs]), and read a half-read offer again ([reread]). One function for the
 * built-in engine and the remote package, so a fix to these waits is a fix sent with the package.
 */
object FramePlan {
    /** Milliseconds to wait before reading this offer again for its fare or destination; 0 decides now. */
    fun holdMs(ride: ParsedRide?, config: EngineConfig, elapsedMs: Long, priceHolds: Int, waiting: Boolean): Long =
        holdParts(ride, config, elapsedMs, priceHolds, waiting).let { (price, destination) -> maxOf(price, destination) }

    /**
     * Whether the decision needs the fare: a fare condition, or the time bypass (a far offer taken for its fare; audit
     * A1-16). The one rule for every path that waits for a fare (audit 09 P1-5: the part read left it out).
     */
    fun fareMatters(config: EngineConfig): Boolean = config.priceFilterOn ||
        (config.timeFilterOn && config.bypassTimeEnabled && config.bypassTimePrice > 0.0)

    /** The fare's wait and the destination's wait of [holdMs], apart for the tap's telemetry (WaitLog). */
    fun holdParts(ride: ParsedRide?, config: EngineConfig, elapsedMs: Long, priceHolds: Int, waiting: Boolean): Pair<Long, Long> {
        val policy = config.policy
        if (waiting || !policy.switches.partialReread || priceHolds >= policy.decision.maxHolds) return 0L to 0L
        val hasAccept = ride?.acceptNode != null
        val t = policy.timing
        val price = PartialFrame.priceHoldMs(hasAccept, ride?.price, fareMatters(config), elapsedMs,
            if (ride?.provider == "bolt") t.boltPriceHoldMs else t.priceHoldMs)
        // The destination drawn a moment after the fare (owner, 2026-11-11): wait for it when a rule needs it.
        // A card that says it has no destination draws none later: no wait (audit 32-04).
        val destination = if (ride?.explicitNoDestination == true) 0L
            else PartialFrame.destinationHoldMs(hasAccept, ride?.addressAmbiguous == true, config.destinationMatters, elapsedMs,
                policy.decision.destinationHoldMs)
        if (ride == null || !policy.decision.skipNeedlessHolds) return price to destination
        val isBolt = ride.provider == "bolt"
        return (if (price > 0L && !NeedlessHold.priceCanChange(ride, config, isBolt)) 0L else price) to
            (if (destination > 0L && !NeedlessHold.destinationCanChange(ride, config, isBolt)) 0L else destination)
    }

    /** Whether a frame that gave no full offer is read again after the next delay. */
    fun reread(ride: ParsedRide?, missReason: String?, missDetail: String?, rereads: Int, config: EngineConfig, waiting: Boolean): Boolean =
        !waiting && missReason != null && ride?.acceptNode == null && config.policy.switches.partialReread &&
            rereads < config.policy.timing.rereadDelaysMs.size && PartialFrame.worthRereading(missReason, missDetail)
}

/**
 * A wait that cannot change the decision is not waited (owner 2026-11-19: «زيادة سرعة القبول بدون تأثير على الجودة»;
 * offer to tap 294 ms at the median, the tap itself 18 ms). The fare and destination waits stand for a driver whose rule
 * needs the value; whether the value still matters for this offer is asked of the decision itself, so the decision taken
 * after skipping is the one the wait would have reached. Off by the policy (`skip_needless_holds`, schema 12).
 */
object NeedlessHold {
    /**
     * Whether some fare could turn this offer's decision: the conditions are taken with fares below, inside and above
     * the driver's range and at the time bypass's price. One answer for all of them, and the fare is not waited for.
     */
    fun priceCanChange(ride: ParsedRide, config: EngineConfig, isBolt: Boolean): Boolean {
        // The remote package decided the offer with its own engine: the phone does not second-guess its waits.
        if (ride.decided != null) return true
        val min = config.minPrice
        val max = config.maxPrice
        val probes = buildList {
            add(0.01); add(1_000_000.0)
            if (min > 0.0) { add(min / 2); add(min) }
            if (max > 0.0) { add(max); add(max * 2) }
            if (min > 0.0 && max > 0.0) add((min + max) / 2)
            if (min > 0.0 && max <= 0.0) add(min * 2)
            if (max > 0.0 && min <= 0.0) add(max / 2)
            if (config.bypassTimePrice > 0.0) { add(config.bypassTimePrice); add(config.bypassTimePrice * 2) }
        }
        val answers = probes.map { p ->
            runCatching { DecisionEngine.conditions(ride.copy(price = p), config, isBolt).accept }.getOrNull() ?: return true
        }
        return answers.distinct().size > 1
    }

    /**
     * Whether the destination could turn this offer's decision. The zone stage only ever rejects, so an offer the
     * conditions turned down stays down unless a destination could lift it: the conditions are taken again with the
     * destination the driver's rules like best (one of their wanted words, none of the avoided ones). An offer the
     * conditions take, or one that destination lifts, waits as before; under «or» every offer waits as before.
     */
    fun destinationCanChange(ride: ParsedRide, config: EngineConfig, isBolt: Boolean): Boolean {
        if (ride.decided != null || config.logicMode != LogicMode.AND) return true
        val now = runCatching { DecisionEngine.conditions(ride, config, isBolt) }.getOrNull() ?: return true
        if (now.accept) return true
        // Only an include rule in force has wanted words; in exclude mode the old include words are no destination (A1-16).
        // Every wanted word is tried, not the first alone (Gemini 279 #14: a first word the exclude list also names says
        // nothing of the others); none in force, the destination no word or zone can be part of.
        val candidates = if (config.includeActive) DecisionEngine.keywords(config.destKeywords).take(MAX_TRIED) else emptyList()
        return (candidates.ifEmpty { listOf(BEST_PLACE) }).any { best ->
            val read = ride.copy(addressAmbiguous = false, destination = best, addresses = listOfNotNull(ride.pickup, best))
            runCatching { DecisionEngine.conditions(read, config, isBolt).accept }.getOrNull() ?: true
        }
    }

    /** A destination no avoided word or zone name can be part of. */
    private const val BEST_PLACE = "\u2063"

    /** The wanted words tried at most: each is a decision of a few microseconds. */
    private const val MAX_TRIED = 20
}
