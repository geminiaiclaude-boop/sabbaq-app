package app.sabbaq.core

/** Bounded, process-memory-only de-duplication; no offer identifiers are persisted. */
class OfferStatsDeduplicator(
    private val maxTrackedFingerprints: Int = 2_048,
    private val evictionBatchSize: Int = 512,
) {
    init {
        require(maxTrackedFingerprints > 0)
        require(evictionBatchSize in 1..maxTrackedFingerprints)
    }

    // By a 64-bit digest, not a 32-bit hash two offers could share (audit A4-23).
    private val seen = LinkedHashMap<String, Int>()
    private val seenAt = HashMap<String, Long>()
    private var currentDate: String? = null

    /** How many offer times are kept (tests): never more than the fingerprints tracked. */
    internal val trackedTimes: Int get() = seenAt.size

    @Synced
    fun firstVisible(fingerprint: String, date: String, nowMs: Long = app.sabbaq.core.Platform.nowMs()): Boolean = mark(fingerprint, date, VISIBLE, nowMs)

    @Synced
    fun firstRejection(fingerprint: String, date: String, nowMs: Long = app.sabbaq.core.Platform.nowMs()): Boolean = mark(fingerprint, date, REJECTED, nowMs)

    @Synced
    fun reset() {
        currentDate = null
        seen.clear()
        seenAt.clear()
    }

    private fun mark(fingerprint: String, date: String, flag: Int, nowMs: Long): Boolean {
        if (currentDate != date) {
            currentDate = date
            seen.clear()
            seenAt.clear()
        }
        val hash = Num.digest(fingerprint)
        val last = seenAt[hash]
        if (last != null && (nowMs < last || nowMs - last > SAME_OFFER_WINDOW_MS)) seen.remove(hash)
        seenAt[hash] = nowMs
        val previousFlags = seen[hash] ?: 0
        if ((previousFlags and flag) != 0) return false
        seen[hash] = previousFlags or flag
        if (seen.size > maxTrackedFingerprints) {
            val iterator = seen.entries.iterator()
            repeat(evictionBatchSize) {
                if (iterator.hasNext()) {
                    // Its time goes with it: kept, the times grew with every distinct offer of the day.
                    seenAt.remove(iterator.next().key)
                    iterator.remove()
                }
            }
        }
        return true
    }

    private companion object {
        const val VISIBLE = 1
        const val REJECTED = 2
        /** An offer card stays on screen for seconds; the same fingerprint after this is a new offer. */
        const val SAME_OFFER_WINDOW_MS = 60_000L
    }
}
