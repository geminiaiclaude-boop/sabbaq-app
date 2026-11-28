package app.sabbaq.ui.admin

import androidx.compose.ui.res.stringResource
import app.sabbaq.admin.R
import app.sabbaq.ui.SabbaqChip
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.admin.AdminEngine
import app.sabbaq.admin.AdminRepository
import app.sabbaq.admin.DriverFilter
import app.sabbaq.admin.EngineDraft
import app.sabbaq.admin.EnginePolicyRow
import app.sabbaq.admin.EngineRefusal
import app.sabbaq.admin.EngineStats
import app.sabbaq.admin.ReplayDiff
import app.sabbaq.core.engine.EnginePolicy
import app.sabbaq.network.SupabaseClient
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import kotlinx.coroutines.launch

/** Timing keys that count times, not milliseconds (audit A6-07: «retakes» was labelled in ms). */
private val COUNT_KEYS = setOf("retakes")

private enum class DraftPart(val prefixes: List<String>) {
    JEENY(listOf("jeeny.")), BOLT(listOf("bolt.")), PETRA(listOf("petra.")), CONFIRM(listOf("verify.", "host.")),
    // Schema 4's lists had no place here: trip mode, the phone makers' settings screens and the maps buttons.
    // And schema 8's place-spelling lists (zones.*), which no tab showed (audit A6-07).
    MORE(listOf("trip.", "setup.", "maps.", "apps.", "zones.")),
    READING(emptyList()), TIMING(emptyList()), SWITCHES(emptyList()),
    SCREENS(emptyList()),
    DECISION(emptyList()),
}

