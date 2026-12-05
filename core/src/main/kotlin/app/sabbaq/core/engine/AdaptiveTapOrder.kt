package app.sabbaq.core.engine

import kotlin.math.sqrt

/**
 * The tap ladder's order learned on this phone (Gemini 279 #25, audit 09 P2-2): every tap's method and whether the ride
 * app confirmed it. A method moves ahead of the first one only when its confirmation rate is surely higher: the lower
 * end of its 95% Wilson interval above the upper end of the first method's (the guard's own test, 0097), never by a
 * hand-picked count. The policy's own order is kept as it is (it is the administration's word); this only reorders the
 * built-in one, and the remote switch «adaptive_tap_order» (schema 15) turns it off.
 */
object AdaptiveTapOrder {
    private class Count(var taps: Int = 0, var confirmed: Int = 0)

    private val counts = LinkedHashMap<String, Count>()

    /** The counts as «method:taps:confirmed;…», kept by the phone across restarts. */
    @app.sabbaq.core.Synced
    fun export(): String = counts.entries.joinToString(";") { (m, c) -> "$m:${c.taps}:${c.confirmed}" }

    @app.sabbaq.core.Synced
    fun import(saved: String) {
        counts.clear()
        saved.split(';').forEach { part ->
            val f = part.split(':')
            val taps = f.getOrNull(1)?.toIntOrNull() ?: return@forEach
            val confirmed = f.getOrNull(2)?.toIntOrNull() ?: return@forEach
            if (f[0] in TapRules.METHODS && taps >= 0 && confirmed in 0..taps) counts[f[0]] = Count(taps, confirmed)
        }
    }

    /** One tap by [method] ended [confirmed] or not; counts stop growing at [CAP] taps, the oldest weight halved. */
    @app.sabbaq.core.Synced
    fun record(method: String, confirmed: Boolean) {
        if (method !in TapRules.METHODS) return
        val c = counts.getOrPut(method) { Count() }
        c.taps++
        if (confirmed) c.confirmed++
        if (c.taps >= CAP) { c.taps /= 2; c.confirmed /= 2 }
    }

    /** [base] as it is, or with the one method surely better than its first ahead of it. */
    @app.sabbaq.core.Synced
    fun order(base: List<String>): List<String> {
        val first = base.firstOrNull() ?: return base
        val head = counts[first] ?: return base
        val better = base.drop(1).firstOrNull { m ->
            val c = counts[m] ?: return@firstOrNull false
            wilson(c.confirmed, c.taps, lower = true) > wilson(head.confirmed, head.taps, lower = false)
        } ?: return base
        return listOf(better) + base.filter { it != better }
    }

    @app.sabbaq.core.Synced
    fun clear() = counts.clear()

    /** The Wilson score interval's end for [k] of [n] at 95%; 0 or 1 with no taps, so nothing moves on no evidence. */
    internal fun wilson(k: Int, n: Int, lower: Boolean): Double {
        if (n <= 0) return if (lower) 0.0 else 1.0
        val z = 1.96
        val p = k.toDouble() / n
        val centre = p + z * z / (2 * n)
        val margin = z * sqrt(p * (1 - p) / n + z * z / (4.0 * n * n))
        val d = 1 + z * z / n
        return ((if (lower) centre - margin else centre + margin) / d).coerceIn(0.0, 1.0)
    }

    /** Recent taps weigh more: counts are halved at this many (a phone's or a ride app's change shows within weeks). */
    const val CAP = 200
}
