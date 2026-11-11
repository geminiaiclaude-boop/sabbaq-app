package app.sabbaq.fleet

import app.sabbaq.core.RetrySchedule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Tries a failed fetch again in the background on [RetrySchedule] until it succeeds (owner, 2026-11-11). One retry
 * loop per [key]: a second failure of the same fetch while its loop runs joins that loop instead of starting another.
 * The loop lives as long as the app's process; the next app start or periodic job fetches again anyway.
 */
object BackgroundRetry {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loops = HashMap<String, Job>()

    fun retry(key: String, attempt: suspend () -> Boolean) {
        synchronized(loops) {
            if (loops[key]?.isActive == true) return
            loops[key] = scope.launch {
                for (i in 0 until RetrySchedule.MAX_ATTEMPTS) {
                    delay(RetrySchedule.delayBefore(i))
                    if (runCatching { attempt() }.getOrDefault(false)) break
                }
            }
        }
    }

    /** True while [key]'s retry loop is running (the fetch it repeats must not start a second loop). */
    fun running(key: String): Boolean = synchronized(loops) { loops[key]?.isActive == true }
}
