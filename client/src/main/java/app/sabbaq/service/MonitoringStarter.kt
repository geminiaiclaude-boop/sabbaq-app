package app.sabbaq.service

import android.content.Context
import android.widget.Toast
import app.sabbaq.LocaleManager
import app.sabbaq.Settings
import app.sabbaq.core.TelemetryStage
import app.sabbaq.core.engine.PendingStart
import app.sabbaq.network.SupabaseClient
import app.sabbaq.telemetry.TelemetryRepository

/**
 * Starts monitoring outside the dashboard's button: by itself once the phone is ready after a start that failed
 * (PendingStart), and from the «وصلك عرض وسبّاق متوقف» reminder's «شغّل سبّاق». The same checks as the floating button.
 */
object MonitoringStarter {
    /** null when monitoring started; else why not ("no_disclosure", "no_licence", "no_session", or KeeperService's). */
    fun start(context: Context): String? {
        // The gate's own rules (audit A4-02): the saved paid period against both clocks, a forced update, a tampered build.
        EngineGate.startRefusal(context)?.let { return it }
        if (!SupabaseClient.hasSavedSession()) return "no_session"
        // Monitoring without the accessibility service reads no offer (2026-11-13: two drivers «on» with it off).
        if (!app.sabbaq.telemetry.DeviceHealthProbe.accessibilityEnabled(context)) return "no_a11y"
        // Every refusal known before the start is answered before the wish is written (Gemini 279 #16: the wish, its
        // heartbeat and the tile said «on» for a start that could never run).
        if (!Settings.a11yDisclosureAccepted) return "no_disclosure"
        Settings.monitoringWanted = true
        Settings.isActive = true
        val why = KeeperService.resumeOrWhy(context)
        if (why != null) {
            Settings.isActive = false
            // Android's background refusal stays a wish the next app open or boot starts; any other failure is no wish.
            if (why != "refused") Settings.stopMonitoring("start_failed")
        }
        return why
    }

    /** Monitoring off now, from outside the dashboard button (the quick-settings tile), recording [cause]. */
    fun stop(context: Context, cause: String) {
        Settings.stopMonitoring(cause)
        Settings.isActive = false
        runCatching { context.stopService(android.content.Intent(context, KeeperService::class.java)) }
    }

    /** Monitoring is on and wanted: what the tile and the floating control read to show their state. */
    fun isRunning(): Boolean = Settings.isActive && Settings.monitoringWanted

    /** A wish kept from a failed start runs now if the phone has what it lacked; [trigger] names what made it ready. */
    fun tryPending(context: Context, trigger: String) {
        if (!PendingStart.due(Settings.startPendingAtMs, System.currentTimeMillis(), Settings.monitoringWanted)) return
        val why = runCatching { start(context) }.getOrDefault("error")
        if (why != null) {
            // Not ready yet: the wish stays (its first time) for the next trigger.
            if (Settings.monitoringWanted) Settings.stopMonitoring("auto_fail.$why")
            return
        }
        Settings.startPendingAtMs = 0L
        runCatching { TelemetryRepository.trace(TelemetryStage.PAUSED, "monitoring_on:auto.$trigger") }
        val ar = LocaleManager.isArabic()
        // On the main thread whatever thread found the phone ready: a toast from another one is never shown (audit A3-10).
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching {
                Toast.makeText(context.applicationContext,
                    if (ar) "تم تشغيل سبّاق: اكتمل الإعداد فبدأت المتابعة" else "Sabbaq started: setup is complete, monitoring is on",
                    Toast.LENGTH_LONG).show()
            }
        }
    }
}
