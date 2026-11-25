package app.sabbaq.telemetry

import app.sabbaq.core.StandbyBucket
import app.sabbaq.network.LicenseState
import app.sabbaq.fleet.FleetRepository
import app.sabbaq.fleet.KeepAlive
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import app.sabbaq.Settings
import app.sabbaq.core.DeviceHealth
import app.sabbaq.network.SupabaseClient
import app.sabbaq.service.SabbaqA11yService

/**
 * Reads the device-side preconditions for accepting offers: permissions, system restrictions,
 * account state and whether the ride app is installed. Booleans only; nothing identifying.
 */
internal object DeviceHealthProbe {
    fun read(
        context: Context,
        serviceConnected: Boolean,
        targetInstalled: Boolean,
        targetInOtherProfile: Boolean = false,
        targetUnknownPackage: Boolean = false,
    ): DeviceHealth {
        val app = context.applicationContext
        return DeviceHealth(
            accessibilityEnabled = runCatching { accessibilityEnabled(app) }.getOrDefault(false),
            serviceConnected = serviceConnected,
            // What the tap gate itself reads (SnipingGate): isActive drops while the keeper waits for the
            // network or restores the licence, though offers are still taken, and showed a working driver as stopped.
            monitoringActive = Settings.monitoringWanted,
            disclosureAccepted = Settings.a11yDisclosureAccepted,
            signedIn = runCatching { SupabaseClient.hasSavedSession() }.getOrDefault(false),
            // What the accept gate itself checks: the saved subscription end date (the server's
            // answer lives in memory only and is empty after every process restart).
            licenseValid = Settings.subscriptionEndsAtMs > System.currentTimeMillis() ||
                runCatching { SupabaseClient.hasValidLicense() }.getOrDefault(false),
            // An explicit refusal by the server (not a lease that lapsed offline) names the licence before the network.
            licenseRevoked = runCatching { SupabaseClient.subscriptionSnapshot()?.state }.getOrNull()?.let {
                it == LicenseState.BANNED || it == LicenseState.REJECTED ||
                    it == LicenseState.EXPIRED || it == LicenseState.DEVICE_MISMATCH ||
                    it == LicenseState.UNREGISTERED
            } == true,
            targetInstalled = targetInstalled,
            targetInOtherProfile = targetInOtherProfile,
            targetUnknownPackage = targetUnknownPackage,
            batteryUnrestricted = runCatching {
                (app.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(app.packageName)
            }.getOrDefault(false),
            backgroundRestricted = runCatching {
                Build.VERSION.SDK_INT >= 28 && (app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).isBackgroundRestricted
            }.getOrDefault(false),
            notificationsEnabled = runCatching {
                (app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).areNotificationsEnabled()
            }.getOrDefault(false),
            powerSaveMode = runCatching {
                (app.getSystemService(Context.POWER_SERVICE) as PowerManager).isPowerSaveMode
            }.getOrDefault(false),
            networkAvailable = runCatching { networkAvailable(app) }.getOrDefault(false),
            hibernationOn = KeepAlive.hibernationOn(app),
            standbyRestricted = StandbyBucket.atRisk(KeepAlive.standbyBucket(app)),
            updateRequired = FleetRepository.updateRequired(),
        )
    }

    /**
     * Sabbaq's accessibility service is switched on in the system settings; the engine reads nothing without it. The one
     * check for the whole app (audit M-13: three copies disagreed): the system's list of enabled services, which follows
     * the master switch; without the manager, the settings line and the master switch both.
     */
    fun accessibilityEnabled(context: Context): Boolean {
        val component = ComponentName(context, SabbaqA11yService::class.java)
        context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)?.let { manager ->
            runCatching {
                manager.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                    .any { it.id == component.flattenToString() || it.id == component.flattenToShortString() }
            }.getOrNull()?.let { return it }
        }
        val master = runCatching { AndroidSettings.Secure.getInt(context.contentResolver, AndroidSettings.Secure.ACCESSIBILITY_ENABLED, 0) }.getOrDefault(0)
        if (master != 1) return false
        val enabled = AndroidSettings.Secure.getString(context.contentResolver, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val names = setOf(component.flattenToString(), component.flattenToShortString())
        return enabled.split(':').any { it.trim() in names }
    }

    private fun networkAvailable(context: Context): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
