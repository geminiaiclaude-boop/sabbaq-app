package app.sabbaq.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.sabbaq.R

/**
 * Over a map whose tiles could not load (no city map and no network): says so, with a retry. Only the zone editor had
 * it; the read-only map stayed blank with no word.
 */
@Composable
fun BoxScope.MapFailedNotice(map: SabbaqMapState) {
    if (!map.loadFailed) return
    val context = LocalContext.current
    Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f), shape = MaterialTheme.shapes.medium,
        modifier = Modifier.align(Alignment.Center).padding(24.dp).testTag("map-failed")) {
        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.zp_map_failed), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { map.loadStyle(context, force = true) }) { Text(stringResource(R.string.zp_map_retry)) }
        }
    }
}
