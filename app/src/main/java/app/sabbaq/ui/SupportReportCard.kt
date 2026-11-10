package app.sabbaq.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.core.app.NotificationManagerCompat
import app.sabbaq.BuildConfig
import app.sabbaq.R
import app.sabbaq.Settings
import app.sabbaq.core.engine.SupportReport
import app.sabbaq.fleet.EnginePolicyRepository
import app.sabbaq.fleet.FloatingBubble
import app.sabbaq.network.SupabaseClient
import app.sabbaq.service.RuntimeStatusRepository
import app.sabbaq.service.SabbaqA11yService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One button: the phone's state on the clipboard, for the driver to paste to support. */
@Composable
internal fun SupportReportCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val copied = stringResource(R.string.support_report_copied)
    SabbaqCard(style = SabbaqCardStyle.Muted, title = stringResource(R.string.support_report_title), subtitle = stringResource(R.string.support_report_sub), icon = Icons.Outlined.ContentCopy, modifier = modifier) {
        OutlinedButton(onClick = {
            val report = SupportReport.build(facts(context))
            runCatching {
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Sabbaq support report", report))
                Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
            }
        }, modifier = Modifier.fillMaxWidth().testTag("support-report-copy")) {
            Text(stringResource(R.string.support_report_copy))
        }
    }
}

private fun facts(context: Context): SupportReport.Facts {
    val config = Settings.engineConfig
    val status = RuntimeStatusRepository.snapshot.value
    val now = SystemClock.elapsedRealtime()
    fun ago(at: Long?) = at?.let { "${((now - it).coerceAtLeast(0L)) / 1000}s" }
    return SupportReport.Facts(
        appVersion = BuildConfig.VERSION_NAME,
        device = Build.MANUFACTURER + " " + Build.MODEL,
        android = Build.VERSION.RELEASE + " (" + Build.VERSION.SDK_INT + ")",
        family = DeviceSetupUi.family,
        account = SupabaseClient.accountId(),
        subscription = SupabaseClient.subscriptionSnapshot()?.state?.name?.lowercase() ?: "unknown",
        monitoringWanted = Settings.monitoringWanted,
        accessibilityEnabled = runCatching {
            val id = context.packageName
            context.getSystemService(AccessibilityManager::class.java)?.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                ?.any { it.resolveInfo?.serviceInfo?.packageName == id } ?: false
        }.getOrDefault(false),
        serviceRunning = SabbaqA11yService.instance != null,
        batteryUnrestricted = PowerSetup.isBatteryUnrestricted(context),
        notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled(),
        floatingAllowed = FloatingBubble.permitted(context),
        pendingSetup = DeviceSetupUi.pendingKeys(),
        targetApps = config.targetApp.name,
        installedRideApps = listOf("jeeny" to "me.com.easytaxista", "bolt" to "ee.mtakso.driver", "petra" to "com.PetraRide_Captain", "petra" to "com.petraride_captain")
            .filter { (_, pkg) -> runCatching { context.packageManager.getLaunchIntentForPackage(pkg) != null }.getOrDefault(false) }.map { it.first }.distinct(),
        policyVersion = "ep" + EnginePolicyRepository.policy().version,
        anyCondition = config.anyFilterActive,
        tripMode = config.tripModeEnabled,
        autoOpenMaps = config.autoOpenMaps,
        lastEventAgo = ago(status.lastEventMs),
        lastOfferAgo = ago(status.lastOfferMs),
        lastClickAgo = ago(status.lastClickMs),
        lastGateReason = status.pausedReason,
        lastMissReason = status.diagnostics.lastOrNull()?.let { it.stage.name.lowercase() + ":" + it.reason },
        generatedAt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date()),
    )
}
