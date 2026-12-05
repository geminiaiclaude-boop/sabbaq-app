package app.sabbaq.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.sabbaq.R

/** «ربحية الرحلة (بولت)» (audit 33-09): only Bolt prints the trip, so the card is named for it. */
@Composable
internal fun ProfitCondition(draft: FilterDraft, errors: Map<String, String>, onDraftChange: (FilterDraft) -> Unit) {
    ProConditionCard(
        title = stringResource(R.string.afe_profit_title),
        subtitle = stringResource(R.string.afe_profit_sub),
        enabled = draft.profitOn,
        testKey = "profit",
        onEnabledChange = { onDraftChange(draft.copy(profitOn = it)) },
        // A limit typed switches the profit check on, as fare and time do (Gemini 279 #259).
        editPolicy = OptionEditPolicy.EDIT_TURNS_ON,
    ) { dimmed ->
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CompactStepperValue(stringResource(R.string.afe_profit_hour), draft.minHourlyRate, "", "5", KeyboardType.Decimal,
                    onValueChange = { onDraftChange(draft.copy(minHourlyRate = it, profitOn = draft.profitOn || it.isNotBlank())) },
                    testKey = "profit-hour", modifier = Modifier.weight(1f), error = errors["minHourlyRate"], dimmed = dimmed)
                CompactStepperValue(stringResource(R.string.afe_profit_km), draft.minFarePerKm, "", "0.5", KeyboardType.Decimal,
                    onValueChange = { onDraftChange(draft.copy(minFarePerKm = it, profitOn = draft.profitOn || it.isNotBlank())) },
                    testKey = "profit-km", modifier = Modifier.weight(1f), error = errors["minFarePerKm"], dimmed = dimmed)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CompactStepperValue(stringResource(R.string.afe_profit_min), draft.minFarePerMinute, "", "0.1", KeyboardType.Decimal,
                    onValueChange = { onDraftChange(draft.copy(minFarePerMinute = it, profitOn = draft.profitOn || it.isNotBlank())) },
                    testKey = "profit-min", modifier = Modifier.weight(1f), error = errors["minFarePerMinute"], dimmed = dimmed)
                CompactStepperValue(stringResource(R.string.afe_profit_commission), draft.profitCommissionPercent, "%", "1", KeyboardType.Decimal,
                    onValueChange = { onDraftChange(draft.copy(profitCommissionPercent = it)) },
                    testKey = "profit-commission", modifier = Modifier.weight(1f), error = errors["profitCommissionPercent"], dimmed = dimmed)
            }
            // The rescue line works on its own, the profit check on or off (Gemini 279 #269).
            CompactStepperValue(stringResource(R.string.afe_high_yield), draft.highYieldHourly, "", "5", KeyboardType.Decimal,
                onValueChange = { onDraftChange(draft.copy(highYieldHourly = it)) },
                testKey = "high-yield", error = errors["highYieldHourly"])
            Text(stringResource(R.string.afe_high_yield_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.afe_profit_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
