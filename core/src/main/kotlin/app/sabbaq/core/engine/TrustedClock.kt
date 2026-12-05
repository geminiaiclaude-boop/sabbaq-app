package app.sabbaq.core.engine

/**
 * The server's time carried forward by the phone's monotonic clock (audit A1-01, 2026-11-22). The wall clock is the
 * driver's to set: held still or set back a little at a time it stretched a paid period offline, and set ahead by
 * mistake it raised the gate's newest-seen time so that putting it right refused a paying driver. The monotonic
 * clock (time since boot) cannot be set, so the last server time plus the monotonic time since it is a time the
 * phone cannot move — until the phone restarts, which starts the monotonic clock again; across a restart there is no
 * anchor until the next licence answer, and the gate keeps the wall clock as before.
 */
object TrustedClock {
    /**
     * Null without an anchor for this boot: none saved, another boot ([boot] differs, or the monotonic clock is behind
     * the anchor's), or a boot count the phone does not give (negative).
     */
    fun now(anchorWallMs: Long, anchorElapsedMs: Long, anchorBoot: Int, elapsedMs: Long, boot: Int): Long? {
        if (anchorWallMs <= 0L || anchorElapsedMs < 0L || boot < 0 || anchorBoot != boot || elapsedMs < anchorElapsedMs) return null
        return anchorWallMs + (elapsedMs - anchorElapsedMs)
    }
}
