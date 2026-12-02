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
/** [block]'s result; a coroutine's cancellation is thrown on, never taken for the block's failure. */
internal suspend inline fun <T> step(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}

object BackgroundRetry {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loops = HashMap<String, Job>()

    fun retry(key: String, attempt: suspend () -> Boolean) {
        synchronized(loops) {
            if (loops[key]?.isActive == true) return
            loops[key] = scope.launch {
                var i = 0
                while (true) {
                    delay(RetrySchedule.delayBefore(i++))
                    // A cancelled loop ends here (audit 03 M-05): runCatching took the cancellation for a failed attempt.
                    if (step { attempt() }.getOrDefault(false)) break
                }
            }
        }
    }

    /** Signing out stops every loop (audit 03 M-06): they asked on for an account no longer here. */
    fun cancelAll() = synchronized(loops) {
        loops.values.forEach { it.cancel() }
        loops.clear()
    }

    /** True while [key]'s retry loop is running (the fetch it repeats must not start a second loop). */
    fun running(key: String): Boolean = synchronized(loops) { loops[key]?.isActive == true }
}
