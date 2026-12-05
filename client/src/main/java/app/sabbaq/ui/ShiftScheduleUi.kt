package app.sabbaq.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.sabbaq.R
import app.sabbaq.Settings
import app.sabbaq.core.engine.Shift
import app.sabbaq.core.engine.ShiftSchedule
import kotlinx.coroutines.launch

/** «الورديات» (audit 33-10): the driver's week of shifts, saved straight into the settings like the avoid ranges. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShiftScheduleCard() {
    val scope = rememberCoroutineScope()
    var shifts by remember { mutableStateOf(ShiftSchedule.parse(Settings.engineConfig.shiftsJson)) }
    var adding by remember { mutableStateOf(false) }
    fun save(next: List<Shift>) = scope.launch {
        if (Settings.saveEngineConfig(Settings.engineConfig.copy(shiftsJson = ShiftSchedule.encode(next)))) shifts = next
    }
    SabbaqCard(title = stringResource(R.string.shift_title), subtitle = stringResource(R.string.shift_sub)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            shifts.forEach { s ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(describe(s), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { save(shifts - s) }, modifier = Modifier.heightIn(min = 48.dp).testTag("shift-remove")) {
                        Text(stringResource(R.string.avb_remove))
                    }
                }
            }
            if (shifts.size < ShiftSchedule.MAX) TextButton(onClick = { adding = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("shift-add")) {
                Text(stringResource(R.string.shift_add))
            }
        }
    }
    if (adding) ShiftDialog(onDismiss = { adding = false }) { s -> adding = false; save(shifts + s) }
}

@Composable
private fun describe(s: Shift): String {
    // map is inline, so the day names are read in the composition; joinToString's lambda is not.
    val days = s.days.sorted().map { dayName(it) }.joinToString(" ")
    // Read in the composition, then joined: a builder's lambda is no composable context.
    val price = s.minPrice?.let { stringResource(R.string.shift_part_price, fmt(it)) }
    val time = s.maxTime?.let { stringResource(R.string.shift_part_time, it) }
    val hour = s.minHourlyRate?.let { stringResource(R.string.shift_part_hour, fmt(it)) }
    val parts = listOfNotNull(price, time, hour).joinToString(" · ")
    return "${s.name}: $days ${hm(s.start)}–${hm(s.end)}" + if (parts.isNotEmpty()) " · $parts" else ""
}

private fun fmt(v: Double) = if (v % 1.0 == 0.0) v.toLong().toString() else app.sabbaq.core.Platform.fixed(v, 1)
private fun hm(m: Int) = "%02d:%02d".format(java.util.Locale.ROOT, m / 60, m % 60)
private fun parseHm(t: String): Int? = Regex("^(\\d{1,2}):?(\\d{2})$").find(t.trim())?.let { r ->
    val h = r.groupValues[1].toInt(); val m = r.groupValues[2].toInt()
    if (h in 0..23 && m in 0..59) h * 60 + m else null
}

@Composable
private fun dayName(d: Int): String = stringResource(when (d) {
    1 -> R.string.day_mon; 2 -> R.string.day_tue; 3 -> R.string.day_wed; 4 -> R.string.day_thu
    5 -> R.string.day_fri; 6 -> R.string.day_sat; else -> R.string.day_sun
})

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShiftDialog(onDismiss: () -> Unit, onSave: (Shift) -> Unit) {
    var name by remember { mutableStateOf("") }
    var days by remember { mutableStateOf(setOf(1, 2, 3, 4, 7)) }
    var start by remember { mutableStateOf("06:00") }
    var end by remember { mutableStateOf("10:00") }
    var price by remember { mutableStateOf("") }
    var time by remember { mutableStateOf("") }
    var hourly by remember { mutableStateOf("") }
    val s = parseHm(start); val e = parseHm(end)
    val candidate = if (s != null && e != null) Shift(name.trim(), days.sorted(), s, e,
        price.toDoubleOrNull(), time.toIntOrNull(), hourly.toDoubleOrNull()) else null
    val ok = candidate != null && ShiftSchedule.valid(candidate) && (candidate.minPrice != null || candidate.maxTime != null || candidate.minHourlyRate != null)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.shift_add)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it.take(30) }, singleLine = true, label = { Text(stringResource(R.string.shift_name)) })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    (1..7).forEach { d -> SabbaqChip(selected = d in days, onClick = { days = if (d in days) days - d else days + d },
                        label = { Text(dayName(d)) }, modifier = Modifier.heightIn(min = 48.dp)) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(start, { start = it.take(5) }, singleLine = true, label = { Text(stringResource(R.string.shift_from)) }, modifier = Modifier.weight(1f))
                    OutlinedTextField(end, { end = it.take(5) }, singleLine = true, label = { Text(stringResource(R.string.shift_to)) }, modifier = Modifier.weight(1f))
                }
                OutlinedTextField(price, { price = it.take(7) }, singleLine = true, label = { Text(stringResource(R.string.shift_min_price)) })
                OutlinedTextField(time, { time = it.filter(Char::isDigit).take(3) }, singleLine = true, label = { Text(stringResource(R.string.shift_max_time)) })
                OutlinedTextField(hourly, { hourly = it.take(7) }, singleLine = true, label = { Text(stringResource(R.string.afe_profit_hour)) })
                Text(stringResource(R.string.shift_note), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(enabled = ok, onClick = { candidate?.let(onSave) }, modifier = Modifier.testTag("shift-save")) { Text(stringResource(R.string.shift_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ss_cancel)) } },
    )
}

/** «وردية … تعمل الآن» on the dashboard while a shift holds. */
@Composable
internal fun ActiveShiftBadge(modifier: Modifier = Modifier) {
    val shift = remember { app.sabbaq.fleet.FleetRepository.activeShift() } ?: return
    Text(stringResource(R.string.shift_on_now, shift.name), style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary, modifier = modifier.testTag("shift-badge"))
}
