package app.sabbaq.core

/**
 * When a fetch that failed is tried again in the background (owner, 2026-11-11: «اذا فشل الوصول للجوال في كل شي يجلب
 * في التطبيق اضف عادة محاولات في الخلفية»): soon at first, then every 30 minutes until it succeeds (owner, 2026-11-11:
 * until success, not for a fixed time), so a phone that was offline or met a busy server catches up by itself without
 * hammering the server. The loop ends with the app's process; the next start fetches again anyway.
 */
object RetrySchedule {
    private val FIRST_DELAYS_MS = longArrayOf(30_000L, 2 * 60_000L, 5 * 60_000L, 10 * 60_000L)
    const val LATER_DELAY_MS = 30 * 60_000L

    /** The wait before retry number [attempt] (0 = the first retry after the failed fetch). */
    fun delayBefore(attempt: Int): Long = FIRST_DELAYS_MS.getOrElse(attempt) { LATER_DELAY_MS }
}
