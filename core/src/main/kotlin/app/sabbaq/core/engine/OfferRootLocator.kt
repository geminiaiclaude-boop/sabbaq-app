package app.sabbaq.core.engine

/**
 * Finds the offer card around a control read by its id (Gemini 279 #39), by climbing from it instead of walking the
 * screen: the control's tap target (itself, or a clickable parent no taller than the policy's share, as the full read
 * taps), and whether it sits under Jeeny's offer screen root (its Compose tag, Jeeny 24.1.0).
 */
object OfferRootLocator {
    /** The parents a control sits under within an offer card; Jeeny's screen root is about ten levels up. */
    const val MAX_CLIMB = 12

    /** The node a tap on [node] goes to: itself when clickable, else its clickable parent within [maxHops] that is no card. */
    fun tapTarget(node: UiNode, maxShare: Double, screenHeight: Int, maxHops: Int = 4): UiNode {
        if (node.isClickable) return node
        var p = runCatching { node.parent() }.getOrNull()
        var hops = 0
        while (p != null && hops < maxHops) {
            if (p.isClickable) return if (ScreenProfiles.parentAllowed(p, maxShare, screenHeight)) p else node
            p = runCatching { p!!.parent() }.getOrNull()
            hops++
        }
        return node
    }

    /** [node] is inside Jeeny's offer screen: one of its parents carries the offer screen's tag. */
    fun underJeenyOffer(node: UiNode): Boolean {
        var p: UiNode? = node
        var hops = 0
        while (p != null && hops <= MAX_CLIMB) {
            if (runCatching { p!!.description }.getOrNull() == JeenyScreenReader.OFFER_SCREEN) return true
            p = runCatching { p!!.parent() }.getOrNull()
            hops++
        }
        return false
    }
}
