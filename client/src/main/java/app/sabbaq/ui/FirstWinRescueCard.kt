package app.sabbaq.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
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
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // Read again every minute (Gemini 279 #276: read once, the card never came at the 20th minute with the page open).
    val tick by androidx.compose.runtime.produceState(0) { while (true) { kotlinx.coroutines.delay(60_000L); value = value + 1 } }
    var hiddenAt by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    var undo by remember { androidx.compose.runtime.mutableStateOf<app.sabbaq.core.engine.EngineConfig?>(null) }
    val cause = androidx.compose.runtime.produceState<FirstWinRescue.Cause?>(null, tick, hiddenAt) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.sabbaq.service.FirstWinRescueCheck.cause(context) }
    }.value
    undo?.let { before ->
        // The conditions loosened by the card, and the way back to the driver's own.
        TextButton(onClick = { scope.launch { if (app.sabbaq.Settings.saveEngineConfig(before)) undo = null } },
            modifier = modifier.heightIn(min = 48.dp).testTag("rescue-undo")) { Text(stringResource(R.string.rescue_undo)) }
    }
    if (cause == null) return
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
            // One tap loosens the conditions a step, with the way back (Gemini 279 #276).
            if (cause == FirstWinRescue.Cause.CONDITIONS_TOO_STRICT) TextButton(onClick = {
                val before = app.sabbaq.Settings.engineConfig
                scope.launch { if (app.sabbaq.Settings.saveEngineConfig(FirstWinRescue.relaxed(before))) undo = before }
            }, modifier = Modifier.heightIn(min = 48.dp).testTag("rescue-relax")) { Text(stringResource(R.string.rescue_relax)) }
            // Closed by the driver: away six hours, the notification too.
            TextButton(onClick = { app.sabbaq.service.FirstWinRescueCheck.dismiss(context); hiddenAt = System.currentTimeMillis() },
                modifier = Modifier.heightIn(min = 48.dp).testTag("rescue-hide")) { Text(stringResource(R.string.rescue_hide)) }
        }
    }
}
