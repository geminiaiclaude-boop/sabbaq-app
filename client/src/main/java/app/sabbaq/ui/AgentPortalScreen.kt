package app.sabbaq.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.sabbaq.R
import app.sabbaq.agents.AgentDriver
import app.sabbaq.agents.AgentNumbers
import app.sabbaq.agents.AgentPayout
import app.sabbaq.agents.AgentRepository
import kotlinx.coroutines.launch

/**
 * «بوابة الوكيل» (0210): the agent's link to copy and share, the agency's numbers (today, this month, all), the
 * commission in each state per currency, the agent's drivers in short (a number, a short name, a masked phone, paid or
 * not, the commission), and the payouts. Shown only to an account the server says is an agent; every figure is the
 * server's, none is computed here.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentPortalPage() {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val summary by AgentRepository.summary.collectAsState()
    var drivers by remember { mutableStateOf<List<AgentDriver>?>(null) }
    var payouts by remember { mutableStateOf<List<AgentPayout>?>(null) }
    var hasMore by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var period by rememberSaveable { mutableStateOf("month") }
    var copied by remember { mutableStateOf(false) }
    var application by remember { mutableStateOf<app.sabbaq.agents.AgentApplication?>(null) }
    var loaded by remember { mutableStateOf(false) }

    LaunchedEffect(reload) {
        failed = false
        val s = AgentRepository.refresh()
        if (s.isSuccess && s.getOrNull() == null) {
            // Not an agent: the joining side of the page (0212).
            val a = AgentRepository.application()
            application = a.getOrNull()
            failed = a.isFailure
            loaded = true
            return@LaunchedEffect
        }
        val d = AgentRepository.drivers()
        val p = AgentRepository.payouts()
        failed = s.isFailure || d.isFailure || p.isFailure
        drivers = d.getOrNull()
        hasMore = (drivers?.size ?: 0) >= 50
        payouts = p.getOrNull()
        loaded = true
    }

    val s = summary
    if (s == null) {
        SabbaqSectionTitle(title = stringResource(R.string.ag_join_title), subtitle = stringResource(R.string.ag_join_subtitle))
        val ap = application
        if (!loaded || failed || ap == null) {
            SabbaqCard {
                Text(stringResource(if (failed) R.string.ag_load_failed else if (loaded) R.string.ag_join_unavailable else R.string.ag_loading),
                    style = MaterialTheme.typography.bodyMedium)
                if (failed) SabbaqButton(stringResource(R.string.ss_retry), onClick = { reload++ }, fillWidth = false)
            }
            return
        }
        AgentJoinSection(ap, onChanged = { reload++ })
        return
    }
    SabbaqSectionTitle(title = stringResource(R.string.ag_title), subtitle = stringResource(R.string.ag_subtitle))
    if (s.status != "active") {
        SabbaqMessage(stringResource(if (s.status == "suspended") R.string.ag_suspended else R.string.ag_revoked), tone = SabbaqTone.Info)
    }

    s.link?.let { link ->
        SabbaqCard(title = stringResource(R.string.ag_link_title), modifier = Modifier.testTag("agent-link")) {
            Text(link, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(stringResource(R.string.ag_link_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SabbaqButton(stringResource(if (copied) R.string.ag_copied else R.string.ag_copy), onClick = {
                    clipboard.setText(AnnotatedString(link)); copied = true
                }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
                val shareText = stringResource(R.string.ag_share_text, link)
                SabbaqButton(stringResource(R.string.ag_share), onClick = {
                    runCatching {
                        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, shareText), null))
                    }
                }, fillWidth = false)
            }
        }
    }

    SabbaqCard(title = stringResource(R.string.ag_numbers_title)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("today" to R.string.ag_today, "month" to R.string.ag_month, "all" to R.string.ag_all).forEach { (key, label) ->
                SabbaqChip(selected = period == key, onClick = { period = key }, label = { Text(stringResource(label)) })
            }
        }
        val n: AgentNumbers = when (period) { "today" -> s.today; "all" -> s.all; else -> s.month }
        AgentFact(stringResource(R.string.ag_downloads), n.downloads.toString())
        AgentFact(stringResource(R.string.ag_installs), n.installs.toString())
        AgentFact(stringResource(R.string.ag_registered), n.registered.toString())
        AgentFact(stringResource(R.string.ag_paid_drivers), n.paid.toString())
    }

    SabbaqCard(title = stringResource(R.string.ag_money_title)) {
        Text(stringResource(R.string.ag_rate, String.format(java.util.Locale.ROOT, "%.0f", s.pct)), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (s.all.money.isEmpty()) Text(stringResource(R.string.ag_no_money), style = MaterialTheme.typography.bodyMedium)
        s.all.money.forEach { (currency, m) ->
            AgentFact(stringResource(R.string.ag_payable), AgentRepository.amount(m.payable, currency))
            if (m.pending != 0L) AgentFact(stringResource(R.string.ag_pending), AgentRepository.amount(m.pending, currency))
            AgentFact(stringResource(R.string.ag_paid_out), AgentRepository.amount(m.paid, currency))
        }
    }

    SabbaqCard(title = stringResource(R.string.ag_drivers_title), modifier = Modifier.testTag("agent-drivers")) {
        Text(stringResource(R.string.ag_privacy_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val list = drivers
        when {
            list == null -> Text(stringResource(if (failed) R.string.ag_load_failed else R.string.ag_loading), style = MaterialTheme.typography.bodySmall)
            list.isEmpty() -> Text(stringResource(R.string.ag_no_drivers), style = MaterialTheme.typography.bodyMedium)
            else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                list.forEach { d ->
                    Column(Modifier.fillMaxWidth()) {
                        Text("#${d.n} · ${d.name ?: stringResource(R.string.ag_unnamed)}" + (d.phone?.let { " · $it" } ?: ""),
                            style = MaterialTheme.typography.bodyMedium)
                        Text(listOf(d.month, stringResource(if (d.paid) R.string.ag_state_paid else R.string.ag_state_registered),
                            d.commission.entries.joinToString(" + ") { (c, v) -> AgentRepository.amount(v, c) }.ifEmpty { null })
                            .filterNotNull().joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (hasMore) SabbaqButton(stringResource(R.string.ag_more), onClick = {
                    scope.launch {
                        AgentRepository.drivers(list.lastOrNull()?.n).onSuccess { more ->
                            drivers = list + more
                            hasMore = more.size >= 50
                        }
                    }
                }, style = SabbaqButtonStyle.Secondary)
            }
        }
    }

    SabbaqCard(title = stringResource(R.string.ag_payouts_title)) {
        val list = payouts.orEmpty()
        if (list.isEmpty()) Text(stringResource(R.string.ag_no_payouts), style = MaterialTheme.typography.bodyMedium)
        list.forEach { p ->
            AgentFact("${p.paidAt} · ${p.method}" + if (p.voided) " · " + stringResource(R.string.ag_voided) else "",
                AgentRepository.amount(p.amountMinor, p.currency))
        }
    }
}

@Composable
private fun AgentFact(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

/**
 * The agency for a driver who is no agent (0212): what an agent does and earns, in plain words, and the application:
 * apply with a short message, see it waiting, withdraw it, or read why it was declined and when to apply again.
 */
