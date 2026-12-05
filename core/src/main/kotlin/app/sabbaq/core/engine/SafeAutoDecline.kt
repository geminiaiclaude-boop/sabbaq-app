package app.sabbaq.core.engine

/**
 * «ارفض العرض المرفوض تلقائيًا» (audit 33-23; owner 2026-11-30: off by default, only a decline button that was read).
 * Every guard must hold: the switch on and no blind turbo; an offer card (not a trip) with its accept button read; a
 * condition the driver set and the card answered (never a value Sabbaq could not read); and a button whose whole label
 * is a decline word, within the offer's card, never one holding a trip word ([BLOCKED]).
 */
object SafeAutoDecline {
    /** Reasons from a value read on the card against a limit the driver set. */
    private val VERIFIED = setOf("failed_price", "failed_time", "failed_price_time", "failed_pickup_km", "failed_profit_km",
        "failed_profit_min", "failed_profit_hour", "dest_excluded", "dest_excluded_zone", "dest_global_excluded_zone",
        "avoid_band_price", "avoid_band_time",
        // A destination placed firmly (never a guess) beyond the driver's km limit (2026-12-04).
        "dest_too_far")

    val DECLINE_LABELS = setOf("رفض", "رفض العرض", "تجاهل", "decline", "reject", "ignore", "skip")

    val BLOCKED = listOf("إلغاء الرحلة", "إلغاء المشوار", "الغاء الرحلة", "إنهاء الرحلة", "بدء الرحلة", "ابدأ الرحلة", "وصلت",
        "اتصال", "اتصل", "واتساب", "محادثة", "الاتجاهات", "قبول", "cancel trip", "cancel ride", "end trip", "start trip",
        "arrived", "call", "whatsapp", "chat", "directions", "navigate", "accept")

    fun eligible(ride: ParsedRide, decision: Decision, config: EngineConfig): Boolean =
        config.autoDeclineRejected && !config.instantTurbo && !decision.accept && !ride.isActiveRide && ride.acceptNode != null &&
            decision.reason?.substringBefore('.') in VERIFIED

    /** Whether [label] is a decline button's whole label and holds no trip or accept word. */
    fun isDeclineLabel(label: String?): Boolean {
        val l = label?.trim()?.lowercase() ?: return false
        if (l.isEmpty() || l.length > 20) return false
        if (BLOCKED.any { it in l }) return false
        return l in DECLINE_LABELS
    }

    /**
     * The decline button beside [accept]: searched only in the accept button's own card (up to 3 parents), the nodes'
     * own labels, bounded; null when none or more than one is found.
     */
    fun findDecline(accept: UiNode): UiNode? = runCatching {
        var card: UiNode = accept
        repeat(3) { card.parent()?.let { card = it } }
        val found = ArrayList<UiNode>()
        val queue = ArrayDeque<UiNode>().apply { add(card) }
        var seen = 0
        while (queue.isNotEmpty() && seen < 120) {
            val n = queue.removeFirst(); seen++
            if (n.isClickable && n.isEnabled && isDeclineLabel(n.text ?: n.description)) found += n
            for (i in 0 until n.childCount) n.child(i)?.let(queue::add)
        }
        // A text child inside a clickable parent: the parent is the button, found through its label.
        if (found.isEmpty()) {
            val q2 = ArrayDeque<UiNode>().apply { add(card) }
            var s2 = 0
            while (q2.isNotEmpty() && s2 < 120) {
                val n = q2.removeFirst(); s2++
                if (!n.isClickable && isDeclineLabel(n.text)) n.parent()?.takeIf { it.isClickable && it.isEnabled }?.let { found += it }
                for (i in 0 until n.childCount) n.child(i)?.let(q2::add)
            }
        }
        found.distinct().singleOrNull()
    }.getOrNull()
}
