package app.sabbaq.ui

import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DoNotDisturbOn
import androidx.compose.material.icons.outlined.HourglassTop
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.R
import androidx.compose.ui.res.stringResource
import app.sabbaq.stats.DecisionLogOutcome
import app.sabbaq.stats.OfferDecisionLogEntry
import app.sabbaq.stats.OfferDecisionLogStore
import app.sabbaq.ui.theme.sabbaqEntrance
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * «النشاط والتشخيص»: the monitoring check, then the statistics (today, week, month and top rejection reasons), then
 * the latest decisions as one list. Same page structure as «الإعدادات»: a back row, a heading
 * and cards, so every secondary page reads alike.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun OfferDecisionLogScreen(onDiagnosisAction: (DiagnosisAction) -> Unit = {}) {
    val context = LocalContext.current
    val liveRows by OfferDecisionLogStore.rows.collectAsState()
    // One composition per change (audit 04 7.5: copied into a second state, every decision drew the page twice);
    // the snapshot still drops the entries that aged out since the last decision. Clearing publishes an empty list.
    val rows = remember(liveRows) { OfferDecisionLogStore.snapshot() }
    var askClear by remember { mutableStateOf(false) }
    // «الكل / مقبولة / مرفوضة / لم يتأكد» (audit 31-11).
    var filter by remember { mutableStateOf(LogFilter.ALL) }
    var message by remember { mutableStateOf<SabbaqStatus?>(null) }

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SabbaqPageHeader(stringResource(R.string.nav_history), stringResource(R.string.odl_subtitle))

        // Three cards a driver reads (owner, 2026-11-10): is Sabbaq working, the numbers, and why each offer was taken
        // or turned down. The technical runtime, telemetry path and support report reach the administration anyway.
        DiagnosisCard(onAction = onDiagnosisAction)
        OfferStatsCard(Modifier.sabbaqEntrance(1), onFixReason = { onDiagnosisAction(DecisionFixMapper.actionFor(it)) })

        SabbaqCard(
            title = stringResource(R.string.odl_latest),
            subtitle = stringResource(R.string.odl_latest_sub),
            modifier = Modifier.sabbaqEntrance(2),
        ) {
            if (rows.isEmpty()) {
                Text(stringResource(R.string.odl_empty), style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(R.string.odl_empty_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                val avoidScope = androidx.compose.runtime.rememberCoroutineScope()
                var avoidUndo by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<Pair<String, String>?>(null) }
                DecisionLogChart(rows)
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LogFilter.entries.forEach { f ->
                        SabbaqChip(selected = filter == f, onClick = { filter = f }, label = { Text(stringResource(f.label)) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("odl-filter-" + f.name.lowercase()))
                    }
                }
                avoidUndo?.let { (before, what) ->
                    androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(stringResource(R.string.odl_avoid_added, what), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { avoidScope.launch { AvoidBandsStore.restore(before); avoidUndo = null } },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("odl-avoid-undo")) { Text(stringResource(R.string.odl_avoid_undo)) }
                    }
                }
                val shown = rows.filter { filter.keeps(it.outcome) }
                if (shown.isEmpty()) Text(stringResource(R.string.odl_filter_empty), style = MaterialTheme.typography.bodySmall)
                shown.take(MAX_VISIBLE_ROWS).forEachIndexed { index, row ->
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    DecisionRow(row)
                    // The one tap from a turned-down offer to the condition that did it, and from an unconfirmed tap to support.
                    if (row.outcome == DecisionLogOutcome.REJECTED && row.reasons.isNotEmpty()) {
                        TextButton(onClick = { onDiagnosisAction(DecisionFixMapper.actionFor(row.reasons.first())) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("odl-fix")) { Text(stringResource(R.string.odl_fix_condition)) }
                    }
                    // «تجنّب رحلات مشابهة» (audit 32-06): an offer Sabbaq took that the driver did not want, as a range for today.
                    if (row.outcome == DecisionLogOutcome.MATCHED && (row.price != null || row.minutes != null)) {
                        TextButton(onClick = {
                            val now = System.currentTimeMillis()
                            val band = app.sabbaq.core.engine.AvoidanceBands.similar(row.price, row.minutes, AvoidBandsStore.tonight(now), now)
                            if (band != null) avoidScope.launch {
                                val before = AvoidBandsStore.save(app.sabbaq.core.engine.AvoidanceBands.add(AvoidBandsStore.active(), band, now))
                                if (before != null) avoidUndo = before to AvoidBandsStore.describe(band, app.sabbaq.LocaleManager.isArabic())
                            }
                        }, modifier = Modifier.heightIn(min = 48.dp).testTag("odl-avoid")) { Text(stringResource(R.string.odl_avoid_similar)) }
                    }
                    // Where an accepted ride goes, from where, on the phone's map (areas only: DestinationMask).
                    val place = row.destination
                    if (place != null && row.outcome != DecisionLogOutcome.REJECTED) {
                        TextButton(onClick = {
                            val opened = runCatching {
                                context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, DecisionLogMap.uri(row.pickup, place)))
                            }.isSuccess
                            if (!opened) PublicLinks.cannotOpen(context)
                        }, modifier = Modifier.heightIn(min = 48.dp).testTag("odl-map")) { Text(stringResource(R.string.odl_on_map)) }
                    }
                    if (row.outcome == DecisionLogOutcome.CONFIRMATION_TIMEOUT) {
                        TextButton(onClick = { onDiagnosisAction(DiagnosisAction.SUPPORT) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("odl-support")) { Text(stringResource(R.string.odl_report_support)) }
                    }
                }
                if (shown.size > MAX_VISIBLE_ROWS) {
                    Text(
                        stringResource(R.string.odl_showing, MAX_VISIBLE_ROWS, shown.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                SabbaqButton(
                    text = stringResource(R.string.odl_clear),
                    onClick = { askClear = true },
                    style = SabbaqButtonStyle.Text,
                    icon = Icons.Outlined.DeleteOutline,
                )
            }
            SabbaqAnimatedMessage(message?.text, message?.tone ?: SabbaqTone.Info)
        }
    }

    if (askClear) AlertDialog(
        onDismissRequest = { askClear = false },
        title = { Text(stringResource(R.string.odl_clear_q)) },
        text = { Text(stringResource(R.string.odl_clear_body)) },
        confirmButton = {
            TextButton(onClick = {
                askClear = false
                message = if (OfferDecisionLogStore.clear(context)) {
                    SabbaqStatus((if (LocaleManager.isArabic()) "تم مسح سجل القرارات من هذا الجهاز." else "The decision log was cleared from this device."), SabbaqTone.Success)
                } else {
                    SabbaqStatus((if (LocaleManager.isArabic()) "تعذر مسح السجل؛ أعد المحاولة أو احذف بيانات التطبيق من إعدادات الجهاز." else "Could not clear the log; try again or delete the app data from the device settings."), SabbaqTone.Error)
                }
            }) { Text(stringResource(R.string.odl_clear_confirm)) }
        },
        dismissButton = { TextButton(onClick = { askClear = false }) { Text(stringResource(R.string.ss_cancel)) } },
    )
}

private const val MAX_VISIBLE_ROWS = 60

/** The decision log's filter: every row, the accepted, the turned down, the taps not confirmed. */
internal enum class LogFilter(val label: Int) {
    ALL(R.string.odl_filter_all), ACCEPTED(R.string.odl_filter_accepted), REJECTED(R.string.odl_filter_rejected),
    UNCONFIRMED(R.string.odl_filter_unconfirmed);

    fun keeps(o: DecisionLogOutcome): Boolean = when (this) {
        ALL -> true
        ACCEPTED -> o == DecisionLogOutcome.ACCEPTED_CONFIRMED
        REJECTED -> o == DecisionLogOutcome.REJECTED
        UNCONFIRMED -> o == DecisionLogOutcome.CONFIRMATION_TIMEOUT
    }
}

private data class SabbaqStatus(val text: String, val tone: SabbaqTone)

private fun platformName(profileId: String): String = if (LocaleManager.isArabic()) when (profileId) {
    "jeeny" -> "جيني"
    "bolt" -> "بولت"
    "petra" -> "بترا"
    else -> profileId
} else when (profileId) {
    "jeeny" -> "Jeeny"
    "bolt" -> "Bolt"
    "petra" -> "Petra"
    else -> profileId
}

private fun rowTime() = DateTimeFormatter.ofPattern("d MMM · HH:mm", sabbaqDateLocale())

/** One decision as a compact list row: outcome icon, plain outcome, platform and time, reason. */
@Composable
private fun DecisionRow(entry: OfferDecisionLogEntry) {
    val time = remember(entry.timestampEpochMs) {
        rowTime().withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(entry.timestampEpochMs))
    }
    val colors = MaterialTheme.colorScheme
    val (outcome, icon, tint) = when (entry.outcome) {
        DecisionLogOutcome.REJECTED -> Triple(stringResource(R.string.odl_out_rejected), Icons.Outlined.DoNotDisturbOn, colors.onSurfaceVariant)
        DecisionLogOutcome.MATCHED -> Triple(stringResource(R.string.odl_out_matched), Icons.Outlined.CheckCircle, colors.primary)
        DecisionLogOutcome.SEMANTIC_CLICK_SENT,
        DecisionLogOutcome.GESTURE_CLICK_SENT -> Triple(stringResource(R.string.odl_out_click_sent), Icons.Outlined.TouchApp, colors.primary)
        DecisionLogOutcome.ACCEPTED_CONFIRMED -> Triple(stringResource(R.string.odl_out_accepted), Icons.Outlined.CheckCircle, colors.primary)
        DecisionLogOutcome.CONFIRMATION_TIMEOUT -> Triple(stringResource(R.string.odl_out_timeout), Icons.Outlined.HourglassTop, colors.error)
    }
    val cause = when (entry.cause) {
        "offer_disappeared" -> stringResource(R.string.odl_cause_disappeared)
        "card_still_visible" -> stringResource(R.string.odl_cause_still_visible)
        "new_offer_appeared" -> stringResource(R.string.odl_cause_new_offer)
        "gesture_refused" -> stringResource(R.string.odl_cause_gesture_refused)
        "offer_taken_or_expired" -> stringResource(R.string.odl_cause_taken)
        // Gemini 279 #247: the screen at the end of the wait tells these apart.
        "window_changed" -> stringResource(R.string.odl_cause_window_changed)
        "click_no_op" -> stringResource(R.string.odl_cause_click_no_op)
        "button_missing" -> stringResource(R.string.odl_cause_button_missing)
        else -> null
    }
    DecisionRowContent(outcome, icon, tint, "${platformName(entry.profileId)} · $time",
        entry.reasons.takeIf { it.isNotEmpty() }?.joinToString(if (LocaleManager.isArabic()) "، " else ", ") { reasonLabel(it).removeSuffix(".") },
        listOfNotNull(entry.pickup?.takeIf { entry.outcome != DecisionLogOutcome.REJECTED }?.let { stringResource(R.string.odl_pickup, it) },
            entry.destination?.let { stringResource(R.string.odl_destination, it) },
            // The fare and minutes read, on the accepted row too (it carries its offer's).
            listOfNotNull(entry.price?.let { stringResource(R.string.odl_fare, String.format(java.util.Locale.ROOT, "%.2f", it)) },
                entry.minutes?.let { stringResource(R.string.odl_minutes, it) }).joinToString(" · ").ifEmpty { null }
                ?.takeIf { entry.outcome != DecisionLogOutcome.REJECTED },
            cause, entry.note).joinToString("\n").ifEmpty { null })
}

@Composable
private fun DecisionRowContent(
    outcome: String,
    icon: ImageVector,
    tint: androidx.compose.ui.graphics.Color,
    meta: String,
    reasons: String?,
    note: String? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.padding(top = 2.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(outcome, style = MaterialTheme.typography.titleSmall)
            Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            reasons?.let {
                Text(stringResource(R.string.odl_reason, it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // What was read against the driver's limit, so a wrong reading shows at a glance.
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("odl-note")) }
        }
    }
}
