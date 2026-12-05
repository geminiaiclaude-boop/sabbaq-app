package app.sabbaq.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.admin.AdminErrors
import app.sabbaq.admin.AdminSwitches
import app.sabbaq.admin.R
import app.sabbaq.ui.SabbaqCard
import kotlinx.coroutines.launch

/**
 * «المفاتيح» (owner, 2026-12-01): every feature the administration turns on or off, on one page, each with what it does
 * and, while it cannot run yet, what it needs. A switch writes its feature's own setting (0165), so its card agrees.
 */
@Composable
internal fun AdminSwitchesSection(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var switches by remember { mutableStateOf<List<AdminSwitches.Switch>?>(null) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var asking by remember { mutableStateOf<Pair<AdminSwitches.Switch, Boolean>?>(null) }
    val loadFailed = stringResource(R.string.ad_switches_load_failed)
    LaunchedEffect(reload) {
        AdminSwitches.list().fold({ switches = it; notice = null }, { notice = session.failureOf(it, loadFailed) })
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SabbaqCard(title = stringResource(R.string.ad_switches_title), subtitle = stringResource(R.string.ad_switches_sub)) {
            val list = switches
            if (list == null) {
                Text(stringResource(R.string.ad_switches_loading), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { reload++ }) { Text(stringResource(R.string.ad_switches_retry)) }
            }
            list?.forEach { s ->
                Row(verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("admin-switch-${s.key}")) {
                    Column(Modifier.weight(1f)) {
                        Text(AdminSwitches.title(s.key, ar), style = MaterialTheme.typography.bodyLarge)
                        Text(AdminSwitches.what(s.key, ar), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        // What it needs before it can be turned on, in words.
                        s.blocked?.takeIf { !s.on }?.let { b ->
                            Text(AdminErrors.text(b) ?: b, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                    Switch(checked = s.on, enabled = !busy && (s.on || s.blocked == null), onCheckedChange = { on -> asking = s to on })
                }
            }
            AdminNoticeLine(notice)
        }
    }
    asking?.let { (s, on) ->
        val failed = stringResource(R.string.ad_switches_failed)
        val done = stringResource(R.string.ad_switches_done)
        val name = AdminSwitches.title(s.key, ar)
        AdminConfirm(name, stringResource(if (on) R.string.ad_switches_on_q else R.string.ad_switches_off_q, name),
            stringResource(if (on) R.string.ad_switches_turn_on else R.string.ad_switches_turn_off), onConfirm = {
                asking = null
                busy = true
                scope.launch {
                    AdminSwitches.set(s.key, on).fold({ switches = it; notice = success(done) }, { notice = session.failureOf(it, failed) })
                    busy = false
                }
            }, onDismiss = { asking = null })
    }
}
