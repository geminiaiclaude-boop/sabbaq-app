package app.sabbaq.ui

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as AndroidSettings

/**
 * What Android and phone makers need before an app may keep running in the background:
 * an exemption from battery optimization (otherwise Doze and app standby pause it) and, on
 * some brands, an extra "auto-start" switch without which the app is not restarted after a
 * reboot. Each check returns live state; each action opens the exact system screen.
 */
internal object PowerSetup {
    fun isBatteryUnrestricted(context: Context): Boolean = runCatching {
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        power.isIgnoringBatteryOptimizations(context.packageName)
    }.getOrDefault(true)

    /**
     * Asks Android directly (one tap: «سماح»).
     */
    @SuppressLint("BatteryLife")
    fun batteryIntent(context: Context): Intent =
        Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))

    /** Whether this phone can be asked for the battery exemption at all (some builds ship without the screen). */
    fun batteryAvailable(context: Context): Boolean = isBatteryUnrestricted(context) ||
        runCatching { batteryIntent(context).resolveActivity(context.packageManager) != null }.getOrDefault(false)

    /** Whether one of the makers' auto-start screens is on this phone; the app info page does not count. */
    fun autostartAvailable(context: Context): Boolean = AUTOSTART_SCREENS.any { component ->
        runCatching { Intent().setComponent(component).resolveActivity(context.packageManager) != null }.getOrDefault(false)
    }

    /** Brands known to block background restarts unless their own auto-start switch is on. */
    fun needsAutostart(manufacturer: String = Build.MANUFACTURER): Boolean =
        manufacturer.lowercase() in AUTOSTART_BRANDS

    /** The brand's auto-start screen, or the app's own settings page when none is found. */
    fun autostartIntent(context: Context): Intent {
        val pm = context.packageManager
        return AUTOSTART_SCREENS
            .map { Intent().setComponent(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            .firstOrNull { runCatching { it.resolveActivity(pm) != null }.getOrDefault(false) }
            ?: appDetailsIntent(context)
    }

    /**
     * Opens [primary], else the app's own settings page; false when neither opened, so the caller says where to go
     * by hand. Every «open, else app details» used to drop that last failure silently.
     */
    fun open(context: Context, primary: () -> Intent): Boolean =
        open({ context.startActivity(it) }, primary, { appDetailsIntent(context) })

    internal fun <I> open(start: (I) -> Unit, primary: () -> I, fallback: () -> I): Boolean =
        runCatching { start(primary()); true }.getOrElse { runCatching { start(fallback()); true }.getOrDefault(false) }

    /**
     * The auto-start screen. A resolved maker component can still refuse with SecurityException (not exported); the
     * switch was then marked confirmed although nothing opened. True only when a screen opened.
     */
    fun openAutostart(context: Context): Boolean = open(context) { autostartIntent(context) }

    fun appDetailsIntent(context: Context): Intent =
        SettingsHighlight.forApp(context, Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))

    // Samsung has no auto-start setting: «بدون قيود» in its battery settings keeps Sabbaq running, a step of its own.
    // Listed here, the step opened the app info page with nothing to do on it and counted as done (owner, 2026-12-06).
    private val AUTOSTART_BRANDS = setOf(
        "xiaomi", "redmi", "poco", "huawei", "honor", "oppo", "realme", "oneplus",
        "vivo", "iqoo", "asus", "meizu", "letv", "tecno", "infinix", "itel",
    )

    private val AUTOSTART_SCREENS by lazy { listOf(
        ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
        ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
        ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
        ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
        ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
        ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
        ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
        ComponentName("com.asus.mobilemanager", "com.asus.mobilemanager.autostart.AutoStartActivity"),
        ComponentName("com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity"),
        ComponentName("com.letv.android.letvsafe", "com.letv.android.letvsafe.AutobootManageActivity"),
        ComponentName("com.transsion.phonemaster", "com.cyin.himgr.autostart.AutoStartActivity"),
        // Battery screens the reference engine also queries (MIUI, Samsung, OnePlus, ColorOS, vivo).
        ComponentName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"),
        ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
        ComponentName("com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity"),
        ComponentName("com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"),
    ) }
}
