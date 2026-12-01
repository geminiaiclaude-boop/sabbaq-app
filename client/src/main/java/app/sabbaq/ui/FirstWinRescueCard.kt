package app.sabbaq.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.sabbaq.R
import app.sabbaq.core.FirstWinRescue

/** The rescue card (audit 33-16) under the start circle, with the one place that fixes its cause. */
@Composable
internal fun FirstWinRescueCard(isActive: Boolean, onOpenFilters: () -> Unit, onOpenA11y: () -> Unit, onOpenNotifAccess: () -> Unit,
                                onOpenSupport: () -> Unit, modifier: Modifier = Modifier) {
    if (!isActive) return
    val context = LocalContext.current
    val cause = remember {
        val started = app.sabbaq.Settings.lastMonitoringStartedAtMs
        val today = app.sabbaq.stats.OfferStatsStore.today()
        val unconfirmed = runCatching {
            val since = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            app.sabbaq.stats.OfferDecisionLogStore.snapshot().count {
                it.timestampEpochMs >= since && it.outcome == app.sabbaq.stats.DecisionLogOutcome.CONFIRMATION_TIMEOUT
            }
        }.getOrDefault(0)
        val presence = runCatching { SupportedPlatforms.presence(context) }.getOrDefault(emptyMap())
        val target = app.sabbaq.Settings.engineConfig.targetApp
        FirstWinRescue.cause(FirstWinRescue.Inputs(
            monitoringMs = if (started > 0) System.currentTimeMillis() - started else 0L,
            acceptedToday = today?.acceptedOffers ?: 0L, seenToday = today?.visibleOffers ?: 0L,
            matchedToday = today?.matchedOffers ?: 0L, rejectedToday = today?.rejectedOffers ?: 0L,
            unconfirmedToday = unconfirmed,
            rideAppInstalled = presence.values.any { it == SupportedPlatforms.Presence.READABLE },
            otherTappers = app.sabbaq.service.CoexistenceAdvisor.contending(context),
            notificationAccessMissing = app.sabbaq.service.NotificationAccess.needed(target) && !app.sabbaq.service.NotificationAccess.isGranted(context),
        ))
    } ?: return
    val (body, action, open) = when (cause) {
        FirstWinRescue.Cause.NO_RIDE_APP -> Triple(R.string.rescue_no_app, R.string.platform_get_app, {
            // The first supported ride app's store page, as the «المنصات المدعومة» tile opens it (32-09).
            SupportedPlatforms.all.firstOrNull()?.packages?.firstOrNull()?.let { pkg ->
                runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse("https://play.google.com/store/apps/details?id=$pkg")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            Unit
        })
        FirstWinRescue.Cause.OTHER_TAPPER -> Triple(R.string.rescue_other_tapper, R.string.diag_action_a11y, onOpenA11y)
        FirstWinRescue.Cause.CONDITIONS_TOO_STRICT -> Triple(R.string.rescue_strict, R.string.diag_action_conditions, onOpenFilters)
        FirstWinRescue.Cause.TAPS_UNCONFIRMED -> Triple(R.string.rescue_unconfirmed, R.string.odl_report_support, onOpenSupport)
        FirstWinRescue.Cause.NOTIFICATION_ACCESS -> Triple(R.string.rescue_notif, R.string.diag_action_a11y, onOpenNotifAccess)
    }
    SabbaqCard(title = stringResource(R.string.rescue_title), modifier = modifier.testTag("rescue-card")) {
        Column {
            Text(stringResource(body), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = open, modifier = Modifier.heightIn(min = 48.dp).testTag("rescue-fix")) { Text(stringResource(action)) }
        }
    }
}
