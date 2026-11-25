package app.sabbaq.stats

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Writes a store's latest state on its own thread (audit M-04): the decision log and the day counts were turned into
 * JSON (up to 64 KB) on the accessibility service's main thread with every decision, between a tap and its retries.
 * Only the newest submitted state is written; a clear made meanwhile ([cancel] under the store's lock) is never
 * overwritten by a write that was already on its way, because the write's last step takes the same lock.
 */
internal class LatestWrite(name: String) {
    private val version = AtomicLong()
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, name).apply { isDaemon = true } }

    /** [encode] runs on the writer thread; [apply] runs there too, under [lock], only if no newer state came since. */
    fun submit(lock: Any, encode: () -> String?, apply: (String?) -> Unit) {
        val v = version.incrementAndGet()
        runCatching {
            executor.execute {
                if (v != version.get()) return@execute
                runCatching {
                    val text = encode()
                    synchronized(lock) { if (v == version.get()) apply(text) }
                }
            }
        }
    }

    /** Drops every write not yet applied; called under the store's lock. */
    fun cancel() {
        version.incrementAndGet()
    }
}
