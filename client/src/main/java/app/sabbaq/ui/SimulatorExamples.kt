package app.sabbaq.ui

import app.sabbaq.R
import app.sabbaq.core.engine.EngineConfig

/**
 * «تجربة الطلب» examples (audit 31-14) made from the driver's own limits, so each one shows what their conditions do:
 * an offer inside them, one a little under the fare limit, and one with no destination. With no limit set, the fare and
 * minutes are left as a plain example (no condition, so the verdict is «accepted»).
 */
internal object SimulatorExamples {
    data class Example(val key: String, val label: Int, val fare: String, val minutes: String, val destination: String?)

    fun of(cfg: EngineConfig): List<Example> {
        val minFare = cfg.minPrice.takeIf { cfg.priceEnabled && it > 0.0 }
        val maxMinutes = cfg.maxTime.takeIf { cfg.timeEnabled && it > 0 }
        val goodFare = minFare?.let { plain(it + 5) } ?: "25"
        val goodMinutes = maxMinutes?.let { (it - 1).coerceAtLeast(1).toString() } ?: "3"
        return listOf(
            Example("match", R.string.sim_ex_match, goodFare, goodMinutes, "King Fahd Road"),
            Example("low", R.string.sim_ex_low, minFare?.let { plain((it - 3).coerceAtLeast(1.0)) } ?: "8", goodMinutes, "King Fahd Road"),
            Example("nodest", R.string.sim_ex_nodest, goodFare, goodMinutes, null),
        )
    }

    private fun plain(v: Double): String = if (v == Math.floor(v)) v.toLong().toString() else "%.2f".format(java.util.Locale.US, v)
}
