package app.sabbaq.core.engine

/**
 * The last 128 spans the main thread spent on the engine, each with a letter for what it was. When an offer
 * reaches the main thread late, the spans just before tell which work held it up.
 */
class BusyRing(private val capacity: Int = 128) {
    init { require(capacity > 0) { "capacity" } }
    private val kinds = CharArray(capacity)
    private val starts = LongArray(capacity)
    private val lengths = LongArray(capacity)
    private var next = 0
    private var count = 0

    @app.sabbaq.core.Synced
    fun record(kind: Char, startMs: Long, lengthMs: Long) {
        kinds[next] = kind; starts[next] = startMs; lengths[next] = lengthMs.coerceAtLeast(0L)
        next = (next + 1) % capacity
        if (count < capacity) count++
    }

    /** Busy time in the [windowMs] before [nowMs] by kind, longest first: "D=18/3,P=5/1" (total ms / spans). */
    @app.sabbaq.core.Synced
    fun summary(nowMs: Long, windowMs: Long): String {
        val total = LinkedHashMap<Char, Long>()
        val spans = LinkedHashMap<Char, Int>()
        for (i in 0 until count) {
            if (nowMs - (starts[i] + lengths[i]) > windowMs) continue
            total[kinds[i]] = (total[kinds[i]] ?: 0L) + lengths[i]
            spans[kinds[i]] = (spans[kinds[i]] ?: 0) + 1
        }
        return total.entries.sortedByDescending { it.value }.joinToString(",") { "${it.key}=${it.value}/${spans[it.key]}" }
    }

    companion object {
        /** An event this late reaching the engine is worth a report. */
        const val LATE_MS = 120L
        const val REPORT_GAP_MS = 10 * 60_000L
    }
}
