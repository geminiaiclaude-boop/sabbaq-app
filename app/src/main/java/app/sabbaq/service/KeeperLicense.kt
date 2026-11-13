package app.sabbaq.service

/**
 * What the monitoring service does when the licence could not be confirmed this minute (rule 6: an unreachable
 * server never stops a paying subscriber). After a restart without coverage the lease is empty, so every check came
 * here and the service showed «waiting for the network» (monitoring paused) while the tap gate, which reads the saved
 * paid period, went on tapping: the driver was told Sabbaq was stopped while it worked.
 */
object KeeperLicense {
    enum class Action {
        /** Monitoring runs (again, if it was paused); the next minute checks once more. */
        RUN,
        /** The server refused: monitoring stops. */
        STOP,
        /** No answer and no paid period left: wait for the network, the engine gated. */
        PAUSE,
    }

    /**
     * [restored]: the saved session's renewal answer, true renewed, false refused by the server, null not reachable.
     * [paidUntilMs] the saved end of the paid period (0 when none).
     */
    fun unconfirmed(restored: Boolean?, paidUntilMs: Long, nowMs: Long): Action = when (restored) {
        true -> Action.RUN
        false -> Action.STOP
        null -> if (paidUntilMs > nowMs) Action.RUN else Action.PAUSE
    }

    /** Waking the screen checks the licence once: not while a check runs, nor again within [SCREEN_CHECK_GAP_MS]. */
    fun screenCheckDue(running: Boolean, lastAtMs: Long, nowMs: Long): Boolean =
        !running && (lastAtMs == 0L || nowMs - lastAtMs >= SCREEN_CHECK_GAP_MS || nowMs < lastAtMs)

    const val SCREEN_CHECK_GAP_MS = 10_000L
}
