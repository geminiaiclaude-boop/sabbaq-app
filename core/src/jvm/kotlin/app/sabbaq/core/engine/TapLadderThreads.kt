package app.sabbaq.core.engine

import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** The phone's half of [TapLadder]: the accessibility click on a thread of its own, held at most the cap. */
object TapLadderThreads {
    /**
     * One accessibility [click] run on [pool] that holds the caller at most [capMs]. A click still waiting for a pool
     * thread when the cap passes is withdrawn: both threads can be held by the ride app (the click and the refreshed
     * click), and the parent's click queued behind them would otherwise land seconds later, after the ladder had
     * moved on to the gesture. A click already running is left to the ride app. A pool that refuses work (the service
     * is closing) sends no click: on the caller's thread, the accessibility main thread, it waited on the ride app with no
     * cap at all (audit A1-12).
     */
    fun cappedClick(pool: ExecutorService, capMs: Long, click: () -> Boolean): TapLadder.Answer {
        val task = try {
            pool.submit(Callable { click() })
        } catch (_: RejectedExecutionException) {
            return TapLadder.Answer.NO
        }
        return try {
            if (task.get(capMs, TimeUnit.MILLISECONDS)) TapLadder.Answer.YES else TapLadder.Answer.NO
        } catch (_: TimeoutException) {
            task.cancel(false)
            TapLadder.Answer.LATE
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            task.cancel(false)
            TapLadder.Answer.NO
        } catch (_: Exception) {
            TapLadder.Answer.NO
        }
    }

}