/**
 * «المحرك عن بعد» (0031): change what the accept engine reads, its timings and its switches
 * without an app update. A draft is checked like the phones check it, tried on the field's screen
 * samples, then goes to chosen drivers, then to a share of all drivers, then to everyone; the
 * server's guard rolls a worse policy back by itself.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdminEngineSection(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var policies by remember { mutableStateOf<List<EnginePolicyRow>?>(null) }
    var stats by remember { mutableStateOf<List<EngineStats>>(emptyList()) }
    var reload by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    // Saved across leaving the page and the idle lock (review admin #19); [draftSource] is what it was started from,
    // so replacing an edited draft asks first.
    var draft by rememberSaveable(stateSaver = DraftSaver) { mutableStateOf(EngineDraft.blank()) }
    var draftSource by rememberSaveable(stateSaver = DraftSaver) { mutableStateOf(EngineDraft.blank()) }
    var replaceAsk by remember { mutableStateOf<EngineDraft?>(null) }
    var statsFailed by remember { mutableStateOf(false) }
    var widenAsk by remember { mutableStateOf<Pair<EnginePolicyRow, Int>?>(null) }
    var part by rememberSaveable { mutableStateOf(DraftPart.JEENY) }
    var draftErrors by remember { mutableStateOf<List<String>>(emptyList()) }
    var replay by remember { mutableStateOf<List<ReplayDiff>?>(null) }
    var rolloutFor by remember { mutableStateOf<EnginePolicyRow?>(null) }
    var promoteFor by remember { mutableStateOf<EnginePolicyRow?>(null) }
    var rollbackFor by remember { mutableStateOf<EnginePolicyRow?>(null) }
    var dropsAsk by remember { mutableStateOf<DropsAsk?>(null) }

    LaunchedEffect(reload) {
        AdminEngine.policies().fold({ policies = it }, { notice = session.failureOf(it, if (ar) "تعذر تحميل سياسات المحرك." else "Could not load the engine policies.") })
        AdminEngine.stats(24).fold({ stats = it; statsFailed = false }, {
            statsFailed = true
            notice = session.failureOf(it, if (ar) "تعذر تحميل أرقام السياسات." else "Could not load the policies' numbers.")
        })
    }
    val active = policies?.firstOrNull { it.status == "active" }
    fun putDraft(next: EngineDraft) { draft = next; draftSource = next; replay = null; draftErrors = emptyList() }
    // An edited draft is not replaced without a yes.
    fun replaceDraft(next: EngineDraft) { if (draft == draftSource) putDraft(next) else replaceAsk = next }
    val candidate = policies?.firstOrNull { it.candidate }
    fun act(done: String, call: suspend () -> Result<String?>) {
        scope.launch {
            busy = true
            call().fold({ err -> notice = if (err == null) success(done).also { reload++ } else failure(AdminEngine.rolloutErrorLabel(err)) },
                { notice = session.failureOf(it, if (ar) "تعذر تنفيذ الإجراء." else "Could not do it.") })
            busy = false
        }
    }
    // A rollout or promotion the server refuses because it would drop live content (0098) asks before sending it anyway.
    fun engineAct(done: String, call: suspend (allowDrop: Boolean) -> Result<EngineRefusal?>) {
        scope.launch {
            busy = true
            call(false).fold({ r ->
                when {
                    r == null -> { notice = success(done); reload++ }
                    r.error == "drops_live" -> dropsAsk = DropsAsk(r.dropped, done, call)
                    else -> notice = failure(AdminEngine.rolloutErrorLabel(r.error))
                }
            }, { notice = session.failureOf(it, if (ar) "تعذر تنفيذ الإجراء." else "Could not do it.") })
            busy = false
        }
    }

    LazyColumn(Modifier.fillMaxSize().testTag("admin-engine"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "live") {
            SabbaqCard(title = stringResource(R.string.ad_remote_engine),
                subtitle = stringResource(R.string.ad_what_the_engine_reads_its)) {
                AdminNoticeLine(notice)
                Text(stringResource(R.string.ad_active_for_every_phone), style = MaterialTheme.typography.labelLarge)
                if (active == null) Text(stringResource(R.string.ad_none_the_values_built_into),
                    style = MaterialTheme.typography.bodyMedium)
                else PolicyLine(active, stats, statsFailed)
                StatsLine(stringResource(R.string.ad_built_in), stats.firstOrNull { it.tag == "ep0" }, statsFailed)
                if (statsFailed) TextButton(enabled = !busy, modifier = Modifier.testTag("admin-engine-stats-retry"), onClick = { reload++ }) {
                    Text(stringResource(app.sabbaq.R.string.ss_retry))
                }
                if (active != null) SabbaqButton(stringResource(R.string.ad_roll_back_the_active_one), style = SabbaqButtonStyle.Destructive,
                    enabled = !busy, onClick = { rollbackFor = active })
                HorizontalDivider()
                Text(stringResource(R.string.ad_being_tried), style = MaterialTheme.typography.labelLarge)
                if (candidate == null) Text(stringResource(R.string.ad_none_4), style = MaterialTheme.typography.bodyMedium)
                else {
                    PolicyLine(candidate, stats, statsFailed)
                    Text(stringResource(R.string.ad_widen_the_rollout), style = MaterialTheme.typography.labelMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(10, 25, 50, 100).forEach { pct ->
                            // One tap only asks: at 100 % the guard makes an upgrade active for every phone at its next run (0103).
                            SabbaqChip(selected = candidate.rolloutPct == pct, enabled = !busy && candidate.rolloutPct != pct, label = { Text("$pct%") },
                                modifier = Modifier.testTag("admin-engine-widen-$pct"), onClick = { widenAsk = candidate to pct })
                        }
                    }
                    SabbaqButton(stringResource(R.string.ad_make_it_active_for_every), enabled = !busy, onClick = { promoteFor = candidate })
                    SabbaqButton(stringResource(R.string.ad_stop_the_trial), style = SabbaqButtonStyle.Destructive, enabled = !busy, onClick = { rollbackFor = candidate })
                }
                SabbaqButton(stringResource(app.sabbaq.R.string.sub_refresh), style = SabbaqButtonStyle.Secondary, enabled = !busy, onClick = { reload++ })
            }
        }

        item(key = "draft") {
            SabbaqCard(title = stringResource(R.string.ad_new_draft),
                subtitle = stringResource(R.string.ad_add_or_remove_words_and)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = active != null, onClick = { active?.let { replaceDraft(EngineDraft.of(it.body)) } }) {
                        Text(stringResource(R.string.ad_start_from_the_active_one))
                    }
                    TextButton(modifier = Modifier.testTag("admin-engine-start-empty"), onClick = { replaceDraft(EngineDraft.blank()) }) {
                        Text(stringResource(R.string.ad_start_empty))
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DraftPart.entries.forEach { p ->
                        SabbaqChip(selected = part == p, onClick = { part = p }, modifier = Modifier.testTag("admin-engine-part-${p.name.lowercase()}"), label = {
                            Text(when (p) {
                                DraftPart.JEENY -> stringResource(app.sabbaq.R.string.afe_target_jeeny); DraftPart.BOLT -> stringResource(app.sabbaq.R.string.afe_target_bolt)
                                DraftPart.PETRA -> stringResource(R.string.ad_petra); DraftPart.TIMING -> stringResource(R.string.ad_timings)
                                DraftPart.CONFIRM -> stringResource(R.string.ad_confirm_signal)
                                DraftPart.READING -> stringResource(R.string.ad_reading)
                                DraftPart.SWITCHES -> stringResource(R.string.ad_switches)
                                DraftPart.MORE -> stringResource(R.string.ad_trip_mode_settings_maps)
                                DraftPart.SCREENS -> stringResource(R.string.ad_taps_screen_profiles)
                                DraftPart.DECISION -> stringResource(R.string.ad_decision_rules)
                            })
                        })
                    }
                }
                when (part) {
                    DraftPart.TIMING -> {
                        AdminField(stringResource(R.string.ad_re_read_a_half_read),
                            draft.rereads, { draft = draft.copy(rereads = it) }, hint = stringResource(R.string.ad_built_in_50_150_400), ltr = true)
                        EnginePolicy.TIMING_BOUNDS.forEach { (key, range) ->
                            val builtIn = EnginePolicy.DEFAULT.timing.value(key)
                            AdminField(AdminEngine.timingLabel(key) + (if (key in COUNT_KEYS) "" else stringResource(R.string.ad_ms)), draft.timing[key].orEmpty(),
                                { v -> draft = draft.copy(timing = draft.timing + (key to app.sabbaq.admin.AdminInputs.digits(v))) }, keyboard = KeyboardType.Number, ltr = true,
                                hint = (stringResource(R.string.ad_built_in_allowed, builtIn, range.first, range.last)))
                        }
                    }
                    DraftPart.READING -> ReadingDraft(draft) { draft = it }
                    DraftPart.SCREENS -> ScreensDraft(draft) { draft = it }
                    DraftPart.DECISION -> DecisionDraft(draft) { draft = it }
                    DraftPart.SWITCHES -> EnginePolicy.SWITCHES.forEach { key ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(AdminEngine.switchLabel(key), modifier = Modifier.weight(1f))
                            Switch(checked = draft.switches[key] != false, onCheckedChange = { on -> draft = draft.copy(switches = draft.switches + (key to on)) })
                        }
                    }
                    else -> EnginePolicy.LISTS.filterKeys { k -> part.prefixes.any { k.startsWith(it) } }.forEach { (key, spec) ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(AdminEngine.listLabel(key), style = MaterialTheme.typography.titleSmall)
                            Text((stringResource(R.string.ad_built_in_2)) + spec.base.take(10).joinToString("، ") + if (spec.base.size > 10) " … (${spec.base.size})" else "",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            AdminField(stringResource(R.string.ad_add), draft.adds[key].orEmpty(), { v -> draft = draft.copy(adds = draft.adds + (key to v)) },
                                maxLength = 2500, ltr = spec.kind != EnginePolicy.Kind.WORD)
                            AdminField(stringResource(R.string.ad_remove_2), draft.removes[key].orEmpty(), { v -> draft = draft.copy(removes = draft.removes + (key to v)) },
                                maxLength = 2500, ltr = spec.kind != EnginePolicy.Kind.WORD)
                            HorizontalDivider()
                        }
                    }
                }
                AdminField(stringResource(R.string.ad_note_what_this_draft_fixes), draft.note, { draft = draft.copy(note = it) }, maxLength = 300)
                draftErrors.forEach { Text("• " + AdminEngine.errorLabel(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                SabbaqButton(stringResource(R.string.ad_try_on_the_screen_samples), icon = Icons.Outlined.Science, style = SabbaqButtonStyle.Secondary,
                    enabled = !busy, modifier = Modifier.testTag("admin-engine-replay"), onClick = {
                        val checked = draft.check()
                        draftErrors = (checked.exceptionOrNull() as? EnginePolicy.Invalid)?.errors.orEmpty()
                        val next = checked.getOrNull() ?: return@SabbaqButton
                        val current = active?.let { a -> EnginePolicy.parse(kotlinx.serialization.json.buildJsonObject {
                            put("version", kotlinx.serialization.json.JsonPrimitive(a.version)); put("body", a.body) }).getOrNull() } ?: EnginePolicy.DEFAULT
                        scope.launch {
                            busy = true
                            AdminEngine.replay(current, next).fold({ replay = it }, { notice = session.failureOf(it, if (ar) "تعذر تحميل العيّنات." else "Could not load the samples.") })
                            busy = false
                        }
                    })
                replay?.let { list -> ReplaySummary(list, ar) }
                SabbaqButton(stringResource(R.string.ad_save_the_draft), enabled = !busy, busy = busy, busyText = stringResource(app.sabbaq.R.string.ma_logout_saving_btn),
                    modifier = Modifier.testTag("admin-engine-save"), onClick = {
                        scope.launch {
                            busy = true
                            AdminEngine.save(draft).fold({ (version, errors) ->
                                draftErrors = errors
                                if (version != null) { draftSource = draft; notice = success(if (ar) "حُفظت المسودة $version. أرسلها للتجربة من السجل أدناه." else "Saved draft $version. Send it to a trial from the history below."); reload++ }
                            }, { notice = session.failureOf(it, if (ar) "تعذر الحفظ." else "Could not save.") })
                            busy = false
                        }
                    })
            }
        }

        item(key = "history") {
            SabbaqCard(title = stringResource(R.string.ad_drafts_and_history)) {
                val list = policies
                if (list == null && notice != null) SabbaqButton(stringResource(app.sabbaq.R.string.ss_retry), onClick = { reload++ }, fillWidth = false)
                else if (list == null) Text(stringResource(app.sabbaq.R.string.ref_loading))
                else if (list.isEmpty()) Text(stringResource(R.string.ad_no_policies_yet))
                list?.forEach { p ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("${p.version} · ${AdminEngine.statusLabel(p.status)}" + (p.note?.let { " · $it" } ?: ""), style = MaterialTheme.typography.titleSmall)
                        Text(listOfNotNull(p.createdBy, formatDateTime(p.createdAt), p.endReason).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (p.status == "draft" && candidate == null) TextButton(enabled = !busy, onClick = { rolloutFor = p }) { Text(stringResource(R.string.ad_send_to_a_trial)) }
                            TextButton(onClick = { replaceDraft(EngineDraft.of(p.body).copy(note = p.note.orEmpty())) }) {
                                Text(stringResource(R.string.ad_copy_to_the_draft))
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    rolloutFor?.let { p ->
        RolloutDialog(session, p, onDone = { pilot, pct, minApp ->
            rolloutFor = null
            engineAct(if (ar) "أُرسلت السياسة ${p.version} للتجربة." else "Policy ${p.version} sent to a trial.") { allow -> AdminEngine.rollout(p.version, pilot, pct, minApp, allow) }
        }, onDismiss = { rolloutFor = null })
    }
    widenAsk?.let { (p, pct) ->
        AdminConfirm(
            title = stringResource(R.string.ad_widen_ask_t, p.version, pct),
            text = if (pct >= 100) stringResource(R.string.ad_widen_ask_all, p.version)
                else stringResource(R.string.ad_widen_ask_share, p.version, pct),
            confirm = stringResource(R.string.ad_widen_ask_confirm, pct),
            onConfirm = {
                engineAct(if (ar) "صارت تصل إلى $pct% من السائقين." else "Now reaching $pct% of drivers.") { allow ->
                    AdminEngine.rollout(p.version, p.pilot, pct, p.minAppCode, allow)
                }
            },
            onDismiss = { widenAsk = null },
        )
    }
    replaceAsk?.let { next ->
        AdminConfirm(
            title = stringResource(R.string.ad_draft_replace_t),
            text = stringResource(R.string.ad_draft_replace),
            confirm = stringResource(R.string.ad_draft_replace_confirm),
            onConfirm = { putDraft(next) },
            onDismiss = { replaceAsk = null },
        )
    }
    promoteFor?.let { p ->
        AdminConfirm(
            title = stringResource(R.string.ad_make_policy_active, p.version),
            text = stringResource(R.string.ad_every_phone_gets_it_at),
            confirm = stringResource(R.string.ad_make_active),
            onConfirm = { engineAct(if (ar) "اعتُمدت السياسة ${p.version}." else "Policy ${p.version} is active.") { allow -> AdminEngine.promote(p.version, allow) } },
            onDismiss = { promoteFor = null },
        )
    }
    dropsAsk?.let { ask ->
        AdminConfirm(
            title = stringResource(R.string.ad_drops_live_title),
            text = stringResource(R.string.ad_drops_live_text, ask.dropped.joinToString("\n") { "• " + AdminEngine.droppedLabel(it) }),
            confirm = stringResource(R.string.ad_drops_live_confirm),
            onConfirm = { engineAct(ask.done) { _ -> ask.call(true) } },
            onDismiss = { dropsAsk = null },
         destructive = true)
    }
    rollbackFor?.let { p ->
        AdminConfirm(
            title = stringResource(R.string.ad_roll_back_policy, p.version),
            text = if (p.status == "active") (stringResource(R.string.ad_every_phone_returns_at_once))
                else (stringResource(R.string.ad_the_trial_s_phones_return)),
            confirm = stringResource(R.string.ad_roll_back),
            onConfirm = { act(if (ar) "تم التراجع عن السياسة ${p.version}." else "Policy ${p.version} rolled back.") { AdminEngine.rollback(p.version, "") } },
            onDismiss = { rollbackFor = null },
         destructive = true)
    }
}

/** An unsaved draft kept as text in the saved instance state; a layout it cannot read restores the empty draft. */
private val DraftSaver = androidx.compose.runtime.saveable.Saver<EngineDraft, String>(
    save = { EngineDraft.encode(it) },
    restore = { EngineDraft.decode(it) ?: EngineDraft.blank() },
)

