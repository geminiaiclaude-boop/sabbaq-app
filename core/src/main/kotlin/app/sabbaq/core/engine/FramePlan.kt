package app.sabbaq.core.engine

/**
 * What the host does with a frame it has read, before deciding (EngineHost.finishBookedRead): wait for a fare or a
 * destination drawn a moment later ([holdMs]), and read a half-read offer again ([reread]). One function for the
 * built-in engine and the remote package, so a fix to these waits is a fix sent with the package.
 */
object FramePlan {
    /** Milliseconds to wait before reading this offer again for its fare or destination; 0 decides now. */
    fun holdMs(ride: ParsedRide?, config: EngineConfig, elapsedMs: Long, priceHolds: Int, waiting: Boolean): Long {
        val policy = config.policy
        if (waiting || !policy.switches.partialReread || priceHolds >= policy.decision.maxHolds) return 0L
        val hasAccept = ride?.acceptNode != null
        val t = policy.timing
        return maxOf(
            PartialFrame.priceHoldMs(hasAccept, ride?.price, config.priceFilterOn, elapsedMs,
                if (ride?.provider == "bolt") t.boltPriceHoldMs else t.priceHoldMs),
            // The destination drawn a moment after the fare (owner, 2026-11-11): wait for it when a rule needs it.
            PartialFrame.destinationHoldMs(hasAccept, ride?.addressAmbiguous == true, config.destinationMatters, elapsedMs,
                policy.decision.destinationHoldMs),
        )
    }

    /** Whether a frame that gave no full offer is read again after the next delay. */
    fun reread(ride: ParsedRide?, missReason: String?, missDetail: String?, rereads: Int, config: EngineConfig, waiting: Boolean): Boolean =
        !waiting && missReason != null && ride?.acceptNode == null && config.policy.switches.partialReread &&
            rereads < config.policy.timing.rereadDelaysMs.size && PartialFrame.worthRereading(missReason, missDetail)
}
