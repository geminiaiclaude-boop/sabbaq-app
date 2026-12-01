package app.sabbaq.service

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.pm.ApplicationInfo
import android.view.accessibility.AccessibilityManager
import app.sabbaq.core.engine.AcceptLatencyMeter
import app.sabbaq.core.engine.CoexistencePolicy
import app.sabbaq.core.engine.RideApps

/**
 * How many other tapping accessibility services are on (audit 33-06), read off the accept path (on screen open), and
 * the tap speed measured on this phone. Counts only: no package name leaves this object.
 */
object CoexistenceAdvisor {
    val speed = AcceptLatencyMeter()

    fun contending(context: Context): Int = runCatching {
        val am = context.getSystemService(AccessibilityManager::class.java) ?: return 0
        val services = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).mapNotNull { info ->
            val si = info.resolveInfo?.serviceInfo ?: return@mapNotNull null
            val flags = si.applicationInfo?.flags ?: 0
            CoexistencePolicy.Service(
                pkg = si.packageName,
                system = flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
                tool = android.os.Build.VERSION.SDK_INT >= 31 && info.isAccessibilityTool,
                gestures = info.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES != 0,
                watched = info.packageNames?.toSet(),
            )
        }
        val watched = RideApps.packages(app.sabbaq.Settings.engineConfig.targetApp, context.packageName).toSet()
        CoexistencePolicy.contending(services, context.packageName, watched)
    }.getOrDefault(0)
}
