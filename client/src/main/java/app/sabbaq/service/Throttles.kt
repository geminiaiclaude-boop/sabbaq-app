package app.sabbaq.service

/** In-memory throttles of the services on the elapsed clock: a wall-clock correction suspended them for the jump. */
object ElapsedGate {
    /** Due when never run ([lastMs] 0, which the elapsed clock can also be near after boot) or [gapMs] passed. */
    fun due(lastMs: Long, nowMs: Long, gapMs: Long): Boolean = lastMs == 0L || nowMs - lastMs !in 0 until gapMs
}

/**
 * At most one run per [gapMs], and the last call of a burst is never lost: a call inside the gap schedules one
 * trailing run at the end of it (the diagnosis showed the state before a burst's last change until the next event).
 */
class TrailingThrottle(
    private val gapMs: Long,
    private val now: () -> Long,
    private val schedule: (delayMs: Long, run: () -> Unit) -> Unit,
) {
    private var lastMs = 0L
    private var trailing = false

    /** Runs [work] now when due or [force], else once at the end of the gap. */
    fun call(force: Boolean = false, work: () -> Unit) {
        val runNow: Boolean
        var delay = 0L
        synchronized(this) {
            val t = now()
            runNow = force || ElapsedGate.due(lastMs, t, gapMs)
            if (runNow) lastMs = t
            else if (!trailing) { trailing = true; delay = (lastMs + gapMs - t).coerceIn(0L, gapMs) }
            else return
        }
        if (runNow) { work(); return }
        // A schedule that throws would leave «trailing» set and stop every later call (audit A3-19).
        try {
            schedule(delay) {
                synchronized(this) { trailing = false; lastMs = now() }
                work()
            }
        } catch (e: RuntimeException) {
            synchronized(this) { trailing = false }
            throw e
        }
    }
}
