package app.sabbaq.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.sabbaq.R
import app.sabbaq.Settings
import app.sabbaq.fleet.ProfileShareCodec
import kotlinx.coroutines.launch

/**
 * «مشاركة إعداداتي» and «استيراد إعدادات» (audit 33-13). Importing shows what changes before it is saved, the zones
 * only when ticked, and «تراجع» puts the driver's own settings back.
 */
@Composable
internal fun ProfileShareRow(onImported: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sharing by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var undo by remember { mutableStateOf<app.sabbaq.core.engine.EngineConfig?>(null) }
    // A card like every other section of «طلبات تناسبك», with real buttons (owner, 2026-12-05: plain text links before).
    SabbaqCard(title = stringResource(R.string.psh_card_title), subtitle = stringResource(R.string.psh_card_sub)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SabbaqButton(stringResource(R.string.psh_share), onClick = { sharing = true }, style = SabbaqButtonStyle.Secondary,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("share-profile"))
            SabbaqButton(stringResource(R.string.psh_import), onClick = { importing = true }, style = SabbaqButtonStyle.Secondary,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("import-profile"))
        }
        undo?.let { before ->
            SabbaqButton(stringResource(R.string.odl_avoid_undo), style = SabbaqButtonStyle.Secondary, fillWidth = false,
                onClick = { scope.launch { if (Settings.saveEngineConfig(before)) { undo = null; onImported() } } },
                modifier = Modifier.heightIn(min = 48.dp).testTag("import-undo"))
        }
    }
    if (sharing) {
        var zones by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { sharing = false },
            title = { Text(stringResource(R.string.psh_share)) },
            text = {
                Column {
                    Text(stringResource(R.string.psh_share_body), style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(zones, { zones = it }); Text(stringResource(R.string.psh_with_zones))
                    }
                }
            },
            confirmButton = { TextButton(onClick = {
                val code = ProfileShareCodec.encode(Settings.engineConfig, zones)
                sharing = false
                runCatching { context.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND)
                    .setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, context.getString(R.string.psh_share_text, code)), null)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }) { Text(stringResource(R.string.psh_send)) } },
            dismissButton = { TextButton(onClick = { sharing = false }) { Text(stringResource(R.string.ss_cancel)) } },
        )
    }
    if (importing) {
        var code by remember { mutableStateOf("") }
        // Each part taken on its own (Gemini 279 #273): the fare and time conditions, the zones, the shifts.
        var conditions by remember { mutableStateOf(true) }
        var zones by remember { mutableStateOf(false) }
        var shifts by remember { mutableStateOf(true) }
        val decoded = remember(code) { ProfileShareCodec.decode(code) }
        val parts = buildSet {
            if (conditions) add(ProfileShareCodec.Part.CONDITIONS)
            if (zones) add(ProfileShareCodec.Part.ZONES)
            if (shifts) add(ProfileShareCodec.Part.SHIFTS)
        }
        val preview = decoded?.takeIf { parts.isNotEmpty() }?.let { ProfileShareCodec.applyTo(Settings.engineConfig, it, parts) }
        val theirs = decoded?.let { ProfileShareCodec.currencyIn(it) }
        val mine = ProfileShareCodec.currencyOf(Settings.engineConfig)
        AlertDialog(
            onDismissRequest = { importing = false },
            title = { Text(stringResource(R.string.psh_import)) },
            text = {
                Column {
                    OutlinedTextField(code, { code = it.trim().take(ProfileShareCodec.MAX_JSON_BYTES) }, label = { Text(stringResource(R.string.psh_code)) })
                    if (code.isNotBlank() && decoded == null) Text(stringResource(R.string.psh_bad_code), color = MaterialTheme.colorScheme.error)
                    if (decoded != null) {
                        // A code from the other country's fares: its numbers are in another currency (Gemini 279 #273).
                        if (theirs != null && theirs != mine) Text(stringResource(R.string.psh_other_currency,
                            if (app.sabbaq.LocaleManager.isArabic()) theirs.arSpoken else theirs.enSpoken,
                            if (app.sabbaq.LocaleManager.isArabic()) mine.arSpoken else mine.enSpoken),
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("import-currency"))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(conditions, { conditions = it }, modifier = Modifier.testTag("import-conditions")); Text(stringResource(R.string.psh_take_conditions))
                        }
                        if (decoded.containsKey("destZonesJson")) Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(zones, { zones = it }); Text(stringResource(R.string.psh_with_zones))
                        }
                        if (decoded.containsKey("shiftsJson")) Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(shifts, { shifts = it }, modifier = Modifier.testTag("import-shifts")); Text(stringResource(R.string.psh_take_shifts))
                        }
                    }
                    preview?.let { p ->
                        if (conditions) Text(stringResource(R.string.psh_preview, p.minPrice.toString(), p.maxTime), style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { TextButton(enabled = preview != null, onClick = {
                val before = Settings.engineConfig
                val next = preview ?: return@TextButton
                importing = false
                scope.launch { if (Settings.saveEngineConfig(next)) { undo = before; onImported() } }
            }, modifier = Modifier.testTag("import-apply")) { Text(stringResource(R.string.psh_apply)) } },
            dismissButton = { TextButton(onClick = { importing = false }) { Text(stringResource(R.string.ss_cancel)) } },
        )
    }
}
