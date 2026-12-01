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
    var goal by remember { mutableStateOf(WinLedger.goal(context)) }
    val earned = remember(goal) { WinLedger.earned(context) }
    val today = remember { app.sabbaq.stats.OfferStatsStore.today() }
    var editing by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val n = { v: Double -> if (v % 1.0 == 0.0) v.toLong().toString() else app.sabbaq.core.Platform.fixed(v, 1) }
    SabbaqCard(title = stringResource(R.string.goal_title), modifier = modifier.testTag("goal-card")) {
        Column {
            val progress = app.sabbaq.core.ShiftGoal.progress(earned, goal)
            if (progress != null) {
                Text(stringResource(R.string.goal_progress, n(earned), n(goal), (progress * 100).toInt()), style = MaterialTheme.typography.titleSmall)
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            } else Text(stringResource(R.string.goal_none, n(earned)), style = MaterialTheme.typography.bodyMedium)
            today?.let { d ->
                if (d.lockedAccepts > 0) Text(stringResource(R.string.win_locked, d.lockedAccepts.toInt()), style = MaterialTheme.typography.bodySmall)
                if (d.fastestTapMs > 0) Text(stringResource(R.string.win_fastest, d.fastestTapMs.toInt()), style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { editing = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("goal-set")) {
                Text(stringResource(if (goal > 0) R.string.goal_change else R.string.goal_set))
            }
            // The day as an image for the drivers' groups (audit 33-15), once there is something real on it.
            if ((today?.acceptedOffers ?: 0L) > 0L) TextButton(onClick = {
                val d = today ?: return@TextButton
                scope.launch {
                    val uri = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        val bmp = app.sabbaq.stats.ShiftProofCard.render(context, d, app.sabbaq.LocaleManager.isArabic())
                        app.sabbaq.stats.ShiftProofCard.write(context, bmp).also { bmp.recycle() }
                    }
                    if (uri == null) return@launch
                    runCatching { context.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND)
                        .setType("image/png").putExtra(android.content.Intent.EXTRA_STREAM, uri)
                        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION), null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            }, modifier = Modifier.heightIn(min = 48.dp).testTag("goal-share")) { Text(stringResource(R.string.goal_share_day)) }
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
                WinLedger.setGoal(context, v); goal = v; editing = false
            }) { Text(stringResource(R.string.shift_save)) } },
            dismissButton = { TextButton(onClick = { editing = false }) { Text(stringResource(R.string.ss_cancel)) } },
        )
    }
}
