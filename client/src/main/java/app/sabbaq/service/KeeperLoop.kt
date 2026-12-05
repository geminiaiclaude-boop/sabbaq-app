package app.sabbaq.service

import kotlinx.coroutines.CancellationException

/** The keeper's minute loop, kept alive through a throw in any one of its steps (KeeperService.monitor). */
object KeeperLoop {
    /**
     * Runs one step; a throw is reported to [onError] and the loop goes on (true), while a cancellation still ends it.
     * One throw in a check used to end the loop, and with it every licence re-check, until the service restarted.
     */
    suspend fun step(onError: (Throwable) -> Unit, body: suspend () -> Boolean): Boolean = try {
        body()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Throwable) {
        runCatching { onError(e) }
        true
    }

    /** The network came back while monitoring waits for it: the licence is checked at once, not at the next minute. */
    fun resumeNow(online: Boolean, pausedForOutage: Boolean, monitoringLive: Boolean): Boolean =
        online && pausedForOutage && monitoringLive
}
