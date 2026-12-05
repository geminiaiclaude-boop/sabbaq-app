package app.sabbaq.service

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.provider.Settings as AndroidSettings
import androidx.core.app.NotificationManagerCompat

/**
 * The «notification access» permission the ride-app offer path needs ([SabbaqNotificationService]):
 * whether the driver granted it, the settings screen to grant it, and the text lines of one
 * notification. Reading other apps' notifications is new data; the privacy policy covers it.
 */
object NotificationAccess {
    /** True when the driver gave Sabbaq notification access and the listener can read notifications. */
    fun isGranted(context: Context): Boolean = runCatching {
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    }.getOrDefault(false)

    /** Whether the driver works on Jeeny, the only ride app whose offers the notification path takes. */
    fun needed(target: app.sabbaq.core.engine.TargetApp): Boolean =
        target == app.sabbaq.core.engine.TargetApp.JEENY || target == app.sabbaq.core.engine.TargetApp.BOTH

    /**
     * An offer Sabbaq could not see (locked screen, another app in front) was just taken by hand: 87 such offers in 14
     * days (fleet 2026-11-21..12-04). Jeeny's notification is the only way to take them, so a driver on Jeeny without
     * notification access is told at once, with the switch one tap away; once a day at most, never when granted.
     */
    fun remindAfterLoss(context: Context) {
        if (!needed(app.sabbaq.Settings.engineConfig.targetApp) || isGranted(context)) return
        // No notification can be shown without the permission (Android 13+): nothing is counted as sent then.
        if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(context,
                android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val prefs = context.getSharedPreferences("notification_access", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("loss_reminded_at", 0L) in 0 until 24 * 60 * 60_000L) return
        prefs.edit().putLong("loss_reminded_at", now).apply()
        val ar = app.sabbaq.LocaleManager.isArabic()
        val title = if (ar) "فاتك عرض والشاشة مقفلة أو في تطبيق آخر" else "You missed an offer on a locked screen or another app"
        val body = if (ar) "فعّل «الوصول إلى الإشعارات» لسبّاق ليقبل عروض جيني من إشعارها ولو كانت الشاشة مطفأة."
            else "Turn on «notification access» for Sabbaq so it accepts Jeeny's offers from their notification, even with the screen off."
        val component = android.content.ComponentName(context, SabbaqNotificationService::class.java)
        val intent = if (android.os.Build.VERSION.SDK_INT >= 30)
            Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(AndroidSettings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component.flattenToString())
        else Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        val pending = android.app.PendingIntent.getActivity(context, 1012, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        val n = androidx.core.app.NotificationCompat.Builder(context, "sabbaq_engine_alerts")
            .setSmallIcon(app.sabbaq.R.drawable.ic_stat_sabbaq)
            .setContentTitle(title).setContentText(body)
            .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pending).setAutoCancel(true).build()
        runCatching { context.getSystemService(android.app.NotificationManager::class.java)?.notify(1012, n) }
        runCatching { app.sabbaq.telemetry.TelemetryRepository.trace(app.sabbaq.core.TelemetryStage.PAUSED, "notif_access_reminded") }
    }

    /**
     * Opens the system screen where the driver turns notification access on: Sabbaq's own switch on Android 11+, else
     * the list with Sabbaq's row highlighted where the phone supports it. False when no screen could be opened.
     */
    fun open(context: Context): Boolean {
        val component = android.content.ComponentName(context, SabbaqNotificationService::class.java)
        val detail = if (android.os.Build.VERSION.SDK_INT >= 30)
            Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(AndroidSettings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component.flattenToString())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) else null
        val list = app.sabbaq.ui.SettingsHighlight.mark(
            Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), component.flattenToString())
        return listOfNotNull(detail, list).any { runCatching { context.startActivity(it) }.isSuccess }
    }

    /**
     * The readable text of one notification, longest body first: the title (service type and the time to the customer),
     * the content text (the fare), the big text and sub text, and any inbox lines. Blank and duplicate lines are dropped.
     */
    fun lines(notification: Notification): List<String> {
        val e = notification.extras ?: return emptyList()
        val out = ArrayList<String>(6)
        fun add(cs: CharSequence?) { cs?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let(out::add) }
        add(e.getCharSequence(Notification.EXTRA_TITLE))
        add(e.getCharSequence(Notification.EXTRA_TEXT))
        add(e.getCharSequence(Notification.EXTRA_BIG_TEXT))
        add(e.getCharSequence(Notification.EXTRA_SUB_TEXT))
        add(e.getCharSequence(Notification.EXTRA_SUMMARY_TEXT))
        e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.forEach(::add)
        return out.distinct()
    }
}
