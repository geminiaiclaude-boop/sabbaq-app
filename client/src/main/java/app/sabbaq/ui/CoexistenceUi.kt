package app.sabbaq.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.sabbaq.R
import app.sabbaq.service.CoexistenceAdvisor

/**
 * Another tapping service on (audit 33-06): a calm, neutral line in «هل سبّاق يعمل؟» with the accessibility settings;
 * read when the screen comes back, never on the accept path.
 */
@Composable
internal fun CoexistenceNotice(onOpenA11y: () -> Unit) {
    val context = LocalContext.current
    var count by remember { mutableStateOf(CoexistenceAdvisor.contending(context)) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { count = CoexistenceAdvisor.contending(context) }
    if (count <= 0) return
    Column {
        Text(stringResource(R.string.coex_notice, count), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
        TextButton(onClick = onOpenA11y, modifier = Modifier.heightIn(min = 48.dp).testTag("coex-open")) { Text(stringResource(R.string.diag_action_a11y)) }
    }
}

/** «⚡ سرعة سبّاق على جوالك: N م.ث» from the last taps; nothing before three taps. */
@Composable
internal fun AcceptSpeedBadge(modifier: Modifier = Modifier) {
    val median = remember(rememberResumeTick()) { CoexistenceAdvisor.speed.medianMs() } ?: return
    Text(stringResource(R.string.speed_badge, median.toInt()), style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary, modifier = modifier.testTag("speed-badge"))
}
