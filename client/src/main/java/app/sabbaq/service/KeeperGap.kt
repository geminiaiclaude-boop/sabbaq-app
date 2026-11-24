package app.sabbaq.service

import android.content.Context
import app.sabbaq.Settings
import app.sabbaq.core.TelemetryStage
import app.sabbaq.telemetry.TelemetryRepository

/**
 * Monitoring the driver wanted but that was not running (the process killed, force-stopped by a cleaner, the phone off):
 * the keeper notes it is alive every minute, and on its next start reports how long it was gone and what started it
 * (owner, 2026-11-22: «راجع كل اسباب انها من الاندرويد»). A force-stop cancels Sabbaq's alarms, so the watchdog cannot
 * bring it back; the gap's length per phone maker tells which setup steps the drivers still miss.
 */
object KeeperGap {
    /** A gap shorter than this is a normal restart. */
    const val GAP_MS = 20 * 60_000L

    fun alive(nowMs: Long = System.currentTimeMillis()) { Settings.keeperAliveAtMs = nowMs }

    /** The report for a start at [nowMs] after the keeper was last alive at [aliveAtMs], or null when there was no gap. */
    fun gapDetail(aliveAtMs: Long, nowMs: Long, via: String?): String? {
        if (aliveAtMs <= 0L || nowMs - aliveAtMs < GAP_MS) return null
        val minutes = (nowMs - aliveAtMs) / 60_000L
        val how = via?.substringAfterLast('.')?.lowercase()?.filter { it in 'a'..'z' || it == '_' }?.take(24)?.ifEmpty { null } ?: "start"
        return "m=$minutes,via=$how"
    }

    fun started(context: Context, action: String?) {
        val now = System.currentTimeMillis()
        if (Settings.monitoringWanted) gapDetail(Settings.keeperAliveAtMs, now, action)?.let {
            TelemetryRepository.trace(TelemetryStage.PAUSED, "keeper_gap", detail = it)
        }
        alive(now)
    }
}
