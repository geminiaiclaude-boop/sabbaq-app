package app.sabbaq.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.R
import app.sabbaq.Settings
import app.sabbaq.roadalerts.RoadAlert
import app.sabbaq.roadalerts.RoadAlerts
import kotlinx.coroutines.launch

/**
 * «تنبيهات الطريق» (audit 31-10): the switch and the distance, the reports near the driver with «still there» / «gone»,
 * the driver's own reports, and a new report (police or a checkpoint, where the driver is now).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoadAlertsPage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var on by remember { mutableStateOf(Settings.roadAlertsOn) }
    var km by remember { mutableStateOf(Settings.roadAlertsDistanceKm) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf(0) }
    val nearby by RoadAlerts.nearby.collectAsState()
    val mine by RoadAlerts.mine.collectAsState()
    val failed = stringResource(R.string.ra_failed)
    val noCity = stringResource(R.string.ra_no_city)
    LaunchedEffect(on) { if (on) { RoadAlerts.refresh(context, alert = false); RoadAlerts.loadMine() } }

    SabbaqCard(title = stringResource(R.string.settings_road_alerts), subtitle = stringResource(R.string.ra_intro)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(R.string.ra_switch), modifier = Modifier.weight(1f))
            Switch(checked = on, enabled = !busy, modifier = Modifier.testTag("ra-switch"), onCheckedChange = { want ->
                busy = true
                scope.launch {
                    val ok = RoadAlerts.setOn(context, want, km)
                    if (ok) on = want else message = if (want && RoadAlerts.city(context) == null) noCity else failed
                    busy = false
                }
            })
        }
        Text(stringResource(R.string.ra_distance), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RoadAlerts.DISTANCES_KM.forEach { d ->
                SabbaqChip(selected = km == d, onClick = { km = d; Settings.roadAlertsDistanceKm = d },
                    label = { Text(stringResource(R.string.ra_km, d)) }, modifier = Modifier.heightIn(min = 48.dp).testTag("ra-km-$d"))
            }
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
    if (!on) return

    SabbaqCard {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SabbaqChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text(stringResource(R.string.ra_tab_nearby)) }, modifier = Modifier.heightIn(min = 48.dp))
            SabbaqChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text(stringResource(R.string.ra_tab_mine)) }, modifier = Modifier.heightIn(min = 48.dp))
        }
        Button(onClick = { adding = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("ra-add")) {
            Text(stringResource(R.string.ra_add))
        }
        val list = if (tab == 0) nearby else mine
        if (list.isEmpty()) Text(stringResource(if (tab == 0) R.string.ra_none_nearby else R.string.ra_none_mine), style = MaterialTheme.typography.bodyMedium)
        list.forEachIndexed { i, a ->
            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            RoadAlertRow(a, onVote = { v -> scope.launch { if (!RoadAlerts.vote(context, a.id, v)) message = failed } },
                onDelete = { scope.launch { if (!RoadAlerts.delete(a.id)) message = failed } })
        }
    }
    if (adding) AddRoadAlertDialog(onDismiss = { adding = false }) { category, place, note ->
        scope.launch {
            val ok = RoadAlerts.create(context, category, place, note)
            message = if (ok) null else failed
            adding = false
        }
    }
}

@Composable
private fun RoadAlertRow(a: RoadAlert, onVote: (String) -> Unit, onDelete: () -> Unit) {
    val ar = LocaleManager.isArabic()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(RoadAlerts.label(a.category, ar) + (a.placeName?.let { " · $it" } ?: ""), style = MaterialTheme.typography.titleSmall)
        if (a.byAdmin) Text(stringResource(R.string.ra_by_admin), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        a.note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        Text(when {
            !a.active -> stringResource(R.string.ra_closed)
            else -> stringResource(R.string.ra_votes, a.stillThere, a.gone)
        }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (a.mine) {
                if (a.active) OutlinedButton(onClick = onDelete, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ra_delete)) }
            } else if (a.active) {
                OutlinedButton(onClick = { onVote("still_there") }, enabled = a.myVote != "still_there", modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.ra_still))
                }
                OutlinedButton(onClick = { onVote("gone") }, enabled = a.myVote != "gone", modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.ra_gone))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddRoadAlertDialog(onDismiss: () -> Unit, onSend: (String, String?, String?) -> Unit) {
    var category by remember { mutableStateOf("police") }
    var place by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ra_add)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SabbaqChip(selected = category == "police", onClick = { category = "police" }, label = { Text(stringResource(R.string.ra_police)) }, modifier = Modifier.heightIn(min = 48.dp))
                    SabbaqChip(selected = category == "checkpoint", onClick = { category = "checkpoint" }, label = { Text(stringResource(R.string.ra_checkpoint)) }, modifier = Modifier.heightIn(min = 48.dp))
                }
                OutlinedTextField(value = place, onValueChange = { place = it.take(80) }, singleLine = true,
                    label = { Text(stringResource(R.string.ra_place)) }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = note, onValueChange = { note = it.take(140) },
                    label = { Text(stringResource(R.string.ra_note)) }, modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.ra_where_now), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { onSend(category, place.ifBlank { null }, note.ifBlank { null }) }, modifier = Modifier.testTag("ra-send")) { Text(stringResource(R.string.ra_send)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ss_cancel)) } },
    )
}
