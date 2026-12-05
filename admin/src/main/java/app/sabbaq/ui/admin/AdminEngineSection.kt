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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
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
import app.sabbaq.admin.AdminFleet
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
    // The policies, their numbers and one action at a time live in [AdminEngineState] (Gemini 279 #211).
    val engine = remember { AdminEngineState({ AdminEngine.policies() }, { AdminEngine.stats(24) }) }
    val policies = engine.policies
    val stats = engine.stats
    var reload by remember { mutableIntStateOf(0) }
    val busy = engine.busy
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    // Saved across leaving the page and the idle lock (review admin #19); [draftSource] is what it was started from,
    // so replacing an edited draft asks first.
    var draft by rememberSaveable(stateSaver = DraftSaver) { mutableStateOf(EngineDraft.blank()) }
    var draftSource by rememberSaveable(stateSaver = DraftSaver) { mutableStateOf(EngineDraft.blank()) }
    var replaceAsk by remember { mutableStateOf<EngineDraft?>(null) }
    val statsFailed = engine.statsFailed
    val policiesFailed = engine.policiesFailed
    var widenAsk by remember { mutableStateOf<Pair<EnginePolicyRow, Int>?>(null) }
    var part by rememberSaveable { mutableStateOf(DraftPart.JEENY) }
    var draftErrors by remember { mutableStateOf<List<String>>(emptyList()) }
    var replay by remember { mutableStateOf<List<ReplayDiff>?>(null) }
    var rolloutFor by remember { mutableStateOf<EnginePolicyRow?>(null) }
    var promoteFor by remember { mutableStateOf<EnginePolicyRow?>(null) }
    var rollbackFor by remember { mutableStateOf<EnginePolicyRow?>(null) }
    var dropsAsk by remember { mutableStateOf<DropsAsk?>(null) }
    // The reason a rollback is kept with (audit 21 HIGH-02: it was always sent empty).
    var rollbackReason by rememberSaveable { mutableStateOf("") }
    // One-tap emergency block of a ride-app version (HIGH-02.3).
    var blockApp by rememberSaveable { mutableStateOf("jeeny") }
    var blockVersion by rememberSaveable { mutableStateOf("") }
    var blockAsk by remember { mutableStateOf(false) }
    // What the saved draft would drop from the active one, said at the save (HIGH-03.4).
    var savedDrops by remember { mutableStateOf<List<String>>(emptyList()) }

    LaunchedEffect(reload) {
        // Both at once (MED-03.3: one after the other).
        val (pol, st) = engine.load()
        pol?.let { notice = session.failureOf(it, if (ar) "تعذر تحميل سياسات المحرك." else "Could not load the engine policies.") }
        st?.let { notice = session.failureOf(it, if (ar) "تعذر تحميل أرقام السياسات." else "Could not load the policies' numbers.") }
    }
    val active = policies?.firstOrNull { it.status == "active" }
    fun putDraft(next: EngineDraft) { draft = next; draftSource = next; replay = null; draftErrors = emptyList() }
    // An edited draft is not replaced without a yes.
    fun replaceDraft(next: EngineDraft) { if (draft == draftSource) putDraft(next) else replaceAsk = next }
    val candidate = policies?.firstOrNull { it.candidate }
    fun act(done: String, call: suspend () -> Result<String?>) {
        scope.launch {
            engine.act {
                call().fold({ err -> notice = if (err == null) success(done).also { reload++ } else failure(AdminEngine.rolloutErrorLabel(err)) },
                    { notice = session.failureOf(it, if (ar) "تعذر تنفيذ الإجراء." else "Could not do it.") })
            }
        }
    }
    // A rollout or promotion the server refuses because it would drop live content (0098) asks before sending it anyway.
    fun engineAct(done: String, call: suspend (allowDrop: Boolean) -> Result<EngineRefusal?>) {
        scope.launch {
            engine.act {
                call(false).fold({ r ->
                    when {
                        r == null -> { notice = success(done); reload++ }
                        r.error == "drops_live" -> dropsAsk = DropsAsk(r.dropped, done, call)
                        else -> notice = failure(AdminEngine.rolloutErrorLabel(r.error))
                    }
                }, { notice = session.failureOf(it, if (ar) "تعذر تنفيذ الإجراء." else "Could not do it.") })
            }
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

        // Stop a ride-app version at once (HIGH-02.3): the active policy with a «block» profile for it, saved and sent to
        // every phone after one confirmation, instead of five screens of editing during an incident.
        item(key = "emergency") {
            SabbaqCard(title = stringResource(R.string.ad_engine_block_title), subtitle = stringResource(R.string.ad_engine_block_sub)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AdminEngine.BLOCK_APPS.forEach { a -> SabbaqChip(selected = blockApp == a, onClick = { blockApp = a }, label = { Text(AdminFleet.appName(a, ar)) }) }
                }
                AdminField(stringResource(R.string.ad_engine_block_version), blockVersion, { blockVersion = app.sabbaq.admin.AdminInputs.normalizeDigits(it).take(20) },
                    ltr = true, maxLength = 20, modifier = Modifier.testTag("admin-engine-block-version"))
                SabbaqButton(stringResource(R.string.ad_engine_block_btn), style = SabbaqButtonStyle.Destructive, enabled = !busy,
                    modifier = Modifier.testTag("admin-engine-block"), onClick = {
                        if (AdminEngine.emergencyBlock(active, blockApp, blockVersion, ar) == null)
                            notice = failure(if (ar) "اكتب النسخة أرقامًا ونقاطًا كما تظهر (مثل 24.1.0)." else "Write the version as digits and dots as shown (like 24.1.0).")
                        else blockAsk = true
                    })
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
                            val builtIn = app.sabbaq.admin.AdminEngine.timingValue(EnginePolicy.DEFAULT.timing, key)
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
                            engine.act {
                                AdminEngine.replay(current, next).fold({ replay = it }, { notice = session.failureOf(it, if (ar) "تعذر تحميل العيّنات." else "Could not load the samples.") })
                            }
                        }
                    })
                replay?.let { list -> ReplaySummary(list, ar) }
                // What the draft changes against the active policy, live (§8.1).
                val diff = remember(draft, active) { AdminEngine.bodyDiff(active?.body, draft.body()) }
                if (diff.isNotEmpty()) {
                    Text(stringResource(R.string.ad_engine_diff_title, diff.size), style = MaterialTheme.typography.labelLarge)
                    diff.take(30).forEach { d ->
                        Text(d, style = MaterialTheme.typography.bodySmall, color = when (d.first()) {
                            '+' -> MaterialTheme.colorScheme.primary; '−' -> MaterialTheme.colorScheme.error; else -> MaterialTheme.colorScheme.tertiary })
                    }
                }
                // A signed package pasted from publish_engine.py (§8.2), checked by the phones' rules before saving.
                AdminField(stringResource(R.string.ad_engine_code_json), draft.codeJson, { draft = draft.copy(codeJson = it.take(4000)) },
                    maxLength = 4000, ltr = true, singleLine = false, minLines = 3, textStyle = monoStyle)
                CodeEngineCard()
                ShadowComparisonCard()
                // The source policy's code package can be taken back alone (HIGH-02.2): it was put back in every draft.
                if ("code" in draft.passthrough) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.ad_engine_drop_code), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    androidx.compose.material3.Switch(checked = draft.dropCode, onCheckedChange = { draft = draft.copy(dropCode = it) })
                }
                if (savedDrops.isNotEmpty()) Text(stringResource(R.string.ad_engine_saved_drops, savedDrops.joinToString("، ") { AdminEngine.droppedLabel(it) }),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                SabbaqButton(stringResource(R.string.ad_save_the_draft), enabled = !busy, busy = busy, busyText = stringResource(app.sabbaq.R.string.ma_logout_saving_btn),
                    modifier = Modifier.testTag("admin-engine-save"), onClick = {
                        scope.launch {
                            engine.act {
                                AdminEngine.saveWithDrops(draft).fold({ s ->
                                    draftErrors = s.errors
                                    savedDrops = s.dropped
                                    if (s.version != null) { draftSource = draft; notice = success(if (ar) "حُفظت المسودة ${s.version}. أرسلها للتجربة من السجل أدناه." else "Saved draft ${s.version}. Send it to a trial from the history below."); reload++ }
                                    else notice = failure(if (ar) "رُفضت المسودة؛ الأسباب تحتها." else "The draft was refused; the reasons are below it.")
                                }, { notice = session.failureOf(it, if (ar) "تعذر الحفظ." else "Could not save.") })
                            }
                        }
                    })
            }
        }

        item(key = "history") {
            SabbaqCard(title = stringResource(R.string.ad_drafts_and_history)) {
                val list = policies
                // A failed load is its own state, not a notice that may be about something else (MED-03.3).
                if (list == null && policiesFailed) {
                    Text(stringResource(R.string.ad_engine_policies_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    SabbaqButton(stringResource(app.sabbaq.R.string.ss_retry), onClick = { reload++ }, fillWidth = false)
                }
                else if (list == null) Text(stringResource(app.sabbaq.R.string.ref_loading))
                else if (list.isEmpty()) Text(stringResource(R.string.ad_no_policies_yet))
                list?.forEach { p ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("${p.version} · ${AdminEngine.statusLabel(p.status)}" + (p.note?.let { " · $it" } ?: ""), style = MaterialTheme.typography.titleSmall)
                        // When it ended, beside why (DEAD-03: endedAt was read and never shown).
                        Text(listOfNotNull(p.createdBy, formatDateTime(p.createdAt), p.endedAt?.let { stringResource(R.string.ad_engine_ended, formatDateTime(it)) }, p.endReason).joinToString(" · "),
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
        // The reason is asked with the rollback and kept in the audit log and on the policy (HIGH-02.4).
        androidx.compose.material3.AlertDialog(onDismissRequest = { rollbackFor = null },
            title = { Text(stringResource(R.string.ad_roll_back_policy, p.version)) },
            text = {
                androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(if (p.status == "active") stringResource(R.string.ad_every_phone_returns_at_once) else stringResource(R.string.ad_the_trial_s_phones_return))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(R.string.ad_rb_reason_confirm, R.string.ad_rb_reason_read, R.string.ad_rb_reason_complaints, R.string.ad_rb_reason_wrong).forEach { r ->
                            val text = stringResource(r)
                            SabbaqChip(selected = rollbackReason == text, onClick = { rollbackReason = text }, label = { Text(text, maxLines = 1) })
                        }
                    }
                    AdminField(stringResource(R.string.ad_rb_reason), rollbackReason, { rollbackReason = it.take(200) }, maxLength = 200)
                }
            },
            confirmButton = {
                TextButton(enabled = rollbackReason.trim().length >= 3, onClick = {
                    val reason = rollbackReason.trim()
                    rollbackFor = null; rollbackReason = ""
                    act(if (ar) "تم التراجع عن السياسة ${p.version}." else "Policy ${p.version} rolled back.") { AdminEngine.rollback(p.version, reason) }
                }) { Text(stringResource(R.string.ad_roll_back), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { rollbackFor = null }) { Text(stringResource(app.sabbaq.R.string.ss_cancel)) } })
    }
    if (blockAsk) {
        val app = blockApp; val version = blockVersion.trim()
        AdminConfirm(stringResource(R.string.ad_engine_block_title), stringResource(R.string.ad_engine_block_q, AdminFleet.appName(app, ar), version),
            stringResource(R.string.ad_engine_block_btn), onConfirm = {
                blockAsk = false
                val d = AdminEngine.emergencyBlock(active, app, version, ar) ?: return@AdminConfirm
                scope.launch {
                    engine.act {
                        AdminEngine.saveWithDrops(d).fold({ s ->
                            val v = s.version
                            if (v == null) { draftErrors = s.errors; notice = failure(if (ar) "رُفض ملف الحظر: ${s.errors.joinToString("، ") { AdminEngine.errorLabel(it) }}" else "The block was refused: ${s.errors.joinToString(", ") { AdminEngine.errorLabel(it) }}") }
                            else AdminEngine.rollout(v, emptyList(), 100, null).fold({ r ->
                                notice = if (r == null) success(if (ar) "أُرسل الحظر (السياسة $v) لكل الهواتف؛ لا نقر على $version حتى يُرفع." else "The block (policy $v) went to every phone; no tap on $version until it is lifted.")
                                    else failure(AdminEngine.rolloutErrorLabel(r.error))
                                blockVersion = ""; reload++
                            }, { notice = session.failureOf(it, if (ar) "حُفظ الحظر ولم يُطرح؛ اطرحه من السجل." else "Saved but not sent; send it from the history.") })
                        }, { notice = session.failureOf(it, if (ar) "تعذر الحظر." else "Could not block.") })
                    }
                }
            }, onDismiss = { blockAsk = false }, destructive = true)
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
    // What it carries (HIGH-02.1): its code package, its screen profiles, and whether the guard still watches it.
    p.code?.let { (v, mode) -> Text(stringResource(R.string.ad_engine_has_code, v, mode), style = MaterialTheme.typography.bodySmall) }
    p.profiles.forEach { pr ->
        Text(stringResource(R.string.ad_engine_profile_line, ltr(pr.id), AdminFleet.appName(pr.app, app.sabbaq.LocaleManager.isArabic()), ltr(pr.versions), pr.mode),
            style = MaterialTheme.typography.bodySmall, color = if (pr.mode == "block") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
    p.guardedUntil()?.let { Text(stringResource(R.string.ad_engine_guarded_until, formatDateTime(it)), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant) }
    // Where the guard stands on a rollout (NAIVE-02): when it began and when it is judged.
    p.rolloutAt?.takeIf { p.candidate }?.let { at ->
        Text(stringResource(R.string.ad_engine_rollout_since, formatDateTime(at)) +
            (p.judgedAt()?.let { " · " + stringResource(if (p.dropsAck) R.string.ad_engine_judged_drop else R.string.ad_engine_judged_now, formatDateTime(it)) } ?: ""),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun StatsLine(label: String, s: EngineStats?, failed: Boolean) {
    fun pct(v: Double?) = v?.let { "${Math.round(it * 100)}%" } ?: "—"
    // A failed load is not «no data yet» (review admin #20).
    Text(if (s == null && failed) "$label: " + stringResource(R.string.ad_stats_not_loaded)
        else if (s == null) "$label: " + (stringResource(R.string.ad_no_data_yet))
        // The confirmed share with its 95 % Wilson range while the count is small (§7.1), as the guard judges it (0097).
        else stringResource(R.string.ad_devices_read_of_offers_confirmed, label, s.devices, pct(s.readRate),
            app.sabbaq.admin.AppStats.pctRange(s.confirmed, s.confirmed + s.unconfirmed)),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ReplaySummary(all: List<ReplayDiff>, ar: Boolean) {
    // By ride app, and the offers the draft loses first, in red (§8.1).
    var appFilter by remember { mutableStateOf<String?>(null) }
    val apps = all.map { it.provider }.distinct()
    if (apps.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        (listOf<String?>(null) + apps).forEach { p ->
            SabbaqChip(selected = appFilter == p, onClick = { appFilter = p }, label = { Text(p?.let { AdminFleet.appName(it, ar) } ?: stringResource(app.sabbaq.R.string.afe_target_all)) })
        }
    }
    val list = all.filter { appFilter == null || it.provider == appFilter }
    val gained = list.count { !it.before.offer && it.after.offer }
    val lost = list.count { it.before.offer && !it.after.offer }
    val changed = list.count { it.changed }
    Text(stringResource(R.string.ad_samples_became_a_read_offer, list.size, gained, lost, changed),
        style = MaterialTheme.typography.titleSmall, color = if (lost > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    // Screens that are no offer (a trip, or nothing the reader took for one) that the draft reads as offers (Gemini 279
    // #138): the false positives, apart from the offers gained, since each is a tap where there is no offer.
    val falseOffers = list.count { app.sabbaq.core.engine.SampleReplay.harm(it.before, it.after) == "not_an_offer_made_offer" }
    if (falseOffers > 0) Text(stringResource(R.string.ad_replay_false_offers, falseOffers),
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error)
    list.filter { it.changed }.sortedByDescending { it.before.offer && !it.after.offer }.take(15).forEach { d ->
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
            style = MaterialTheme.typography.bodySmall,
            color = if (d.before.offer && !d.after.offer) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    }
}

/**
 * The code engine on the phones in 24 hours (§8.2): per policy, how many loaded the package, ran it live, agreed with
 * the built-in engine, differed, failed to load or were blocked; a high failure says to take the package back.
 */
@Composable
private fun CodeEngineCard() {
    var rows by remember { mutableStateOf<Result<List<AdminEngine.CodeOutcome>>?>(null) }
    LaunchedEffect(Unit) { rows = AdminEngine.codeStats(24) }
    val r = rows ?: return
    r.onSuccess { list ->
        if (list.isEmpty()) return@onSuccess
        Text(stringResource(R.string.ad_engine_code_stats), style = MaterialTheme.typography.labelLarge)
        list.groupBy { it.tag }.forEach { (tag, outs) ->
            val failed = outs.filter { it.outcome in setOf("rc_load_fail", "rc_blocked", "rc_read_fail", "rc_machine_fail") }.sumOf { it.n }
            Text("$tag: " + outs.joinToString(" · ") { "${it.outcome.removePrefix("rc_")} ${it.n}" },
                style = MaterialTheme.typography.bodySmall, color = if (failed > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    r.onFailure { Text(stringResource(R.string.ad_engine_code_stats_failed), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
}

/**
 * The package in shadow against the built-in engine on the same screen (owner 2026-12-02): per policy, how often they
 * agree, on how many devices, how fast the package reads, and which field differed. The administrator moves a package
 * to «live» from these numbers; nothing promotes it by itself.
 */
@Composable
private fun ShadowComparisonCard() {
    val ar = LocaleManager.isArabic()
    var days by remember { mutableIntStateOf(1) }
    var reload by remember { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf<Result<List<AdminEngine.ShadowRow>>?>(null) }
    LaunchedEffect(days, reload) { rows = null; rows = AdminEngine.shadowReport(days * 24) }
    Text(stringResource(R.string.ad_engine_shadow_title), style = MaterialTheme.typography.labelLarge)
    Text(stringResource(R.string.ad_engine_shadow_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(1, 7).forEach { d -> SabbaqChip(selected = days == d, onClick = { days = d }, label = { Text(stringResource(if (d == 1) R.string.ad_engine_shadow_day else R.string.ad_engine_shadow_week)) }) }
    }
    val r = rows ?: return Text(stringResource(R.string.ad_engine_shadow_loading), style = MaterialTheme.typography.bodySmall)
    r.onSuccess { list ->
        if (list.isEmpty()) Text(stringResource(R.string.ad_engine_shadow_none), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        list.forEach { row ->
            val (first, second) = AdminEngine.shadowLines(row, ar)
            Text(first, style = MaterialTheme.typography.bodySmall)
            if (second != null) Text(second, style = MaterialTheme.typography.bodySmall,
                color = if ((row.fields["decision"] ?: 0) > 0 || (row.fields["accept_target"] ?: 0) > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    r.onFailure {
        Text(stringResource(R.string.ad_engine_shadow_failed), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        TextButton(onClick = { reload++ }) { Text(stringResource(app.sabbaq.R.string.ss_retry)) }
    }
}

/** Who gets a draft first: chosen drivers (the administrator's own phone included) and a share of all drivers. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RolloutDialog(session: AdminSession, p: EnginePolicyRow, onDone: (List<String>, Int, Int?) -> Unit, onDismiss: () -> Unit) {
    val ar = LocaleManager.isArabic()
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
            // Scrolls: with several pilot drivers the shares and the error left the screen (audit 21 MED-03.2).
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
        hint = stringResource(R.string.ad_example_less_than_a_minute), singleLine = false, minLines = 4)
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
        hint = stringResource(R.string.ad_place_terms_hint), singleLine = false, minLines = 4)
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
    // Lines and a fixed-width face for a JSON array of up to 40 000 characters (audit 21 HIGH-03.1), and a check that
    // formats it and names the first fault before saving.
    AdminField(stringResource(R.string.ad_profiles), draft.profiles, { onChange(draft.copy(profiles = it)) }, maxLength = 40_000, ltr = true,
        hint = stringResource(R.string.ad_a_json_array_up_to), singleLine = false, minLines = 10, textStyle = monoStyle)
    val ctx = androidx.compose.ui.platform.LocalContext.current
    TextButton(enabled = draft.profiles.isNotBlank(), onClick = {
        AdminEngine.formatProfiles(draft.profiles).fold({ (text, errors) ->
            onChange(draft.copy(profiles = text))
            AdminToast.show(if (errors.isEmpty()) success(ctx.getString(R.string.ad_profiles_ok)) else failure(errors.take(5).joinToString("\n") { AdminEngine.errorLabel(it) }))
        }, { AdminToast.show(failure(ctx.getString(R.string.ad_profiles_not_json) + " " + (it.message ?: ""))) })
    }) { Text(stringResource(R.string.ad_profiles_format)) }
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