@Composable
private fun AgentJoinSection(ap: app.sabbaq.agents.AgentApplication, onChanged: () -> Unit) {
    val scope = rememberCoroutineScope()
    var message by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var said by remember { mutableStateOf<String?>(null) }
    val pct = String.format(java.util.Locale.ROOT, "%.0f", ap.pct)

    SabbaqCard(title = stringResource(R.string.ag_join_how_title)) {
        listOf(stringResource(R.string.ag_join_how_1), stringResource(R.string.ag_join_how_2, pct), stringResource(R.string.ag_join_how_3),
            stringResource(R.string.ag_join_how_4)).forEachIndexed { i, line ->
            Text("${i + 1}. $line", style = MaterialTheme.typography.bodyMedium)
        }
    }
    val errorWords = mapOf(
        "closed" to stringResource(R.string.ag_join_err_closed), "already_applied" to stringResource(R.string.ag_join_err_applied),
        "too_soon" to stringResource(R.string.ag_join_err_soon), "already_agent" to stringResource(R.string.ag_join_err_agent),
        "admin_account" to stringResource(R.string.ag_join_err_admin), "blocked" to stringResource(R.string.ag_join_err_blocked),
    )
    val failedWord = stringResource(R.string.ag_join_err_failed)
    SabbaqCard(title = stringResource(R.string.ag_join_apply_title), modifier = Modifier.testTag("agent-join")) {
        when {
            ap.status == "pending" -> {
                Text(stringResource(R.string.ag_join_pending), style = MaterialTheme.typography.bodyMedium)
                SabbaqButton(stringResource(R.string.ag_join_withdraw), busy = busy, onClick = {
                    busy = true
                    scope.launch { AgentRepository.withdraw(); busy = false; onChanged() }
                }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
            }
            // Said by its reason: an administrator read «closed» and took agents for switched off (owner, 2026-12-05).
            !ap.open -> Text(stringResource(if (ap.why == "admin") R.string.ag_join_closed_admin else R.string.ag_join_err_closed),
                style = MaterialTheme.typography.bodyMedium)
            else -> {
                if (ap.status == "declined") {
                    Text(stringResource(R.string.ag_join_declined, ap.reason.orEmpty()), style = MaterialTheme.typography.bodyMedium)
                    ap.againAt?.let { Text(stringResource(R.string.ag_join_again, it), style = MaterialTheme.typography.bodySmall) }
                }
                androidx.compose.material3.OutlinedTextField(value = message, onValueChange = { message = it.take(500) },
                    label = { Text(stringResource(R.string.ag_join_message)) }, minLines = 2,
                    modifier = Modifier.fillMaxWidth().testTag("agent-join-message"))
                SabbaqButton(stringResource(R.string.ag_join_apply), busy = busy, onClick = {
                    busy = true
                    scope.launch {
                        AgentRepository.apply(message.trim()).fold({ err ->
                            said = err?.let { errorWords[it] ?: failedWord }
                            if (err == null) { message = ""; onChanged() }
                        }, { said = failedWord })
                        busy = false
                    }
                })
            }
        }
        said?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    }
}
