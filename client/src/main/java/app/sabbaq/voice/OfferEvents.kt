package app.sabbaq.voice

import java.math.BigDecimal

/**
 * The one entry point for «تم قبول طلب» announcements. The acceptance engine
 * (SabbaqA11yService) calls this only after the matching confirmation screen is observed.
 *
 */
object OfferEvents {
    const val ENGINE_REPORTS_ACCEPTS = true

    /** [provider] names the ride app, so the fare is said in its own currency (FareText). */
    fun accepted(fare: BigDecimal?, pickupKm: BigDecimal?, provider: String? = null, destination: String? = null) {
        // The destination's area (never the address) only when the driver asked for the trip's brief (Gemini 279 #272).
        val where = destination?.takeIf { app.sabbaq.Settings.voicePreferences.tripBrief }?.let(app.sabbaq.core.engine.DestinationMask::of)
        VoiceAnnouncer.announce(VoiceKind.Offer, VoiceLines.offerAccepted(fare, pickupKm, provider, where))
    }
}
