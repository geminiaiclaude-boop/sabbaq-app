package app.sabbaq.core.engine

/**
 * Why a sent tap was not confirmed, read from the screen the moment the wait ends (audit 31-11, Gemini 279 #247). The
 * driver can act on each apart: a tap Android refused, an offer the ride app says went (taken or expired), another app
 * or screen over the ride app, an offer card whose accept button stayed (the tap did nothing), a card with no accept
 * button left, and a card gone with no word (most likely another driver was faster).
 */
object UnconfirmedCause {
    const val GESTURE_REFUSED = "gesture_refused"
    const val OFFER_STALE = OfferExpiryDetector.CAUSE
    const val WINDOW_CHANGED = "window_changed"
    const val CLICK_NO_OP = "click_no_op"
    const val BUTTON_MISSING = "button_missing"
    const val OFFER_DISAPPEARED = "offer_disappeared"

    /**
     * [stillVisible]: the offer was still on screen when the wait ended (a timeout), else it went. [root] the window on
     * screen now and [rideAppFront] whether it is the ride app's.
     */
    fun of(stillVisible: Boolean, gestureRefused: Boolean, root: UiNode?, rideAppFront: Boolean, policy: EnginePolicy): String = when {
        gestureRefused -> GESTURE_REFUSED
        OfferExpiryDetector.found(root) -> OFFER_STALE
        !rideAppFront -> WINDOW_CHANGED
        !stillVisible -> OFFER_DISAPPEARED
        root != null && TouchAim.acceptShown(root, policy) -> CLICK_NO_OP
        else -> BUTTON_MISSING
    }
}

/**
 * The destination as the phone's decision log keeps it (Gemini 279 #247): the area it names, never the exact address.
 * The last two parts of a comma list (district, city) when it has three or more, numbers of three digits or more and
 * Plus Codes taken out, 48 characters at most; null when nothing is left.
 */
object DestinationMask {
    private val LONG_NUMBER = Regex("[0-9\u0660-\u0669\u06F0-\u06F9]{3,}")
    private val PLUS_CODE = Regex("\\S*\\+\\S*")

    fun of(destination: String?): String? {
        val parts = destination.orEmpty().split(',', '\u060C').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val kept = if (parts.size >= 3) parts.takeLast(2) else parts
        val text = kept.joinToString("، ") { PLUS_CODE.replace(LONG_NUMBER.replace(it, ""), "") }
            .replace(Regex("\\s+"), " ").trim().trim('،', ',', '-').trim()
        return text.take(48).ifBlank { null }
    }
}
