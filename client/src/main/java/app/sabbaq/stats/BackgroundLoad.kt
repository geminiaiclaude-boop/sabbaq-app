package app.sabbaq.stats

import java.util.concurrent.CountDownLatch

/**
 * A store's first read from disk, off the main thread (Gemini 279 #57, #61): the decision log, the offer numbers and the
 * ride-app profiles were decoded inside App.onCreate, up to 600 KB, and the accessibility service waited for it after
 * every start of the process. Every use of the store waits for the read, so nothing is read or written before it; a
 * store never [start]ed (a test) does not wait.
 */
internal class BackgroundLoad(private val name: String) {
    @Volatile private var done: CountDownLatch? = null

    fun start(load: () -> Unit) {
        val latch = CountDownLatch(1)
        done = latch
        Thread({ try { runCatching(load) } finally { latch.countDown() } }, name).apply { isDaemon = true }.start()
    }

    fun await() {
        val latch = done ?: return
        if (latch.count == 0L) return
        var interrupted = false
        while (true) {
            try { latch.await(); break } catch (_: InterruptedException) { interrupted = true }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    inline fun <T> locked(lock: Any, block: () -> T): T {
        await()
        return synchronized(lock, block)
    }
}
