package app.sabbaq.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.sabbaq.R
import app.sabbaq.stats.DecisionLogExport
import app.sabbaq.stats.OfferDecisionLogEntry

/**
 * Seven days of the log as bars (audit 32-09): the matched offers, and inside each bar the taps Android confirmed; the
 * day's matched fares under it. «حفظ السجل (CSV)» writes the log where the driver chooses.
 */
@Composable
internal fun DecisionLogChart(rows: List<OfferDecisionLogEntry>) {
    val context = LocalContext.current
    val zone = remember { java.time.ZoneId.systemDefault() }
    val days = remember(rows) { DecisionLogExport.days(rows, zone, java.time.LocalDate.now(zone)) }
    val top = (days.maxOfOrNull { it.matched } ?: 0).coerceAtLeast(1)
    val colors = MaterialTheme.colorScheme
    val described = stringResource(R.string.odl_chart_cd, days.sumOf { it.matched }, days.sumOf { it.confirmed })
    Column(Modifier.fillMaxWidth().semantics { contentDescription = described }) {
        Text(stringResource(R.string.odl_chart_title), style = MaterialTheme.typography.titleSmall)
        Row(Modifier.fillMaxWidth().height(96.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.Bottom) {
            days.forEach { d ->
                Box(Modifier.width(22.dp).height((8 + 80 * d.matched / top).dp).background(colors.primary.copy(alpha = 0.25f), RoundedCornerShape(6.dp)),
                    contentAlignment = Alignment.BottomCenter) {
                    // Confirmed within the day's matched bar (a notification accept can confirm with no matched row).
                    val inner = minOf(d.confirmed, d.matched)
                    if (inner > 0) Box(Modifier.width(22.dp).height((80 * inner / top).dp.coerceAtLeast(4.dp))
                        .background(colors.primary, RoundedCornerShape(6.dp)))
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            days.forEach { d -> Text(d.date.dayOfMonth.toString(), style = MaterialTheme.typography.labelSmall) }
        }
        Text(stringResource(R.string.odl_chart_legend), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) runCatching {
            context.contentResolver.openOutputStream(uri)?.use { it.write(DecisionLogExport.csv(rows, zone).toByteArray(Charsets.UTF_8)) }
        }.onFailure { android.widget.Toast.makeText(context, context.getString(R.string.odl_export_failed), android.widget.Toast.LENGTH_SHORT).show() }
    }
    OutlinedButton(onClick = { runCatching { launcher.launch("sabbaq-decisions-" + java.time.LocalDate.now(zone) + ".csv") } },
        enabled = rows.isNotEmpty(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("odl-export")) {
        Text(stringResource(R.string.odl_export))
    }
}
