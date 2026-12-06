package app.sabbaq.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import app.sabbaq.stats.WinLedger
import kotlinx.coroutines.launch

/**
 * «هدف اليوم» (audit 33-11) and what Sabbaq took today (33-14): the goal's progress from the confirmed accepts' fares
 * (the work day starts at 4 in the morning), the accepts taken with the screen locked, and the fastest tap; each line
 * only when it has something real to say.
 */
@Composable
internal fun DailyGoalCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    // The day live from the ledger (Gemini 279 #271: read once, it did not move while the card was open).
    androidx.compose.runtime.LaunchedEffect(Unit) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { WinLedger.refresh(context) }
    }
    val day by WinLedger.day.collectAsState()
    val now by androidx.compose.runtime.produceState(System.currentTimeMillis()) {
        while (true) { kotlinx.coroutines.delay(60_000L); value = System.currentTimeMillis() }
    }
    val goal = day?.goal ?: 0.0
    val goalCurrency = day?.goalCurrency ?: app.sabbaq.notifications.FareText.Currency.SAR
    val earned = day?.goalEarned ?: 0.0
    val today = remember(day) { app.sabbaq.stats.OfferStatsStore.today() }
    var editing by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val ar = app.sabbaq.LocaleManager.isArabic()
    val n = { v: Double -> if (v % 1.0 == 0.0) v.toLong().toString() else app.sabbaq.core.Platform.fixed(v, 1) }
    val money = { v: Double, c: app.sabbaq.notifications.FareText.Currency -> n(v) + " " + (if (ar) c.arShort else c.enShort) }
    // 60% smaller (owner, 2026-12-06): the explanation only until a goal is set, then the line, the bar and one button;
    // the day's details under «المزيد».
    var more by remember { mutableStateOf(false) }
    SabbaqCard(title = stringResource(R.string.goal_title), subtitle = if (goal > 0) null else stringResource(R.string.goal_explain),
        modifier = modifier.testTag("goal-card")) {
        Column {
            val progress = app.sabbaq.core.ShiftGoal.progress(earned, goal)
            if (progress != null) {
                Text(stringResource(R.string.goal_progress, money(earned, goalCurrency), money(goal, goalCurrency), (progress * 100).toInt()), style = MaterialTheme.typography.titleSmall)
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            } else Text(stringResource(R.string.goal_none, money(earned, goalCurrency)), style = MaterialTheme.typography.bodyMedium)
            androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                TextButton(onClick = { editing = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("goal-set")) {
                    Text(stringResource(if (goal > 0) R.string.goal_change else R.string.goal_set))
                }
                TextButton(onClick = { more = !more }, modifier = Modifier.heightIn(min = 48.dp).testTag("goal-more")) {
                    Text(stringResource(if (more) R.string.goal_less else R.string.goal_more))
                }
            }
            if (more) {
            // A fare in the other currency is said beside, never added to the goal (Gemini 279 #271).
            day?.earned?.filterKeys { it != goalCurrency }?.filterValues { it > 0.0 }?.forEach { (c, v) ->
                Text(stringResource(R.string.goal_other_currency, money(v, c)), style = MaterialTheme.typography.bodySmall)
            }
            // The pace after ten minutes of the day, and when the goal comes at it.
            app.sabbaq.core.DailyEarnings.pace(earned, day?.firstAtMs ?: 0L, now, goal)?.let { pace ->
                val perHour = money(pace.perHour, goalCurrency)
                Text(pace.minutesToGoal?.let { stringResource(R.string.goal_pace_eta, perHour, it) } ?: stringResource(R.string.goal_pace, perHour),
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("goal-pace"))
            }
            if (goal > 0) androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                modifier = Modifier.heightIn(min = 48.dp)) {
                androidx.compose.material3.Checkbox(checked = day?.stopAtGoal == true,
                    onCheckedChange = { on -> scope.launch(kotlinx.coroutines.Dispatchers.IO) { WinLedger.setStopAtGoal(context, on) } },
                    modifier = Modifier.testTag("goal-stop"))
                Text(stringResource(R.string.goal_stop_at_goal), style = MaterialTheme.typography.bodySmall)
            }
            // A ride the rider cancelled leaves the day's sum (Gemini 279 #271).
            day?.last?.let { (c, f) ->
                TextButton(onClick = { scope.launch(kotlinx.coroutines.Dispatchers.IO) { WinLedger.undoLast(context) } },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("goal-undo")) { Text(stringResource(R.string.goal_undo_last, money(f, c))) }
            }
            today?.let { d ->
                if (d.lockedAccepts > 0) Text(stringResource(R.string.win_locked, d.lockedAccepts.toInt()), style = MaterialTheme.typography.bodySmall)
                if (d.fastestTapMs > 0) Text(stringResource(R.string.win_fastest, app.sabbaq.core.Platform.fixed(d.fastestTapMs / 1000.0, 2)), style = MaterialTheme.typography.bodySmall)
            }
            // The day as an image for the drivers' groups (audit 33-15), once there is something real on it; with the
            // driver's invite code when they chose it (Gemini 279 #275).
            var withCode by remember { mutableStateOf(WinLedger.shareWithCode(context)) }
            fun shareDay() {
                val d = today ?: return
                scope.launch {
                    val code = if (withCode) app.sabbaq.network.SupabaseClient.myReferrals().getOrNull()?.takeIf { it.enabled }?.myCode else null
                    val uri = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        val bmp = app.sabbaq.stats.ShiftProofCard.render(context, d, app.sabbaq.LocaleManager.isArabic(), code)
                        app.sabbaq.stats.ShiftProofCard.write(context, bmp).also { bmp.recycle() }
                    }
                    if (uri == null) return@launch
                    runCatching { context.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND)
                        .setType("image/png").putExtra(android.content.Intent.EXTRA_STREAM, uri)
                        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION), null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            }
            // A gentle suggestion once a day, 30 minutes and 2 accepts in (Gemini 279 #275).
            var suggestedOn by remember { mutableStateOf(WinLedger.shareSuggestedOn(context)) }
            if (app.sabbaq.core.DailyEarnings.shareDue(day?.firstAtMs ?: 0L, now, today?.acceptedOffers ?: 0L, suggestedOn, WinLedger.today())) {
                Text(stringResource(R.string.goal_share_suggest), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("goal-share-suggest"))
                androidx.compose.foundation.layout.Row {
                    TextButton(onClick = { WinLedger.markShareSuggested(context); suggestedOn = WinLedger.today(); shareDay() },
                        modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.goal_share_day)) }
                    TextButton(onClick = { WinLedger.markShareSuggested(context); suggestedOn = WinLedger.today() },
                        modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.goal_share_later)) }
                }
            }
            if ((today?.acceptedOffers ?: 0L) > 0L) {
                TextButton(onClick = { shareDay() }, modifier = Modifier.heightIn(min = 48.dp).testTag("goal-share")) { Text(stringResource(R.string.goal_share_day)) }
                androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(withCode, { withCode = it; WinLedger.setShareWithCode(context, it) }, modifier = Modifier.testTag("goal-share-code"))
                    Text(stringResource(R.string.goal_share_with_code), style = MaterialTheme.typography.bodySmall)
                }
            }
            }
        }
    }
    if (editing) {
        var text by remember { mutableStateOf(if (goal > 0) n(goal) else "") }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(stringResource(R.string.goal_set)) },
            text = { OutlinedTextField(text, { text = it.filter { c -> c.isDigit() || c == '.' }.take(7) }, singleLine = true,
                label = { Text(stringResource(R.string.goal_amount)) }) },
            confirmButton = { TextButton(onClick = {
                val v = text.toDoubleOrNull() ?: 0.0
                // The goal in the currency of the ride app the driver works on.
                val currency = app.sabbaq.notifications.FareText.currencyOf(
                    if (app.sabbaq.Settings.engineConfig.targetApp == app.sabbaq.core.engine.TargetApp.PETRA) "petra" else "jeeny")
                scope.launch(kotlinx.coroutines.Dispatchers.IO) { WinLedger.setGoal(context, v, currency) }
                editing = false
            }) { Text(stringResource(R.string.shift_save)) } },
            dismissButton = { TextButton(onClick = { editing = false }) { Text(stringResource(R.string.ss_cancel)) } },
        )
    }
}
