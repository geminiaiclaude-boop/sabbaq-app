package app.sabbaq.core.engine

/**
 * A clock that never runs backwards, over a wall clock (the remote package's only clock is the interpreter's
 * Date.now()): when [raw] steps back (an automatic time correction while an offer is handled), time holds still
 * instead, so a hold, a cool-down or a pending tap does not last as long as the jump. [map] puts a time read from the
 * same wall clock elsewhere (the phone's event time) on this clock.
 */
class SteadyClock(private val raw: () -> Long) {
    private var last = Long.MIN_VALUE
    private var shift = 0L

    // One caller at a time on the phone (the package's machine and the host may both read it, Gemini 279 #15).
    @app.sabbaq.core.Synced
    fun now(): Long {
        val r = raw()
        if (last != Long.MIN_VALUE && r + shift < last) shift = last - r
        val v = r + shift
        last = v
        return v
    }

    @app.sabbaq.core.Synced
    fun map(rawTime: Long): Long = rawTime + shift
}
