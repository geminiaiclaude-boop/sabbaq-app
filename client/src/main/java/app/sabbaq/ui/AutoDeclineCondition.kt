package app.sabbaq.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.sabbaq.R

/** «ارفض العرض الذي لا يطابق شروطك» (audit 33-23): off by default, with what it may cost said before it is on. */
@Composable
internal fun AutoDeclineCondition(draft: FilterDraft, onDraftChange: (FilterDraft) -> Unit) {
    ProConditionCard(
        title = stringResource(R.string.afe_autodecline_title),
        subtitle = stringResource(R.string.afe_autodecline_sub),
        enabled = draft.autoDecline,
        testKey = "auto-decline",
        onEnabledChange = { onDraftChange(draft.copy(autoDecline = it)) },
    ) { _ ->
        Text(stringResource(R.string.afe_autodecline_warn), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
    }
}
