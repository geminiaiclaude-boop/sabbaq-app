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

    val BUILT_IN = listOf(
        "انتهت صلاحية العرض", "انتهت صلاحية الطلب", "انتهى العرض", "لم يعد متاحا", "لم يعد متاحًا", "لم يعد الطلب متاحا",
        "قبله سائق آخر", "سائق آخر قبل", "تم قبول الطلب من سائق آخر",
        "offer expired", "offer has expired", "no longer available", "accepted by another driver", "taken by another driver",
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
