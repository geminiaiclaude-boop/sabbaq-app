package app.sabbaq.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.sabbaq.R

/**
 * One choice for how Sabbaq taps (audit 31-05): normal, turbo (fastest, the saved point) or human (finger-like taps and
 * the driver's smart delay). It sets the same switches the cards below show, which stay for fine tuning. Turbo goes
 * through its red confirmation like its own switch (owner, 2026-11-09).
 */
enum class SpeedMode { NORMAL, TURBO, HUMAN;
    companion object {
        fun of(d: FilterDraft): SpeedMode = when {
            d.turboEnabled -> TURBO
            d.stealthGestures || d.smartDelayEnabled -> HUMAN
            else -> NORMAL
        }

        /** The draft with [mode]'s switches; human turns the smart delay on only when the driver gave its range. */
        fun apply(d: FilterDraft, mode: SpeedMode): FilterDraft = when (mode) {
            NORMAL -> d.copy(turboEnabled = false, stealthGestures = false, smartDelayEnabled = false)
            TURBO -> d.copy(turboEnabled = true, stealthGestures = false, smartDelayEnabled = false)
            HUMAN -> d.copy(turboEnabled = false, stealthGestures = true,
                smartDelayEnabled = d.smartDelayMin.isNotBlank() && d.smartDelayMax.isNotBlank())
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SpeedModeRow(draft: FilterDraft, onDraftChange: (FilterDraft) -> Unit) {
    val current = SpeedMode.of(draft)
    var askTurbo by remember { mutableStateOf(false) }
    val turboLabel = stringResource(R.string.afe_speed_turbo)
    Column {
        Text(stringResource(R.string.afe_speed_title), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(SpeedMode.NORMAL to R.string.afe_speed_normal, SpeedMode.TURBO to R.string.afe_speed_turbo,
                SpeedMode.HUMAN to R.string.afe_speed_human).forEach { (mode, label) ->
                SabbaqChip(
                    selected = current == mode,
                    onClick = {
                        if (mode == current) return@SabbaqChip
                        if (mode == SpeedMode.TURBO) askTurbo = true else onDraftChange(SpeedMode.apply(draft, mode))
                    },
                    label = { Text(stringResource(label)) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("speed-" + mode.name.lowercase()),
                )
            }
        }
        Text(stringResource(when (current) {
            SpeedMode.NORMAL -> R.string.afe_speed_normal_sub
            SpeedMode.TURBO -> R.string.afe_speed_turbo_sub
            SpeedMode.HUMAN -> R.string.afe_speed_human_sub
        }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (askTurbo) RiskConfirm(Risk.TURBO, turboLabel, turnOn = true,
        onConfirm = { onDraftChange(SpeedMode.apply(draft, SpeedMode.TURBO)) }, onDismiss = { askTurbo = false })
}
