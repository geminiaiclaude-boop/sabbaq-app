package app.sabbaq.core.engine

/**
 * Words that mark a ride-app window as worth reading at all (the accessibility event filter):
 * a currency, a time unit, or an accept/reject label. A policy changes them as "host.offer_signal".
 */
object OfferSignal {
    val WORDS = listOf("jod", "sar", "$", "د.أ", "﷼", "ريال", "mins", "min ", "دقيق", "away",
        "accept", "reject", "قبول", "رفض", "عرض")
}
