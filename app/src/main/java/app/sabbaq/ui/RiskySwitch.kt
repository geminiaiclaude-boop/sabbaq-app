package app.sabbaq.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.sabbaq.R

/**
 * A setting whose effect the driver may not expect (owner, 2026-11-09): what turning it on and off does,
 * shown before it happens. The switch is red, and nothing changes until the driver confirms.
 */
enum class Risk(@StringRes val onText: Int, @StringRes val offText: Int) {
    NO_DESTINATION(R.string.risk_no_dest_on, R.string.risk_no_dest_off),
    TRIP_MODE(R.string.risk_trip_on, R.string.risk_trip_off),
    TURBO(R.string.risk_turbo_on, R.string.risk_turbo_off),
    REJECT_UNKNOWN(R.string.risk_unknown_on, R.string.risk_unknown_off),
    READY_ZONES(R.string.risk_ready_on, R.string.risk_ready_off),
}

/** The red switch: a change opens the card first, and applies only on «تشغيل» / «إيقاف». */
@Composable
internal fun RiskySwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, risk: Risk, label: String,
                         modifier: Modifier = Modifier, enabled: Boolean = true) {
    var asking by remember { mutableStateOf<Boolean?>(null) }
    val red = MaterialTheme.colorScheme.error
    Switch(
        checked = checked, enabled = enabled, onCheckedChange = { asking = it }, modifier = modifier,
        colors = SwitchDefaults.colors(
            checkedTrackColor = red, checkedThumbColor = MaterialTheme.colorScheme.onError,
            uncheckedBorderColor = red.copy(alpha = 0.7f), uncheckedThumbColor = red.copy(alpha = 0.7f),
        ),
    )
    asking?.let { turnOn -> RiskConfirm(risk, label, turnOn, onConfirm = { onCheckedChange(turnOn) }, onDismiss = { asking = null }) }
}

@Composable
internal fun RiskConfirm(risk: Risk, label: String, turnOn: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text(stringResource(if (turnOn) R.string.risk_title_on else R.string.risk_title_off, label)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.risk_what_happens), fontWeight = FontWeight.SemiBold)
                Text(stringResource(if (turnOn) risk.onText else risk.offText))
            }
        },
        confirmButton = {
            TextButton(onClick = { onDismiss(); onConfirm() }, modifier = Modifier.testTag("risk-confirm")) {
                Text(stringResource(if (turnOn) R.string.risk_confirm_on else R.string.risk_confirm_off), color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ss_cancel)) } },
    )
}
