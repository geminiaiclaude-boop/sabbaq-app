package app.sabbaq.core.engine

/**
 * What a ride-app screen is, from what the reader found on it, in one place for the three apps (Gemini 279 #24, audit
 * 08 UPG-13): an offer, an offer not fully drawn, a trip in progress, or no offer. Each piece of evidence adds to the
 * verdict and is named, so a sample, the replay and the self-repair can say why a screen was taken for what it was.
 * The readers decide as before; this explains their result and never changes a decision.
 */
object ScreenClassifier {
    enum class Kind { OFFER, PARTIAL_OFFER, ACTIVE_RIDE, NOT_OFFER }

    /** [confidence] 0..1: how much of an offer's evidence the screen showed (1 for a trip or a named non-offer). */
    data class ScreenVerdict(val kind: Kind, val confidence: Double, val reasons: List<String>)

    /** The reader's misses that say the screen is no offer at all (PartialFrame.notAnOffer and the readers' own). */
    private val NOT_OFFER_MISSES = setOf("not_offer_screen", "chat_screen", "trip_screen", "home_screen", "wallet_screen")

    fun classify(ride: ParsedRide?, miss: String? = null): ScreenVerdict {
        if (ride?.isActiveRide == true) return ScreenVerdict(Kind.ACTIVE_RIDE, 1.0, listOf("active_ride"))
        val reasons = ArrayList<String>()
        var score = 0.0
        if (ride != null) {
            if (ride.acceptNode != null) { score += 0.35; reasons += "accept" + (if (ride.acceptWord >= 0) ":w${ride.acceptWord}" else "") }
            if (ride.price != null) { score += 0.25; reasons += "price:" + ride.priceSource }
            if (ride.minutes != null) { score += 0.2; reasons += "minutes:" + ride.minutesSource }
            if (!ride.destination.isNullOrBlank()) { score += 0.1; reasons += "destination" }
            if (ride.profileId != null) { score += 0.05; reasons += "profile:" + ride.profileId }
            if (ride.fromFastIds) { score += 0.05; reasons += "ids" }
        }
        miss?.let { reasons += "miss:$it" }
        val kind = when {
            ride?.acceptNode != null && (ride.price != null || ride.minutes != null) && miss == null -> Kind.OFFER
            miss != null && miss in NOT_OFFER_MISSES -> Kind.NOT_OFFER
            ride?.acceptNode != null || ride?.price != null || ride?.minutes != null || miss != null -> Kind.PARTIAL_OFFER
            else -> Kind.NOT_OFFER
        }
        val confidence = if (kind == Kind.NOT_OFFER && miss in NOT_OFFER_MISSES) 1.0 else score.coerceIn(0.0, 1.0)
        return ScreenVerdict(kind, confidence, reasons)
    }
}
