package app.sabbaq.core.engine

/**
 * Words that mark a ride-app window as worth reading at all (the accessibility event filter):
 * a currency, a time unit, or an accept/reject label. A policy changes them as "host.offer_signal".
 */
object OfferSignal {
    // The new riyal sign, «ر.س», «دينار», and «دقائق»/«دقيقه»/«يبعد» («دقيق» is not in «دقائق»): an event whose text
    // was only «4 دقائق» or «25.50 ⃁» was not read at all (audit A1-13). More reads, never fewer offers.
    // «min» without a trailing space: «5 min» at the end of an event's text was not read; «د.ا» is the dinar without
    // its hamza (audit 08 UPG-09). A word more only reads more, it decides nothing.
    val WORDS = listOf("jod", "sar", "$", "د.أ", "د.ا", "﷼", "ريال", "mins", "min", "دقيق", "away",
        "accept", "reject", "قبول", "رفض", "عرض", "⃁", "ر.س", "دينار", "دقائق", "دقيقه", "يبعد", "يبعُد",
        // Jeeny 24.1 names its offer sheet and accept button in their descriptions (Gemini 279 #105): an event carrying
        // only those names is the offer appearing.
        "ride_offer_screen_root", "ride_offer_btn_accept")
}
