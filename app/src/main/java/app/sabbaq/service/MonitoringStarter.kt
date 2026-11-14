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
        val now = System.currentTimeMillis()
        if (!Settings.a11yDisclosureAccepted) return "no_disclosure"
        if (!SupabaseClient.hasValidLicense() && Settings.subscriptionEndsAtMs <= now) return "no_licence"
        if (!SupabaseClient.hasSavedSession()) return "no_session"
        // Monitoring without the accessibility service reads no offer (2026-11-13: two drivers «on» with it off).
        if (!app.sabbaq.telemetry.DeviceHealthProbe.accessibilityEnabled(context)) return "no_a11y"
        Settings.monitoringWanted = true
        Settings.isActive = true
        val why = KeeperService.resumeOrWhy(context)
        if (why != null) Settings.isActive = false
        return why
    }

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
        runCatching {
            Toast.makeText(context.applicationContext,
                if (ar) "تم تشغيل سبّاق: اكتمل الإعداد فبدأت المتابعة" else "Sabbaq started: setup is complete, monitoring is on",
                Toast.LENGTH_LONG).show()
        }
    }
}
