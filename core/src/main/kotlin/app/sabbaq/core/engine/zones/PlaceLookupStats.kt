package app.sabbaq.core.engine.zones

import app.sabbaq.core.Platform
import app.sabbaq.core.engine.DecisionEngine

/**
 * Where the zone stage placed an offer's destination, and how long that took on the phone (owner, 2026-11-22: «قياس
 * الزمن على الجوالات» and «نسبة العثور على الموقع من أول مرة»). The outcome is counted once per address, the first time
 * this phone sees it, so a cache that learned it later does not inflate the share; the time is counted for every
 * lookup. [drain] gives the counts since the last report as DEVICE_INFO `place_lookup` words and starts again.
 */
class PlaceLookupStats(private val remember: Int = 500) {
    /** `ex` an exact name, `fz` a guess from a near spelling (never a rejection), `cd` a Plus Code or national address, `no` not placed. */
    // The district last, so the older fields keep their places in the report (audit 27 N-07: it was counted as a code).
    enum class Outcome(val word: String) { EXACT("ex"), FUZZY("fz"), CODE("cd"), NONE("no"), DISTRICT("ds") }

    private val lock = Any()
    private val seen = LinkedHashSet<String>()
    private val first = IntArray(Outcome.entries.size)
    // Lookup time: under 1 ms, 1–5 ms, 5–20 ms, 20 ms and more.
    private val time = IntArray(TIME_EDGES_US.size + 1)

    fun record(address: String, outcome: Outcome, micros: Long) {
        val key = DecisionEngine.fold(address)
        // No address is no lookup; a clock that went back is no negative time (N-07).
        if (key.isEmpty()) return
        val us = micros.coerceAtLeast(0L)
        Platform.locked(lock) {
            time[TIME_EDGES_US.indexOfFirst { us < it }.let { if (it < 0) TIME_EDGES_US.size else it }]++
            if (seen.add(key)) {
                first[outcome.ordinal]++
                if (seen.size > remember) seen.remove(seen.first())
            }
        }
    }

    /** The counts since the last report as `n=,ex=,fz=,cd=,no=,t1=,t5=,t20=,tx=`, or null when nothing was looked up. */
    fun drain(): String? = Platform.locked(lock) {
        if (first.sum() == 0 && time.sum() == 0) return@locked null
        val words = "n=${first.sum()}," + Outcome.entries.joinToString(",") { "${it.word}=${first[it.ordinal]}" } +
            ",t1=${time[0]},t5=${time[1]},t20=${time[2]},tx=${time[3]}"
        first.fill(0)
        time.fill(0)
        words
    }

    companion object {
        val TIME_EDGES_US = longArrayOf(1_000L, 5_000L, 20_000L)

        /** The outcome of [ZoneEngine.locate]. */
        fun outcomeOf(located: ZoneEngine.Located): Outcome = when {
            located.point == null -> Outcome.NONE
            located.kind == "district" -> Outcome.DISTRICT
            located.kind == "plus_code" || located.kind == "natl_code" -> Outcome.CODE
            located.matchType == "exact" -> Outcome.EXACT
            else -> Outcome.FUZZY
        }
    }
}
