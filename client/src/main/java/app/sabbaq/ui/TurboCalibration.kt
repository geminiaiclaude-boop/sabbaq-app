package app.sabbaq.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
import app.sabbaq.core.engine.RideApp
import app.sabbaq.fleet.FloatingBubble
import app.sabbaq.fleet.LiveCalibrationOverlay

/**
 * Turbo's point set on each ride app's real screen (audit 31-03): the button opens the app with a crosshair to drag onto
 * its accept button. A calibrated app shows a check; the shared X/Y above stays for an app not calibrated.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TurboCalibration(keyPrefix: String) {
    val context = LocalContext.current
    var needOverlay by remember { mutableStateOf(false) }
    // Read again on return from the ride app, where the point was just saved.
    var points by remember { mutableStateOf(app.sabbaq.Settings.engineConfig.turboPoints) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        points = app.sabbaq.Settings.engineConfig.turboPoints
    }
    Column {
        Text(stringResource(R.string.afe_turbo_calibrate_hint), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RideApp.entries.forEach { app ->
                val done = points[app.name.lowercase()]?.size == 2
                val name = when (app) {
                    RideApp.JEENY -> stringResource(R.string.afe_target_jeeny)
                    RideApp.BOLT -> stringResource(R.string.afe_target_bolt)
                    RideApp.PETRA -> stringResource(R.string.afe_target_petra)
                }
                OutlinedButton(
                    onClick = { needOverlay = !LiveCalibrationOverlay.start(context, app) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag(keyPrefix + "turbo-calibrate-" + app.name.lowercase()),
                ) { Text(if (done) stringResource(R.string.afe_turbo_calibrated, name) else stringResource(R.string.afe_turbo_calibrate, name)) }
            }
        }
        if (needOverlay) {
            Text(stringResource(R.string.afe_turbo_calibrate_overlay), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { FloatingBubble.openPermission(context) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.afe_turbo_calibrate_overlay_open))
            }
        }
    }
}
