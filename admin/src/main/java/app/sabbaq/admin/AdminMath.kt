package app.sabbaq.admin

/**
 * The statistics' one percentage and one set of thresholds (audit 21 HIGH-05). A share was cut down (94.8 % read 94 %
 * and turned «good» into «watch»), could pass 100 % when two counts came from slightly different windows, and the
 * same confirmation rate was «good» at 70 % on one card, 80 % on another and had no «watch» on a third.
 */
object AdminMath {
    /** Confirmed taps: good from 80 %, bad under 60 %, judged on 5 taps at least (the guard's «80 % then 80 % and up»). */
    const val CONFIRM_GOOD = 80
    const val CONFIRM_BAD = 60
    const val MIN_TAPS = 5L
    /** Offers read in full: good from 95 %, bad under 85 %. */
    const val READ_GOOD = 95
    const val READ_BAD = 85

    /** [part] of [whole] in whole percent, rounded and kept within 0–100; null without a whole. */
    fun pct(part: Long, whole: Long): Int? = if (whole <= 0) null else Math.round(part * 100.0 / whole).toInt().coerceIn(0, 100)

    /** A span in words: «5 د», «3 س», «يومان» (audit 21 DEAD-04: four copies, two of them «يوم» for every count). */
    fun span(minutes: Long): String {
        val ar = app.sabbaq.LocaleManager.isArabic()
        val m = minutes.coerceAtLeast(0)
        return when {
            m < 60 -> if (ar) "$m د" else "$m min"
            m < 48 * 60 -> if (ar) "${m / 60} س" else "${m / 60} h"
            else -> app.sabbaq.ui.ArabicCount.days((m / 1440).toInt())
        }
    }

    /** «منذ 5 د» / «5 min ago», «الآن» under a minute; «—» with no time. A clock a little ahead is «now», never negative. */
    fun ago(at: java.time.Instant?, now: java.time.Instant = java.time.Instant.now()): String {
        val ar = app.sabbaq.LocaleManager.isArabic()
        val m = at?.let { java.time.Duration.between(it, now).toMinutes() } ?: return "—"
        if (m < 1) return if (ar) "الآن" else "now"
        // Days as the console always wrote them, «منذ يوم» and «منذ يومين» (one wording everywhere, audit 21 D-02).
        if (m >= 1440) {
            val n = (m / 1440).toInt()
            return if (ar) when (n) { 1 -> "منذ يوم"; 2 -> "منذ يومين"; else -> "منذ " + app.sabbaq.ui.ArabicCount.days(n) } else "$n d ago"
        }
        return if (ar) "منذ ${span(m)}" else "${span(m)} ago"
    }

    enum class Level { GOOD, WATCH, BAD, NONE }

    fun confirmLevel(rate: Int?, taps: Long): Level = when {
        rate == null || taps < MIN_TAPS -> Level.NONE
        rate >= CONFIRM_GOOD -> Level.GOOD
        rate >= CONFIRM_BAD -> Level.WATCH
        else -> Level.BAD
    }

    fun readLevel(rate: Int?): Level = when {
        rate == null -> Level.NONE
        rate >= READ_GOOD -> Level.GOOD
        rate >= READ_BAD -> Level.WATCH
        else -> Level.BAD
    }
}
