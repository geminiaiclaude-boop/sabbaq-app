package app.sabbaq.service

import android.os.SystemClock
import app.sabbaq.LocaleManager
import app.sabbaq.Settings
import app.sabbaq.core.TelemetryStage
import app.sabbaq.notifications.NotificationCenter
import app.sabbaq.notifications.NotificationTemplates
import app.sabbaq.telemetry.TelemetryRepository
import app.sabbaq.voice.VoiceAnnouncer
import app.sabbaq.voice.VoiceKind
import app.sabbaq.voice.VoiceLines

/**
 * The keeper's health checks, out of KeeperService (Gemini 279 #62): the accessibility service switched off or dead, its
 * events gone deaf, and the overlay permission withdrawn. Each change is said once, reminded as A11yLostAlert decides,
 * recorded, and healed where Sabbaq can heal it. The keeper's loop calls [check] every pass.
 */
internal class KeeperHealthMonitor(private val k: KeeperService) {
    private val liveness = app.sabbaq.core.engine.A11yLiveness()
    private var a11yMissingSinceMs = 0L
    private var a11yAlertAtMs = 0L
    private var a11yReminders = 0
    private var a11yOffAtMs = 0L
    private var overlayWasAllowed: Boolean? = null

    /** The floating button needs «display over other apps»; losing it while it is wanted is said once, when it happens. */
    private fun checkOverlay() {
        if (!Settings.floatingBubble) { overlayWasAllowed = null; return }
        val allowed = app.sabbaq.fleet.FloatingBubble.permitted(k)
        val before = overlayWasAllowed
        overlayWasAllowed = allowed
        if (!allowed && before == true) {
            val ar = LocaleManager.isArabic()
            k.notifyAlert(KeeperService.OVERLAY_NOTIFICATION_ID, if (ar) "الزر العائم توقف" else "Floating button stopped",
                if (ar) "سُحب إذن «الظهور فوق التطبيقات». افتح سبّاق لإعادته." else "The «display over other apps» permission was removed. Open Sabbaq to give it back.")
            TelemetryRepository.trace(TelemetryStage.PAUSED, "overlay_revoked")
        }
    }

    /** The engine cannot accept anything while its permission is off, or its service is dead: warn once per change. */
    fun check() {
        checkOverlay()
        val enabled = app.sabbaq.telemetry.DeviceHealthProbe.accessibilityEnabled(k)
        // Time since boot: a clock set by the network does not move the reminders or the minutes off (audit A3-09).
        val nowMs = SystemClock.elapsedRealtime()
        a11yMissingSinceMs = app.sabbaq.core.engine.A11yHealth.missingSince(enabled, SabbaqA11yService.instance != null, a11yMissingSinceMs, nowMs)
        val on = enabled && !app.sabbaq.core.engine.A11yHealth.dead(a11yMissingSinceMs, nowMs)
        val before = k.accessibilityWasOn
        k.accessibilityWasOn = on
        if (!on && before != false) {
            VoiceAnnouncer.announce(VoiceKind.Problem, VoiceLines.ACCESSIBILITY_OFF)
            A11yLostAlert.show(k)
            a11yAlertAtMs = nowMs
            a11yOffAtMs = nowMs
            NotificationCenter.post(NotificationTemplates.accessibilityOff(System.currentTimeMillis()))
            // Why it went: switched off in the system (a cleaner or the driver) or left enabled but unbound (a kill).
            TelemetryRepository.trace(TelemetryStage.PAUSED, "a11y_off", detail = A11yLostAlert.offDetail(k, enabled))
            k.updateNotification()
        } else if (!on && Settings.monitoringWanted && A11yLostAlert.remindDue(a11yAlertAtMs, nowMs, a11yReminders)) {
            // Still off while the driver wants Sabbaq on (owner, 2026-11-22: a driver stayed 44 hours without it after
            // swiping the one alert away). Not a nag (owner: «اليس مزعجة»): two quiet reminders, after 30 minutes and then
            // 2 hours, and from then on only when an offer arrives while it is off (A11yLostAlert.offerWhileOff).
            A11yLostAlert.show(k, quiet = true)
            a11yAlertAtMs = nowMs
            a11yReminders++
        } else if (on && before == false) {
            VoiceAnnouncer.announce(VoiceKind.Problem, VoiceLines.ACCESSIBILITY_BACK)
            A11yLostAlert.cancel(k)
            if (a11yOffAtMs > 0L) TelemetryRepository.trace(TelemetryStage.PAUSED, "a11y_back", detail = "m=${(nowMs - a11yOffAtMs) / 60_000L}")
            a11yOffAtMs = 0L
            a11yReminders = 0
            k.updateNotification()
        }
        // A rooted phone that granted Sabbaq root gets the switch turned back on at once (A11yRestore).
        if (!enabled && Settings.monitoringWanted) A11yRestore.tryRestore(k)
        checkDeaf(on)
    }

    /**
     * Bound but deaf (audit 31-01, A11yLiveness): the ride app's window changed in front with no event reaching Sabbaq.
     * The first time the listener is registered again; a second check in a row still deaf tells the driver once per
     * episode, with the accessibility settings one tap away. Both are recorded, and the recovery too.
     */
    private fun checkDeaf(on: Boolean) {
        val service = SabbaqA11yService.instance
        if (!on || service == null || !Settings.monitoringWanted || !EngineGate.open(k)) { liveness.reset(); k.cancelAlert(KeeperService.DEAF_NOTIFICATION_ID); return }
        val wasAlerted = liveness.alerted
        when (liveness.check(service.livenessProbe(), service.rideAppEvents)) {
            app.sabbaq.core.engine.A11yLiveness.Step.HEAL -> {
                service.reapplyServiceInfo()
                TelemetryRepository.trace(TelemetryStage.PAUSED, "a11y_deaf", detail = "heal")
            }
            app.sabbaq.core.engine.A11yLiveness.Step.ALERT -> {
                val ar = LocaleManager.isArabic()
                k.notifyAlert(KeeperService.DEAF_NOTIFICATION_ID, if (ar) "سبّاق لا يرى الطلبات" else "Sabbaq is not seeing offers",
                    if (ar) "أوقف أندرويد وصول الأحداث إلى سبّاق. أطفئ «سبّاق» في إمكانية الوصول ثم شغّله." else "Android stopped sending events to Sabbaq. Turn «Sabbaq» off and on again in Accessibility.",
                    A11yLostAlert.settingsIntent(k))
                TelemetryRepository.trace(TelemetryStage.PAUSED, "a11y_deaf", detail = "alert")
            }
            app.sabbaq.core.engine.A11yLiveness.Step.HEALTHY -> if (wasAlerted) {
                k.cancelAlert(KeeperService.DEAF_NOTIFICATION_ID)
                TelemetryRepository.trace(TelemetryStage.PAUSED, "a11y_deaf_back")
            }
            app.sabbaq.core.engine.A11yLiveness.Step.UNKNOWN -> Unit
        }
    }
}
