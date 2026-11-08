package app.sabbaq.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * System-level routing for the accessibility setup flow.
 *
 * Android 13+ applies Restricted Settings to sensitive services, including
 * accessibility services, when an app was installed outside Google Play.
 */
object AccessibilitySetup {
    private const val GOOGLE_PLAY_INSTALLER = "com.android.vending"

    fun requiresRestrictedSettingsGuidance(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !isGooglePlayInstallation(context)

    fun isGooglePlayInstallation(context: Context): Boolean {
        val packageManager = context.packageManager
        val installer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                packageManager.getInstallSourceInfo(context.packageName).installingPackageName
            }.getOrNull()
        } else {
            @Suppress("DEPRECATION")
            runCatching { packageManager.getInstallerPackageName(context.packageName) }.getOrNull()
        }
        return isGooglePlayInstaller(installer)
    }

    internal fun isGooglePlayInstaller(installerPackageName: String?): Boolean =
        installerPackageName == GOOGLE_PLAY_INSTALLER

    fun appDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
        }

    /**
     * Accessibility settings scrolled to Sabbaq's row and highlighted. Samsung lists downloaded services in a sub-menu
     * of their own, opened directly when the phone has it, so the driver does not hunt for it.
     */
    fun accessibilitySettingsIntent(context: Context): Intent {
        // Only the phone's own settings may answer: another app declaring this action must never open instead.
        @Suppress("DEPRECATION")
        val owner = runCatching {
            context.packageManager.resolveActivity(Intent("com.samsung.accessibility.installed_service"), 0)?.activityInfo
        }.getOrNull()?.takeIf { it.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0 }
        val intent = if (owner != null) Intent("com.samsung.accessibility.installed_service").setClassName(owner.packageName, owner.name)
            else Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        val key = context.packageName + "/" + app.sabbaq.service.SabbaqA11yService::class.java.name
        return intent.putExtra(":settings:fragment_args_key", key)
            .putExtra(":settings:show_fragment_args", android.os.Bundle().apply { putString(":settings:fragment_args_key", key) })
    }
}
