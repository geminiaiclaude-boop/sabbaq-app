package app.sabbaq.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import app.sabbaq.R
import app.sabbaq.core.RenewalValueSummary

/** «ما حقّقه لك سبّاق» (audit 33-18): this phone's own numbers, shown only when there is something real to say. */
@Composable
internal fun ValueBackedRenewalCard(modifier: Modifier = Modifier) {
    val s = remember(rememberResumeTick()) { RenewalValueSummary.of(app.sabbaq.stats.OfferStatsStore.lastDays(30)) } ?: return
    val fare = if (s.fares % 1.0 == 0.0) s.fares.toLong().toString() else app.sabbaq.core.Platform.fixed(s.fares, 2)
    SabbaqCard(title = stringResource(R.string.val_title, s.days), modifier = modifier.testTag("value-card")) {
        Column {
            if (s.accepted > 0) Text(stringResource(R.string.val_accepted, s.accepted.toInt(), fare), style = MaterialTheme.typography.bodyMedium)
            if (s.locked > 0) Text(stringResource(R.string.win_locked, s.locked.toInt()), style = MaterialTheme.typography.bodySmall)
            if (s.turnedDown > 0) Text(stringResource(R.string.val_turned_down, s.turnedDown.toInt()), style = MaterialTheme.typography.bodySmall)
        }
    }
}
