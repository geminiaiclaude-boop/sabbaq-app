package app.sabbaq.core.engine

/**
 * The ride app saying the offer is gone (audit 33-22): «انتهت صلاحية العرض», «لم يعد متاحًا», «قبله سائق آخر»,
 * «offer expired», «accepted by another driver». Read only for a tap that did not confirm, so the decision log names the
 * real cause (another driver, or the offer's time) instead of blaming the tap. Bounded to [MAX_NODES] and never
 * thrown out of.
 */
object OfferExpiryDetector {
    const val MAX_NODES = 300
    const val CAUSE = "offer_taken_or_expired"

    /**
     * Jeeny 24.1.0 draws `offer_no_longer_available` («This offer is no longer available») and `offer_unavailable`
     * («Offer is no longer available») in the offer sheet itself (radar component, decompiled 2026-12-01); its Arabic comes
     * from Jeeny's translation server at run time, so the Arabic words here are the likely ones until a verbatim field
     * sample shows them. «Offer expired!» is Jeeny's incentive title, not a ride offer, so it is left out.
     */
    val BUILT_IN = listOf(
        "no longer available",
        "لم يعد متاحا", "لم يعد متاحًا", "لم يعد العرض متاح", "العرض غير متاح", "انتهت صلاحية العرض", "قبله سائق آخر",
    )

    fun found(root: UiNode?, extra: List<String> = emptyList()): Boolean = runCatching {
        if (root == null) return false
        val words = (BUILT_IN + extra).map { it.lowercase() }
        val queue = ArrayDeque<UiNode>()
        queue.add(root)
        var seen = 0
        while (queue.isNotEmpty() && seen < MAX_NODES) {
            val n = queue.removeFirst()
            seen++
            val text = (n.text ?: n.description)?.lowercase()
            if (text != null && words.any { it in text }) return true
            for (i in 0 until n.childCount) n.child(i)?.let(queue::add)
        }
        false
    }.getOrDefault(false)
}
