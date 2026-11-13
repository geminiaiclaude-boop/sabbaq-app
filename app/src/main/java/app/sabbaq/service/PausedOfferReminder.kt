package app.sabbaq.service

import app.sabbaq.notifications.NotificationAccent
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.app.NotificationCompat
import app.sabbaq.LocaleManager
import app.sabbaq.Settings
import app.sabbaq.core.TelemetryStage
import app.sabbaq.core.engine.PausedReminderPolicy
import app.sabbaq.telemetry.TelemetryRepository
import app.sabbaq.ui.MainActivity

/**
 * An offer appeared while monitoring was off: a reminder that offers are arriving and Sabbaq is stopped, the first
 * after a stop and then every hour while offers keep coming (PausedReminderPolicy). A driver's monitoring stayed off
 * for a night of offers with nothing telling them (2026-11-01), and for a day after a single reminder (2026-11-12).
 */
object PausedOfferReminder {
    /** Its own id: 1004 is the floating button's foreground notification, which this replaced (NotificationIdsTest). */
    private const val NOTIFICATION_ID = 1007
    /** MainActivity's route for the «شغّل سبّاق» action; the app in front may start the foreground service. */
    const val ROUTE_START = "start_monitoring"
    /** A one-time secret in the action's intent: MainActivity is exported, so another app could send the route. */
    const val EXTRA_START_TOKEN = "app.sabbaq.extra.START_TOKEN"

    /** True once for the token of the reminder now shown; the token is spent either way. */
    fun takeStartToken(token: String?): Boolean {
        val saved = Settings.reminderStartToken
        Settings.reminderStartToken = ""
        return !token.isNullOrEmpty() && saved.isNotEmpty() && token == saved
    }
    private val ACCEPT_WORDS = listOf("\u0642\u0628\u0648\u0644", "accept")
    @Volatile private var shownSinceStop = false
    @Volatile private var lastAtMs = 0L

    /** Monitoring runs again: the next stop may remind once more. */
    fun monitoringRunning() { shownSinceStop = false }

    /** A ride-app event blocked because monitoring is off. */
    fun onBlockedEvent(context: Context, source: AccessibilityNodeInfo?) {
        val now = SystemClock.elapsedRealtime()
        if (!PausedReminderPolicy.due(shownSinceStop, lastAtMs, now, Settings.subscriptionEndsAtMs, System.currentTimeMillis(), Settings.a11yDisclosureAccepted)) return
        if (source == null || !hasAcceptWord(source, 0)) return
        shownSinceStop = true
        lastAtMs = now
        TelemetryRepository.trace(TelemetryStage.PAUSED, "paused_offer_reminder")
        val ar = LocaleManager.isArabic()
        val title = if (ar) "وصلك عرض وسبّاق متوقف" else "An offer arrived and Sabbaq is stopped"
        val text = if (ar) "المتابعة متوقفة فلن يقبل سبّاق أي طلب. اضغط لفتح سبّاق وتشغيل المتابعة."
            else "Monitoring is off, so Sabbaq will not accept any order. Tap to open Sabbaq and start monitoring."
        KeeperService.createChannels(context)
        val open = PendingIntent.getActivity(context, NOTIFICATION_ID,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val start = PendingIntent.getActivity(context, NOTIFICATION_ID + 1,
            Intent(context, MainActivity::class.java).setAction("app.sabbaq.action.START_MONITORING")
                .putExtra(app.sabbaq.fleet.FloatingBubble.EXTRA_ROUTE, ROUTE_START)
                .putExtra(EXTRA_START_TOKEN, java.util.UUID.randomUUID().toString().also { Settings.reminderStartToken = it })
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, KeeperService.ALERT_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(app.sabbaq.R.drawable.ic_stat_sabbaq)
            .setColor(NotificationAccent.NAVY)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(0, if (ar) "شغّل سبّاق" else "Start Sabbaq", start)
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification) }
    }

    /** An accept control within depth 4, 8 children per node: an offer card, not a map or menu. */
    private fun hasAcceptWord(node: AccessibilityNodeInfo, depth: Int): Boolean {
        if (depth > 4) return false
        val label = (node.text?.toString() ?: node.contentDescription?.toString() ?: "").lowercase()
        if (label.isNotBlank() && ACCEPT_WORDS.any { it in label }) return true
        for (i in 0 until minOf(node.childCount, 8)) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            if (hasAcceptWord(child, depth + 1)) return true
        }
        return false
    }
}