/** What a refused rollout or promotion would drop, and how to send it anyway on purpose. */
private class DropsAsk(val dropped: List<String>, val done: String, val call: suspend (allowDrop: Boolean) -> Result<EngineRefusal?>)

@Composable
private fun PolicyLine(p: EnginePolicyRow, stats: List<EngineStats>, failed: Boolean) {
    Text("${p.version} · ${AdminEngine.statusLabel(p.status)}" + (if (p.status == "rollout") " ${p.rolloutPct}%" else "") +
        (if (p.pilot.isNotEmpty()) (stringResource(R.string.ad_pilot_drivers, p.pilot.size)) else "") +
        (p.note?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodyMedium)
    StatsLine(stringResource(R.string.ad_last_24_hours), stats.firstOrNull { it.tag == p.tag }, failed)
}

@Composable
private fun StatsLine(label: String, s: EngineStats?, failed: Boolean) {
    fun pct(v: Double?) = v?.let { "${Math.round(it * 100)}%" } ?: "—"
    // A failed load is not «no data yet» (review admin #20).
    Text(if (s == null && failed) "$label: " + stringResource(R.string.ad_stats_not_loaded)
        else if (s == null) "$label: " + (stringResource(R.string.ad_no_data_yet))
        else stringResource(R.string.ad_devices_read_of_offers_confirmed, label, s.devices, pct(s.readRate), pct(s.confirmRate)),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ReplaySummary(list: List<ReplayDiff>, ar: Boolean) {
    val gained = list.count { !it.before.offer && it.after.offer }
    val lost = list.count { it.before.offer && !it.after.offer }
    val changed = list.count { it.changed }
    Text(stringResource(R.string.ad_samples_became_a_read_offer, list.size, gained, lost, changed),
        style = MaterialTheme.typography.titleSmall, color = if (lost > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    list.filter { it.changed }.take(15).forEach { d ->
        fun o(x: app.sabbaq.core.engine.SampleReplay.Outcome) = when {
            x.trip -> if (ar) "رحلة جارية" else "trip"
            x.offer -> (if (ar) "عرض" else "offer") + " ${x.minutes ?: "?"}${if (ar) "د" else "m"}" + (x.price?.let { " $it" } ?: "") +
                when (x.payment) {
                    app.sabbaq.core.engine.Payment.CASH -> if (ar) " · نقدًا" else " · cash"
                    app.sabbaq.core.engine.Payment.CARD -> if (ar) " · بطاقة" else " · card"
                    else -> ""
                } + (x.destination?.let { " → " + it.take(30) } ?: "")
            else -> x.miss ?: (if (ar) "ليس عرضًا" else "not an offer")
        }
        Text(stringResource(R.string.ad_replay_change, d.id, d.provider, o(d.before), o(d.after)),
            style = MaterialTheme.typography.bodySmall)
    }
}

/** Who gets a draft first: chosen drivers (the administrator's own phone included) and a share of all drivers. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RolloutDialog(session: AdminSession, p: EnginePolicyRow, onDone: (List<String>, Int, Int?) -> Unit, onDismiss: () -> Unit) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    val me = SupabaseClient.accountId()
    var pilot by remember { mutableStateOf(listOfNotNull(me).associateWith { if (ar) "جوالي" else "My phone" }) }
    var pct by remember { mutableIntStateOf(0) }
    var minApp by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ad_try_policy, p.version)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.ad_pilot_drivers_2), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    pilot.forEach { (id, name) -> SabbaqChip(selected = true, onClick = { pilot = pilot - id }, label = { Text("$name ✕") }) }
                }
                AdminField(stringResource(R.string.ad_add_a_driver_name_or), query, { q -> query = q }, maxLength = 40)
                // One search for what is typed now, after a pause: an older, slower answer no longer replaced the newer
                // and put a wrong driver on the pilot list (audit A6-05).
                LaunchedEffect(query) {
                    val q = query.trim()
                    if (q.length < 2) { found = emptyList(); return@LaunchedEffect }
                    kotlinx.coroutines.delay(300)
                    AdminRepository.driverList(q, DriverFilter.ALL, 0, 5).onSuccess { list -> found = list.items.map { it.id to it.name } }
                        .onFailure { error = session.failureOf(it, if (ar) "تعذر البحث عن السائقين؛ هذا ليس «لا يوجد سائق»." else "Could not search the drivers; this is not «no such driver».").text }
                }
                found.forEach { (id, name) -> TextButton(onClick = { pilot = pilot + (id to name); query = ""; found = emptyList() }) { Text("+ $name") } }
                Text(stringResource(R.string.ad_and_a_share_of_all), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0, 10, 25, 50, 100).forEach { v -> SabbaqChip(selected = pct == v, onClick = { pct = v }, label = { Text("$v%") }) }
                }
                if (pct >= 100) Text(stringResource(R.string.ad_widen_ask_all, p.version), color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
                AdminField(stringResource(R.string.ad_minimum_app_version_code_optional), minApp,
                    { minApp = app.sabbaq.admin.AdminInputs.digits(it).take(10) }, keyboard = KeyboardType.Number, ltr = true)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (pilot.isEmpty() && pct == 0) { error = AdminEngine.rolloutErrorLabel("nobody"); return@TextButton }
                onDone(pilot.keys.toList(), pct, minApp.toIntOrNull()?.takeIf { it > 0 })
            }) { Text(stringResource(app.sabbaq.R.string.sub_trial_start)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(app.sabbaq.R.string.ss_cancel)) } },
    )
}

/**
 * The «reading» part of a draft: what a Jeeny offer without a minutes number becomes, how unknown
 * minutes meet a time condition, and the phrases that stand for minutes. Empty means built-in.
 */
@Composable
private fun ReadingDraft(draft: EngineDraft, onChange: (EngineDraft) -> Unit) {
    val fixed = draft.missingMinutes.trim().toIntOrNull() != null
    Text(stringResource(R.string.ad_jeeny_offer_with_fare_and),
        style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(
            "" to (stringResource(R.string.ad_built_in_unknown)),
            "unknown" to (stringResource(R.string.ad_unknown_2)),
            "skip" to (stringResource(R.string.ad_not_an_offer_reference)),
        ).forEach { (value, label) ->
            SabbaqChip(selected = draft.missingMinutes.trim() == value, onClick = { onChange(draft.copy(missingMinutes = value)) }, label = { Text(label) })
        }
    }
    AdminField(stringResource(R.string.ad_or_treat_it_as_this),
        if (fixed) draft.missingMinutes.trim() else "", { v -> onChange(draft.copy(missingMinutes = app.sabbaq.admin.AdminInputs.digits(v).take(2))) },
        keyboard = KeyboardType.Number, ltr = true)
    Text(stringResource(R.string.ad_unknown_minutes_and_a_time), style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(
            "" to (stringResource(R.string.ad_built_in_does_not_block)),
            "pass" to (stringResource(R.string.ad_does_not_block)),
            "fail" to (stringResource(R.string.ad_rejects_reference)),
        ).forEach { (value, label) ->
            SabbaqChip(selected = draft.unknownTime.trim() == value, onClick = { onChange(draft.copy(unknownTime = value)) }, label = { Text(label) })
        }
    }
    AdminField(stringResource(R.string.ad_phrases_that_mean_minutes_one),
        draft.phrases, { onChange(draft.copy(phrases = it)) }, maxLength = 1200,
        hint = stringResource(R.string.ad_example_less_than_a_minute))
}

/**
 * Schema 6: how offers are decided beyond the driver's conditions, so a decision fault in a published version is fixed
 * without an app update. Every rule starts at the engine's own value.
 */
@Composable
private fun DecisionDraft(draft: EngineDraft, onChange: (EngineDraft) -> Unit) {
    val d = EnginePolicy.DEFAULT.decision
    Text(stringResource(R.string.ad_decision_intro), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    AdminField(stringResource(R.string.ad_destination_hold), draft.destinationHold,
        { v -> onChange(draft.copy(destinationHold = app.sabbaq.admin.AdminInputs.digits(v).take(3))) }, keyboard = KeyboardType.Number, ltr = true,
        hint = stringResource(R.string.ad_built_in_2) + d.destinationHoldMs)
    AdminField(stringResource(R.string.ad_max_holds), draft.maxHolds,
        { v -> onChange(draft.copy(maxHolds = app.sabbaq.admin.AdminInputs.digits(v).take(1))) }, keyboard = KeyboardType.Number, ltr = true,
        hint = stringResource(R.string.ad_built_in_2) + d.maxHolds)
    AdminField(stringResource(R.string.ad_zone_hold), draft.zoneHold,
        { v -> onChange(draft.copy(zoneHold = app.sabbaq.admin.AdminInputs.digits(v).take(3))) }, keyboard = KeyboardType.Number, ltr = true,
        hint = stringResource(R.string.ad_built_in_2) + d.zoneHoldMs)
    AdminField(stringResource(R.string.ad_zone_holds), draft.zoneHolds,
        { v -> onChange(draft.copy(zoneHolds = app.sabbaq.admin.AdminInputs.digits(v).take(1))) }, keyboard = KeyboardType.Number, ltr = true,
        hint = stringResource(R.string.ad_built_in_2) + d.zoneHolds)
    AdminField(stringResource(R.string.ad_clock_tamper_hours), draft.clockTamperHours,
        { v -> onChange(draft.copy(clockTamperHours = app.sabbaq.admin.AdminInputs.digits(v).take(2))) }, keyboard = KeyboardType.Number, ltr = true,
        hint = stringResource(R.string.ad_built_in_2) + d.clockTamperHours)
    EnginePolicy.DecisionRules.FLAGS.keys.forEach { key ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(AdminEngine.decisionLabel(key), modifier = Modifier.weight(1f))
            Switch(checked = draft.decisionFlags[key] != false, modifier = Modifier.testTag("admin-engine-decision-$key"),
                onCheckedChange = { on -> onChange(draft.copy(decisionFlags = draft.decisionFlags + (key to on))) })
        }
    }
    AdminField(stringResource(R.string.ad_place_terms), draft.placeTerms, { onChange(draft.copy(placeTerms = it)) }, maxLength = 4000,
        hint = stringResource(R.string.ad_place_terms_hint))
}

/**
 * Schema 5 (docs/REMOTE_ENGINE_V5.md): how a tap is aimed and sent, and ride-app screens described as data. The
 * profiles are checked as typed with the phones' own parser, and a new profile should go out as «shadow» first.
 */
@Composable
private fun ScreensDraft(draft: EngineDraft, onChange: (EngineDraft) -> Unit) {
    val tap = EnginePolicy.DEFAULT.tap
    Text(stringResource(R.string.ad_tapping), style = MaterialTheme.typography.titleSmall)
    AdminField(stringResource(R.string.ad_how_many_parents_the_accept),
        draft.tapClimb, { v -> onChange(draft.copy(tapClimb = app.sabbaq.admin.AdminInputs.digits(v).take(1))) }, keyboard = KeyboardType.Number, ltr = true,
        hint = (stringResource(R.string.ad_built_in_2)) + tap.climbHops)
    AdminField(stringResource(R.string.ad_tallest_tap_target_as_a),
        draft.tapShare, { v -> onChange(draft.copy(tapShare = app.sabbaq.admin.AdminInputs.normalizeDigits(v).filter { it in '0'..'9' || it == '.' }.take(4))) }, keyboard = KeyboardType.Decimal, ltr = true,
        hint = (stringResource(R.string.ad_built_in_anything_taller_is, tap.maxTargetShare)))
    AdminField(stringResource(R.string.ad_tap_method_order), draft.tapMethods, { onChange(draft.copy(tapMethods = it)) }, ltr = true,
        hint = (stringResource(R.string.ad_built_in_2)) + tap.methods.joinToString(", ") + (stringResource(R.string.ad_semantic_the_node_parent_its)))
    AdminField(stringResource(R.string.ad_root_write), draft.tapRootWrite, { onChange(draft.copy(tapRootWrite = it.trim().lowercase().take(9))) }, ltr = true,
        hint = stringResource(R.string.ad_root_write_hint, tap.rootWrite))
    AdminField(stringResource(R.string.ad_cycle), draft.tapCycle, { onChange(draft.copy(tapCycle = it.trim().lowercase().take(7))) }, ltr = true,
        hint = stringResource(R.string.ad_cycle_hint, tap.cycle))
    Text(stringResource(R.string.ad_screen_profiles_json), style = MaterialTheme.typography.titleSmall)
    Text(stringResource(R.string.ad_each_profile_describes_a_ride),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    AdminField(stringResource(R.string.ad_profiles), draft.profiles, { onChange(draft.copy(profiles = it)) }, maxLength = 40_000, ltr = true,
        hint = stringResource(R.string.ad_a_json_array_up_to))
    Text(stringResource(R.string.ad_zones_and_places), style = MaterialTheme.typography.titleSmall)
    val z = EnginePolicy.DEFAULT.zones
    listOf(
        Triple("unknown_exclude_radius_km", stringResource(R.string.ad_avoided_zone_distance_that_makes), z.unknownExcludeRadiusKm.toString()),
        Triple("verdict_ttl_ms", stringResource(R.string.ad_how_long_a_destination_verdict), z.verdictTtlMs.toString()),
        Triple("region_deg", stringResource(R.string.ad_farthest_address_result_accepted_from), z.regionDeg.toString()),
        Triple("geocode_order", stringResource(R.string.ad_address_lookup_order), z.geocodeOrder.joinToString(", ")),
        Triple("corridor_every_ms", stringResource(R.string.ad_refresh_street_names_on_the), z.corridorEveryMs.toString()),
    ).forEach { (key, label, builtIn) ->
        AdminField(label, draft.zones[key].orEmpty(), { v -> onChange(draft.copy(zones = draft.zones + (key to v))) }, ltr = true,
            hint = (stringResource(R.string.ad_built_in_2)) + builtIn)
    }
    TextButton(onClick = { onChange(draft.copy(profiles = AdminEngine.PROFILE_EXAMPLE)) }) {
        Text(stringResource(R.string.ad_insert_an_example_jeeny_24))
    }
}
