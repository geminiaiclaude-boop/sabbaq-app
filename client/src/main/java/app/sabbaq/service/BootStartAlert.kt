package app.sabbaq.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.sabbaq.LocaleManager
import app.sabbaq.Settings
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

    /** [why]: KeeperService.resumeOrWhy's answer for the refused start. */
    fun show(context: Context, why: String?) {
        TelemetryRepository.trace(TelemetryStage.PAUSED, "boot_start_refused", detail = why?.filter { it in 'a'..'z' || it == '_' }?.take(40)?.ifEmpty { null })
        val ar = LocaleManager.isArabic()
        val title = if (ar) "سبّاق لم يبدأ بعد إعادة التشغيل" else "Sabbaq did not start after the restart"
        val text = if (ar) "اضغط لتشغيل متابعة الطلبات." else "Tap to start order monitoring."
        KeeperService.createChannels(context)
        val start = PendingIntent.getActivity(context, NOTIFICATION_ID,
            Intent(context, MainActivity::class.java).setAction("app.sabbaq.action.START_MONITORING")
                .putExtra(app.sabbaq.fleet.FloatingBubble.EXTRA_ROUTE, PausedOfferReminder.ROUTE_START)
                .putExtra(PausedOfferReminder.EXTRA_START_TOKEN, PausedOfferReminder.issueStartToken())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, KeeperService.ALERT_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(app.sabbaq.R.drawable.ic_stat_sabbaq)
            .setColor(NotificationAccent.NAVY)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(start)
            .addAction(0, if (ar) "شغّل سبّاق" else "Start Sabbaq", start)
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification) }
    }

    /** Monitoring started: the alert has done its job. */
    fun cancel(context: Context) {
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
    }
}
