package app.sabbaq.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.sabbaq.LocaleManager
import app.sabbaq.core.TelemetryStage
import app.sabbaq.notifications.NotificationAccent
import app.sabbaq.telemetry.TelemetryRepository
import app.sabbaq.ui.MainActivity

/**
 * Android refused to start monitoring after the phone restarted (BootReceiver). The reference opens the app then, but
 * Android 10+ blocks that start without the overlay permission and nothing told the driver: a high-priority alert
 * whose «شغّل سبّاق» starts monitoring with the same one-time token as the paused-offer reminder.
 */
object BootStartAlert {
    /** Its own id (NotificationIdsTest). */
    const val NOTIFICATION_ID = 1094

    /**
     * The watchdog (every 15 minutes) found monitoring wanted, not running, and Android refused to start it from the
     * background (audit F-03: refused without a word, the driver unprotected and unaware). The same alert, at most once
     * a day; the refusal itself is traced every time.
     */
    fun showForWatchdog(context: Context, why: String) {
        TelemetryRepository.trace(TelemetryStage.PAUSED, "watchdog_start_refused", detail = why.filter { it in 'a'..'z' || it == '_' }.take(40).ifEmpty { null })
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val last = prefs.getLong(KEY_WATCHDOG_AT, 0L)
        if (last != 0L && now - last in 0 until DAY_MS) return
        prefs.edit().putLong(KEY_WATCHDOG_AT, now).apply()
        post(context, why, afterRestart = false)
    }

    /** [why]: KeeperService.resumeOrWhy's answer for the refused start. */
    fun show(context: Context, why: String?) {
        TelemetryRepository.trace(TelemetryStage.PAUSED, "boot_start_refused", detail = why?.filter { it in 'a'..'z' || it == '_' }?.take(40)?.ifEmpty { null })
        post(context, why, afterRestart = true)
    }

    private fun post(context: Context, why: String?, afterRestart: Boolean) {
        val ar = LocaleManager.isArabic()
        val title = when {
            afterRestart -> if (ar) "سبّاق لم يبدأ بعد إعادة التشغيل" else "Sabbaq did not start after the restart"
            else -> if (ar) "متابعة الطلبات متوقفة" else "Order monitoring is stopped"
        }
        // What the tap leads to, said as it is (audit F-03: «tap to start» over a missing sign-in or consent).
        val text = when (why) {
            "no_session" -> if (ar) "اضغط وسجّل الدخول ليعود سبّاق إلى متابعة الطلبات." else "Tap and sign in so Sabbaq monitors orders again."
            "no_disclosure" -> if (ar) "اضغط ووافق على إفصاح إمكانية الوصول ليعود سبّاق." else "Tap and accept the accessibility disclosure so Sabbaq resumes."
            else -> if (ar) "اضغط لتشغيل متابعة الطلبات." else "Tap to start order monitoring."
        }
        KeeperService.createChannels(context)
        // A missing sign-in or consent cannot be started past (Gemini 279 #59): the app opens where the driver does it,
        // with no start route and no one-time start token.
        val canStart = !needsTheApp(why)
        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (canStart) open.setAction("app.sabbaq.action.START_MONITORING")
            .putExtra(app.sabbaq.fleet.FloatingBubble.EXTRA_ROUTE, PausedOfferReminder.ROUTE_START)
            .putExtra(PausedOfferReminder.EXTRA_START_TOKEN, PausedOfferReminder.issueStartToken())
        val start = PendingIntent.getActivity(context, NOTIFICATION_ID, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, KeeperService.ALERT_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(app.sabbaq.R.drawable.ic_stat_sabbaq)
            .setColor(NotificationAccent.NAVY)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(start)
            .addAction(0, if (!canStart) (if (ar) "افتح سبّاق" else "Open Sabbaq") else if (ar) "شغّل سبّاق" else "Start Sabbaq", start)
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification) }
    }

    /** A refusal the driver must fix in the app (sign in, the disclosure): no start from the notification. */
    internal fun needsTheApp(why: String?): Boolean = why == "no_session" || why == "no_disclosure"

    private const val PREFS = "boot_start_alert"
    private const val KEY_WATCHDOG_AT = "watchdog_alert_at"
    private const val DAY_MS = 24 * 60 * 60_000L

    /** Monitoring started: the alert has done its job. */
    fun cancel(context: Context) {
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
    }
}
