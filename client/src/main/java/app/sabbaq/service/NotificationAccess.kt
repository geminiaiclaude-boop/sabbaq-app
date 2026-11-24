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
