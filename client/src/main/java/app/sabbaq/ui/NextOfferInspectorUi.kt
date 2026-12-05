package app.sabbaq.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.sabbaq.R
import app.sabbaq.service.NextOfferInspector

/** The inspector's button and its result (audit 32-10), in «هل سبّاق يعمل؟». */
@Composable
internal fun NextOfferInspectorRow(onSupport: () -> Unit) {
    val context = LocalContext.current
    val armed by NextOfferInspector.armed.collectAsState()
    val result by NextOfferInspector.result.collectAsState()
    if (armed) {
        Text(stringResource(R.string.noi_waiting), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { NextOfferInspector.disarm() }, modifier = Modifier.heightIn(min = 48.dp).testTag("noi-cancel")) {
            Text(stringResource(R.string.ss_cancel))
        }
    } else {
        TextButton(onClick = { NextOfferInspector.arm() }, modifier = Modifier.heightIn(min = 48.dp).testTag("noi-arm")) {
            Text(stringResource(R.string.noi_arm))
        }
    }
    result?.let { text ->
        AlertDialog(
            onDismissRequest = { NextOfferInspector.clear() },
            title = { Text(stringResource(R.string.noi_title)) },
            text = {
                Text(text.ifBlank { stringResource(R.string.noi_empty) }, fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = {
                TextButton(enabled = text.isNotBlank(), onClick = {
                    val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                    runCatching { cm?.setPrimaryClip(android.content.ClipData.newPlainText("sabbaq", text)) }
                    NextOfferInspector.clear(); onSupport()
                }, modifier = Modifier.testTag("noi-copy")) { Text(stringResource(R.string.noi_copy_support)) }
            },
            dismissButton = { TextButton(onClick = { NextOfferInspector.clear() }) { Text(stringResource(R.string.noi_close)) } },
        )
    }
}
