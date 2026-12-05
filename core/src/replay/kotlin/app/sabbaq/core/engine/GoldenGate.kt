package app.sabbaq.core.engine

/**
 * The golden samples' regression gate (Gemini 279 #141): screens of the fleet whose right reading an administrator
 * confirmed (an offer with its fare and minutes, a trip screen, or no offer at all). A policy or a screen profile is
 * held back when it reads any of them otherwise; a golden sample is the truth, so the bar is every one of them, not a
 * share. The read time is measured and reported (on the machine that checks, not a phone), never a reason to refuse.
 */
object GoldenGate {
    class Golden(
        val id: Long, val provider: String, val appVersion: String?, val root: SampleReplay.Node,
        val offer: Boolean, val price: Double?, val minutes: Int?, val trip: Boolean,
    )

    class Miss(val id: Long, val what: String)

    class Report(val total: Int, val offers: Int, val misses: List<Miss>, val p95Ms: Long) {
        val passes: Boolean get() = misses.isEmpty()
        /** Offers read as offers, of the golden offers. */
        val recall: Double get() = if (offers == 0) 1.0 else (offers - misses.count { it.what == "offer" }).toDouble() / offers
    }

    /** Every golden sample read with [config]; [nanos] is the clock the read time is taken with. */
    fun evaluate(goldens: List<Golden>, config: EngineConfig, nanos: () -> Long): Report {
        val misses = ArrayList<Miss>()
        val times = ArrayList<Long>(goldens.size)
        for (g in goldens) {
            val t0 = nanos()
            val o = SampleReplay.read(g.root, g.provider, config, g.appVersion)
            times += (nanos() - t0) / 1_000_000L
            when {
                g.trip && !o.trip -> misses += Miss(g.id, "trip")
                !g.trip && o.trip -> misses += Miss(g.id, "not_trip")
                g.offer && !o.offer -> misses += Miss(g.id, "offer")
                !g.offer && o.offer -> misses += Miss(g.id, "false_offer")
                g.offer && g.price != null && (o.price == null || kotlin.math.abs(o.price - g.price) > 0.005) -> misses += Miss(g.id, "price")
                g.offer && g.minutes != null && o.minutes != g.minutes -> misses += Miss(g.id, "minutes")
            }
        }
        val sorted = times.sorted()
        val p95 = if (sorted.isEmpty()) 0L else sorted[((sorted.size - 1) * 95) / 100]
        return Report(goldens.size, goldens.count { it.offer }, misses, p95)
    }
}
