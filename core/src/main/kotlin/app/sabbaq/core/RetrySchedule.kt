package app.sabbaq.core

/**
 * When a fetch that failed is tried again in the background (owner, 2026-11-11: «اذا فشل الوصول للجوال في كل شي يجلب
 * في التطبيق اضف عادة محاولات في الخلفية»): soon at first, then more slowly, for about six and a half hours, so a
 * phone that was offline or met a busy server catches up by itself without hammering the server.
 */
object RetrySchedule {
    private val FIRST_DELAYS_MS = longArrayOf(30_000L, 2 * 60_000L, 5 * 60_000L, 10 * 60_000L)
    const val LATER_DELAY_MS = 30 * 60_000L
    const val MAX_ATTEMPTS = 16

    /** The wait before retry number [attempt] (0 = the first retry after the failed fetch). */
    fun delayBefore(attempt: Int): Long = FIRST_DELAYS_MS.getOrElse(attempt) { LATER_DELAY_MS }
}
