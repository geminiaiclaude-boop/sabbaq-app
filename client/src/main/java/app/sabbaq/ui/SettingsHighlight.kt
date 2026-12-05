package app.sabbaq.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings as AndroidSettings

/**
 * Every settings screen Sabbaq opens scrolls to Sabbaq's own row and highlights it where the phone's settings know how
 * (the same arguments the system uses for its search results). A screen that does not know them simply ignores them.
 */
internal object SettingsHighlight {
    fun mark(intent: Intent, key: String): Intent = intent
        .putExtra(":settings:fragment_args_key", key)
        .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", key) })

    fun forApp(context: Context, intent: Intent): Intent = mark(intent, context.packageName)

    /** Sabbaq's own notification page, for when Android stopped asking the driver. */
    fun notificationSettings(context: Context): Intent = Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(AndroidSettings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
