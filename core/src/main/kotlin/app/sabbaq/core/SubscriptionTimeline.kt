package app.sabbaq.core

/**
 * How much of the access period is used (audit 32-11), from the server's period start and end. Null when the start is
 * not known (a period that began before the server kept it) or the period is not a span: the end date is shown alone.
 */
data class SubscriptionTimeline(val startMs: Long, val endMs: Long, val usedFraction: Float, val remainingMs: Long) {
    companion object {
        fun of(startMs: Long?, endMs: Long?, nowMs: Long): SubscriptionTimeline? {
            if (startMs == null || endMs == null || endMs <= startMs) return null
            val used = ((nowMs - startMs).toDouble() / (endMs - startMs)).coerceIn(0.0, 1.0)
            return SubscriptionTimeline(startMs, endMs, used.toFloat(), (endMs - nowMs).coerceAtLeast(0L))
        }
    }
}
