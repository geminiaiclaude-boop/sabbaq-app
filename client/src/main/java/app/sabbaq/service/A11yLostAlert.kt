package app.sabbaq.service

import app.sabbaq.notifications.NotificationAccent
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityManager
import androidx.core.app.NotificationCompat
import app.sabbaq.LocaleManager

/**
 * The reference service's `showA11yDownAlert` + `playA11yAlarmTone` (ACTION_A11Y_LOST): the moment
 * the accessibility service goes while monitoring is on, a high-priority alert whose tap opens
 * Android's accessibility settings, and an alarm tone (tone 93, 900 ms) at most every 2 minutes.
 * Cancelled when the service is back.
 */
object A11yLostAlert {
    const val NOTIFICATION_ID = 1003
    internal const val TONE_MIN_GAP_MS = 120_000L
    /** The reference's tone number (ToneGenerator id 93) and length. */
    internal const val A11Y_LOST_TONE = 93
    internal const val TONE_MS = 900
    @Volatile private var lastToneAtMs = 0L

    fun show(context: Context, quiet: Boolean = false) {
        val ctx = context.applicationContext
        val ar = LocaleManager.isArabic()
        val title = if (ar) "توقّف القنص ⚠️" else "Sniping stopped ⚠️"
        // A phone whose battery limits still stand switches it off again: the alert says what stops it for good.
        val restricted = !runCatching { app.sabbaq.ui.PowerSetup.isBatteryUnrestricted(ctx) }.getOrDefault(true)
        val text = when {
            ar && restricted -> "خدمة الوصول متوقفة. اضغط لإعادة تفعيلها، ثم ارفع قيود البطارية عن سبّاق من «جاهزية الجهاز» حتى لا يطفئها الجوال ثانية."
            ar -> "خدمة الوصول متوقفة. اضغط لإعادة تفعيلها واستئناف القنص."
            restricted -> "Accessibility service is off. Tap to re-enable it, then lift the battery limits on Sabbaq in «Device readiness» so the phone does not switch it off again."
            else -> "Accessibility service is off. Tap to re-enable it and resume sniping."
        }
        KeeperService.createChannels(ctx)
        val open = settingsIntent(ctx)
        val notification = NotificationCompat.Builder(ctx, KeeperService.ALERT_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(app.sabbaq.R.drawable.ic_stat_sabbaq)
            .setColor(NotificationAccent.NAVY)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setAutoCancel(true)
            .setContentIntent(open)
            // Stopped on purpose? «إيقاف سبّاق» says so: the driver's choice goes off and no alert follows.
            .addAction(android.R.drawable.ic_media_pause, if (ar) "إيقاف سبّاق" else "Stop Sabbaq", KeeperService.stopIntent(ctx))
            .setSilent(quiet)
            .build()
        val shown = runCatching { ctx.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification) }.isSuccess
        if (!quiet) playTone()
        // Whether the driver could see it: the administration otherwise cannot tell an ignored alert from a missing one.
        val allowed = runCatching { androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled() }.getOrDefault(false)
        app.sabbaq.telemetry.TelemetryRepository.trace(app.sabbaq.core.TelemetryStage.PAUSED,
            if (shown && allowed) "a11y_lost_alert" else "a11y_lost_alert_blocked")
    }

    /** Opens the accessibility settings at Sabbaq's line (the alert and the keeper's ongoing notification). */
    fun settingsIntent(context: Context): PendingIntent = PendingIntent.getActivity(context, NOTIFICATION_ID,
        app.sabbaq.ui.AccessibilitySetup.accessibilitySettingsIntent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /**
     * Why accessibility went, for the administration: sys=1 the system list lost Sabbaq (a cleaner, a crash limit or
     * the driver), sys=0 enabled but unbound (the process was killed); with the maker and whether battery limits and
     * app hibernation still stand.
     */
    fun offDetail(context: Context, enabledInSystem: Boolean): String {
        val bat = runCatching { app.sabbaq.ui.PowerSetup.isBatteryUnrestricted(context) }.getOrDefault(false)
        val hib = runCatching { app.sabbaq.fleet.KeepAlive.hibernationOn(context) }.getOrDefault(false)
        val maker = android.os.Build.MANUFACTURER.orEmpty().lowercase().filter { it in 'a'..'z' }.take(12).ifEmpty { "x" }
        return "sys=${if (enabledInSystem) 0 else 1},mf=$maker,bat=${if (bat) 1 else 0},hib=${if (hib) 1 else 0}"
    }

    /** The quiet reminders while accessibility stays off: 30 minutes after the alert, then 2 hours after that; no more. */
    val REMIND_AFTER_MS = longArrayOf(30 * 60_000L, 2 * 60 * 60_000L)

    fun remindDue(lastAtMs: Long, nowMs: Long, sent: Int): Boolean =
        lastAtMs > 0L && sent in REMIND_AFTER_MS.indices && nowMs - lastAtMs >= REMIND_AFTER_MS[sent]

    /** An offer from the ride app reaches the phone while accessibility is off: when it matters, with its tone. */
    const val OFFER_ALERT_GAP_MS = 15 * 60_000L
    @Volatile private var offerAlertAtMs = 0L

    fun offerWhileOff(context: Context, nowMs: Long = android.os.SystemClock.elapsedRealtime()) {
        if (!app.sabbaq.Settings.monitoringWanted || accessibilityEnabled(context)) return
        if (offerAlertAtMs != 0L && nowMs - offerAlertAtMs < OFFER_ALERT_GAP_MS) return
        offerAlertAtMs = nowMs
        show(context)
    }

    fun cancel(context: Context) {
        runCatching { context.applicationContext.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
    }

    fun accessibilityEnabled(context: Context): Boolean {
        val expectedId = ComponentName(context, SabbaqA11yService::class.java).flattenToString()
        val manager = context.getSystemService(AccessibilityManager::class.java) ?: return true
        return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any { it.id == expectedId }
    }

    /** The alarm sounds again only after [TONE_MIN_GAP_MS]; a clock set back counts as due. */
    internal fun toneDue(lastAtMs: Long, nowMs: Long): Boolean = lastAtMs == 0L || nowMs < lastAtMs || nowMs - lastAtMs >= TONE_MIN_GAP_MS

    private fun playTone() {
        val now = System.currentTimeMillis()
        if (!toneDue(lastToneAtMs, now)) return
        lastToneAtMs = now
        val tone = runCatching { ToneGenerator(AudioManager.STREAM_ALARM, 100) }.getOrNull() ?: return
        // Released whatever the start did: a failed start no longer leaves the native player (audit A3-18).
        if (runCatching { tone.startTone(A11Y_LOST_TONE, TONE_MS) }.getOrDefault(false)) {
            Handler(Looper.getMainLooper()).postDelayed({ runCatching { tone.release() } }, 1500L)
        } else runCatching { tone.release() }
    }
}
