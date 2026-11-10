package app.sabbaq.ui.admin

import app.sabbaq.ui.SabbaqChip
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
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
import app.sabbaq.admin.EngineStats
import app.sabbaq.admin.ReplayDiff
import app.sabbaq.core.engine.EnginePolicy
import app.sabbaq.network.SupabaseClient
import app.sabbaq.ui.SabbaqAnimatedMessage
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import app.sabbaq.ui.SabbaqTone
import kotlinx.coroutines.launch

private enum class DraftPart(val prefixes: List<String>) {
    JEENY(listOf("jeeny.")), BOLT(listOf("bolt.")), PETRA(listOf("petra.")), CONFIRM(listOf("verify.", "host.")),
    // Schema 4's lists had no place here: trip mode, the phone makers' settings screens and the maps buttons.
    MORE(listOf("trip.", "setup.", "maps.")),
    READING(emptyList()), TIMING(emptyList()), SWITCHES(emptyList()),
    SCREENS(emptyList()),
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
    var draft by remember { mutableStateOf(EngineDraft(switches = EnginePolicy.SWITCHES.associateWith { true })) }
    var part by rememberSaveable { mutableStateOf(DraftPart.JEENY) }
    var draftErrors by remember { mutableStateOf<List<String>>(emptyList()) }
    var replay by remember { mutableStateOf<List<ReplayDiff>?>(null) }
    var rolloutFor by remember { mutableStateOf<EnginePolicyRow?>(null) }
    var promoteFor by remember { mutableStateOf<EnginePolicyRow?>(null) }
    var rollbackFor by remember { mutableStateOf<EnginePolicyRow?>(null) }

    LaunchedEffect(reload) {
        AdminEngine.policies().fold({ policies = it }, { notice = session.failureOf(it, if (ar) "تعذر تحميل سياسات المحرك." else "Could not load the engine policies.") })
        AdminEngine.stats(24).onSuccess { stats = it }
    }
    val active = policies?.firstOrNull { it.status == "active" }
    val candidate = policies?.firstOrNull { it.candidate }
    fun act(done: String, call: suspend () -> Result<String?>) {
        scope.launch {
            busy = true
            call().fold({ err -> notice = if (err == null) success(done).also { reload++ } else failure(AdminEngine.rolloutErrorLabel(err)) },
                { notice = session.failureOf(it, if (ar) "تعذر تنفيذ الإجراء." else "Could not do it.") })
            busy = false
        }
    }

    LazyColumn(Modifier.fillMaxSize().testTag("admin-engine"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "live") {
            SabbaqCard(title = if (ar) "المحرك عن بعد" else "Remote engine", icon = Icons.Outlined.Build,
                subtitle = if (ar) "كلمات ومعرّفات ما يقرؤه المحرك وتوقيتاته ومفاتيحه، تُنشر بلا تحديث للتطبيق: تجربة على سائقين تختارهم، ثم نسبة من السائقين، ثم الجميع. يتراجع الخادم وحده عن أي سياسة تقرأ أو تؤكد أسوأ من بقية الأسطول بـ15 نقطة."
                    else "What the engine reads, its timings and switches, published without an app update: chosen drivers, then a share, then everyone. The server rolls back by itself any policy that reads or confirms 15 points worse than the fleet.") {
                SabbaqAnimatedMessage(notice?.text, notice?.tone ?: SabbaqTone.Info)
                Text(if (ar) "المعتمدة لكل الهواتف" else "Active for every phone", style = MaterialTheme.typography.labelLarge)
                if (active == null) Text(if (ar) "لا شيء: القيم المدمجة في التطبيق (المرجع)." else "None: the values built into the app (reference).",
                    style = MaterialTheme.typography.bodyMedium)
                else PolicyLine(active, stats)
                StatsLine(if (ar) "القيم المدمجة" else "Built-in", stats.firstOrNull { it.tag == "ep0" })
                if (active != null) SabbaqButton(if (ar) "تراجع عن المعتمدة" else "Roll back the active one", style = SabbaqButtonStyle.Destructive,
                    enabled = !busy, onClick = { rollbackFor = active })
                HorizontalDivider()
                Text(if (ar) "قيد التجربة" else "Being tried", style = MaterialTheme.typography.labelLarge)
                if (candidate == null) Text(if (ar) "لا شيء." else "None.", style = MaterialTheme.typography.bodyMedium)
                else {
                    PolicyLine(candidate, stats)
                    Text(if (ar) "توسيع الطرح:" else "Widen the rollout:", style = MaterialTheme.typography.labelMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(10, 25, 50, 100).forEach { pct ->
                            SabbaqChip(selected = candidate.rolloutPct == pct, enabled = !busy, label = { Text("$pct%") }, onClick = {
                                act(if (ar) "صارت تصل إلى $pct% من السائقين." else "Now reaching $pct% of drivers.") {
                                    AdminEngine.rollout(candidate.version, candidate.pilot, pct, candidate.minAppCode)
                                }
                            })
                        }
                    }
                    SabbaqButton(if (ar) "اعتمدها لكل الهواتف" else "Make it active for every phone", enabled = !busy, onClick = { promoteFor = candidate })
                    SabbaqButton(if (ar) "أوقف التجربة" else "Stop the trial", style = SabbaqButtonStyle.Destructive, enabled = !busy, onClick = { rollbackFor = candidate })
                }
                SabbaqButton(if (ar) "تحديث" else "Refresh", style = SabbaqButtonStyle.Secondary, enabled = !busy, onClick = { reload++ })
            }
        }

        item(key = "draft") {
            SabbaqCard(title = if (ar) "مسودة جديدة" else "New draft", icon = Icons.Outlined.Tune,
                subtitle = if (ar) "أضف أو احذف كلمات ومعرّفات (افصل بفاصلة)، وعدّل التوقيتات والمفاتيح. الفارغ يبقى كما هو في التطبيق."
                    else "Add or remove words and ids (comma separated), change timings and switches. Empty keeps the app's value.") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = active != null, onClick = { active?.let { draft = EngineDraft.of(it.body); replay = null; draftErrors = emptyList() } }) {
                        Text(if (ar) "ابدأ من المعتمدة" else "Start from the active one")
                    }
                    TextButton(onClick = { draft = EngineDraft(switches = EnginePolicy.SWITCHES.associateWith { true }); replay = null; draftErrors = emptyList() }) {
                        Text(if (ar) "ابدأ من الصفر" else "Start empty")
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DraftPart.entries.forEach { p ->
                        SabbaqChip(selected = part == p, onClick = { part = p }, modifier = Modifier.testTag("admin-engine-part-${p.name.lowercase()}"), label = {
                            Text(when (p) {
                                DraftPart.JEENY -> if (ar) "جيني" else "Jeeny"; DraftPart.BOLT -> if (ar) "بولت" else "Bolt"
                                DraftPart.PETRA -> if (ar) "بترا" else "Petra"; DraftPart.TIMING -> if (ar) "التوقيتات" else "Timings"
                                DraftPart.CONFIRM -> if (ar) "التأكيد والإشارة" else "Confirm & signal"
                                DraftPart.READING -> if (ar) "القراءة" else "Reading"
                                DraftPart.SWITCHES -> if (ar) "المفاتيح" else "Switches"
                                DraftPart.MORE -> if (ar) "وضع الرحلة والإعدادات والخرائط" else "Trip mode, settings & maps"
                                DraftPart.SCREENS -> if (ar) "النقر وملفات الشاشات" else "Taps & screen profiles"
                            })
                        })
                    }
                }
                when (part) {
                    DraftPart.TIMING -> {
                        AdminField(if (ar) "إعادة قراءة العرض الناقص بعد (مللي ثانية، حتى 3)" else "Re-read a half-read offer after (ms, up to 3)",
                            draft.rereads, { draft = draft.copy(rereads = it) }, hint = if (ar) "المدمج: 50، 150، 400 · كل قيمة 50–2000" else "Built-in: 50, 150, 400 · each 50–2000", ltr = true)
                        EnginePolicy.TIMING_BOUNDS.forEach { (key, range) ->
                            val builtIn = EnginePolicy.DEFAULT.timing.value(key)
                            AdminField(AdminEngine.timingLabel(key) + (if (ar) " (مللي ثانية)" else " (ms)"), draft.timing[key].orEmpty(),
                                { v -> draft = draft.copy(timing = draft.timing + (key to v.filter(Char::isDigit))) }, keyboard = KeyboardType.Number, ltr = true,
                                hint = (if (ar) "المدمج: $builtIn · المسموح ${range.first}–${range.last}" else "Built-in: $builtIn · allowed ${range.first}–${range.last}"))
                        }
                    }
                    DraftPart.READING -> ReadingDraft(draft, ar) { draft = it }
                    DraftPart.SCREENS -> ScreensDraft(draft, ar) { draft = it }
                    DraftPart.SWITCHES -> EnginePolicy.SWITCHES.forEach { key ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(AdminEngine.switchLabel(key), modifier = Modifier.weight(1f))
                            Switch(checked = draft.switches[key] != false, onCheckedChange = { on -> draft = draft.copy(switches = draft.switches + (key to on)) })
                        }
                    }
                    else -> EnginePolicy.LISTS.filterKeys { k -> part.prefixes.any { k.startsWith(it) } }.forEach { (key, spec) ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(AdminEngine.listLabel(key), style = MaterialTheme.typography.titleSmall)
                            Text((if (ar) "المدمج: " else "Built-in: ") + spec.base.take(10).joinToString("، ") + if (spec.base.size > 10) " … (${spec.base.size})" else "",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            AdminField(if (ar) "إضافة" else "Add", draft.adds[key].orEmpty(), { v -> draft = draft.copy(adds = draft.adds + (key to v)) },
                                maxLength = 2500, ltr = spec.kind == EnginePolicy.Kind.ID)
                            AdminField(if (ar) "حذف" else "Remove", draft.removes[key].orEmpty(), { v -> draft = draft.copy(removes = draft.removes + (key to v)) },
                                maxLength = 2500, ltr = spec.kind == EnginePolicy.Kind.ID)
                            HorizontalDivider()
                        }
                    }
                }
                AdminField(if (ar) "ملاحظة (ما الذي تصلحه هذه المسودة)" else "Note (what this draft fixes)", draft.note, { draft = draft.copy(note = it) }, maxLength = 300)
                draftErrors.forEach { Text("• " + AdminEngine.errorLabel(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                SabbaqButton(if (ar) "جرّب على عيّنات الشاشات" else "Try on the screen samples", icon = Icons.Outlined.Science, style = SabbaqButtonStyle.Secondary,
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
                SabbaqButton(if (ar) "احفظ المسودة" else "Save the draft", enabled = !busy, busy = busy, busyText = if (ar) "جارٍ الحفظ…" else "Saving…",
                    modifier = Modifier.testTag("admin-engine-save"), onClick = {
                        scope.launch {
                            busy = true
                            AdminEngine.save(draft).fold({ (version, errors) ->
                                draftErrors = errors
                                if (version != null) { notice = success(if (ar) "حُفظت المسودة $version. أرسلها للتجربة من السجل أدناه." else "Saved draft $version. Send it to a trial from the history below."); reload++ }
                            }, { notice = session.failureOf(it, if (ar) "تعذر الحفظ." else "Could not save.") })
                            busy = false
                        }
                    })
            }
        }

        item(key = "history") {
            SabbaqCard(title = if (ar) "المسودات والسجل" else "Drafts and history", icon = Icons.Outlined.History) {
                val list = policies
                if (list == null) Text(if (ar) "جارٍ التحميل…" else "Loading…")
                else if (list.isEmpty()) Text(if (ar) "لا سياسات بعد." else "No policies yet.")
                list?.forEach { p ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("${p.version} · ${AdminEngine.statusLabel(p.status)}" + (p.note?.let { " · $it" } ?: ""), style = MaterialTheme.typography.titleSmall)
                        Text(listOfNotNull(p.createdBy, formatDateTime(p.createdAt), p.endReason).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (p.status == "draft" && candidate == null) TextButton(enabled = !busy, onClick = { rolloutFor = p }) { Text(if (ar) "أرسلها للتجربة" else "Send to a trial") }
                            TextButton(onClick = { draft = EngineDraft.of(p.body).copy(note = p.note.orEmpty()); replay = null; draftErrors = emptyList() }) {
                                Text(if (ar) "انسخ إلى المسودة" else "Copy to the draft")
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
            act(if (ar) "أُرسلت السياسة ${p.version} للتجربة." else "Policy ${p.version} sent to a trial.") { AdminEngine.rollout(p.version, pilot, pct, minApp) }
        }, onDismiss = { rolloutFor = null })
    }
    promoteFor?.let { p ->
        AdminConfirm(
            title = if (ar) "اعتماد السياسة ${p.version}" else "Make policy ${p.version} active",
            text = if (ar) "ستصل إلى كل الهواتف فورًا، وتبقى السابقة محفوظة للتراجع." else "Every phone gets it at once; the previous one is kept for a rollback.",
            confirm = if (ar) "اعتماد" else "Make active",
            onConfirm = { act(if (ar) "اعتُمدت السياسة ${p.version}." else "Policy ${p.version} is active.") { AdminEngine.promote(p.version) } },
            onDismiss = { promoteFor = null },
        )
    }
    rollbackFor?.let { p ->
        AdminConfirm(
            title = if (ar) "التراجع عن السياسة ${p.version}" else "Roll back policy ${p.version}",
            text = if (p.status == "active") (if (ar) "تعود كل الهواتف فورًا إلى السياسة السابقة (أو قيم التطبيق المدمجة)." else "Every phone returns at once to the previous policy (or the built-in values).")
                else (if (ar) "تعود هواتف التجربة فورًا إلى السياسة المعتمدة." else "The trial's phones return at once to the active policy."),
            confirm = if (ar) "تراجع" else "Roll back",
            onConfirm = { act(if (ar) "تم التراجع عن السياسة ${p.version}." else "Policy ${p.version} rolled back.") { AdminEngine.rollback(p.version, "") } },
            onDismiss = { rollbackFor = null },
        )
    }
}

@Composable
private fun PolicyLine(p: EnginePolicyRow, stats: List<EngineStats>) {
    val ar = LocaleManager.isArabic()
    Text("${p.version} · ${AdminEngine.statusLabel(p.status)}" + (if (p.status == "rollout") " ${p.rolloutPct}%" else "") +
        (if (p.pilot.isNotEmpty()) (if (ar) " · ${p.pilot.size} سائق تجربة" else " · ${p.pilot.size} pilot drivers") else "") +
        (p.note?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodyMedium)
    StatsLine(if (ar) "آخر 24 ساعة" else "Last 24 hours", stats.firstOrNull { it.tag == p.tag })
}

@Composable
private fun StatsLine(label: String, s: EngineStats?) {
    val ar = LocaleManager.isArabic()
    fun pct(v: Double?) = v?.let { "${Math.round(it * 100)}%" } ?: "—"
    Text(if (s == null) "$label: " + (if (ar) "لا بيانات بعد" else "no data yet")
        else if (ar) "$label: ${s.devices} جهاز · قُرئ ${pct(s.readRate)} من العروض · تأكد ${pct(s.confirmRate)} من النقرات"
        else "$label: ${s.devices} devices · read ${pct(s.readRate)} of offers · confirmed ${pct(s.confirmRate)} of taps",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ReplaySummary(list: List<ReplayDiff>, ar: Boolean) {
    val gained = list.count { !it.before.offer && it.after.offer }
    val lost = list.count { it.before.offer && !it.after.offer }
    val changed = list.count { it.changed }
    Text(if (ar) "${list.size} عيّنة: صارت عرضًا مقروءًا $gained، لم تعد عرضًا $lost، تغيّر فيها شيء $changed."
        else "${list.size} samples: became a read offer $gained, no longer an offer $lost, changed $changed.",
        style = MaterialTheme.typography.titleSmall, color = if (lost > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    list.filter { it.changed }.take(15).forEach { d ->
        fun o(x: app.sabbaq.core.engine.SampleReplay.Outcome) = when {
            x.trip -> if (ar) "رحلة جارية" else "trip"
            x.offer -> (if (ar) "عرض" else "offer") + " ${x.minutes ?: "?"}${if (ar) "د" else "m"}" + (x.price?.let { " $it" } ?: "")
            else -> x.miss ?: (if (ar) "ليس عرضًا" else "not an offer")
        }
        Text("#${d.id} ${d.provider} · ${o(d.before)} ← ${o(d.after)}".let { if (ar) it else "#${d.id} ${d.provider} · ${o(d.before)} → ${o(d.after)}" },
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
        title = { Text(if (ar) "تجربة السياسة ${p.version}" else "Try policy ${p.version}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (ar) "سائقو التجربة" else "Pilot drivers", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    pilot.forEach { (id, name) -> SabbaqChip(selected = true, onClick = { pilot = pilot - id }, label = { Text("$name ✕") }) }
                }
                AdminField(if (ar) "أضف سائقًا (اسم أو جوال)" else "Add a driver (name or phone)", query, { q ->
                    query = q
                    if (q.trim().length >= 2) scope.launch {
                        AdminRepository.driverList(q, DriverFilter.ALL, 0, 5).onSuccess { list -> found = list.items.map { it.id to it.name } }
                            .onFailure { session.failureOf(it, "") }
                    } else found = emptyList()
                }, maxLength = 40)
                found.forEach { (id, name) -> TextButton(onClick = { pilot = pilot + (id to name); query = ""; found = emptyList() }) { Text("+ $name") } }
                Text(if (ar) "ونسبة من كل السائقين" else "And a share of all drivers", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0, 10, 25, 50, 100).forEach { v -> SabbaqChip(selected = pct == v, onClick = { pct = v }, label = { Text("$v%") }) }
                }
                AdminField(if (ar) "أقل رقم إصدار للتطبيق (اختياري)" else "Minimum app version code (optional)", minApp,
                    { minApp = it.filter(Char::isDigit).take(10) }, keyboard = KeyboardType.Number, ltr = true)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (pilot.isEmpty() && pct == 0) { error = AdminEngine.rolloutErrorLabel("nobody"); return@TextButton }
                onDone(pilot.keys.toList(), pct, minApp.toIntOrNull()?.takeIf { it > 0 })
            }) { Text(if (ar) "ابدأ التجربة" else "Start the trial") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(if (ar) "إلغاء" else "Cancel") } },
    )
}

/**
 * The «reading» part of a draft: what a Jeeny offer without a minutes number becomes, how unknown
 * minutes meet a time condition, and the phrases that stand for minutes. Empty means built-in.
 */
@Composable
private fun ReadingDraft(draft: EngineDraft, ar: Boolean, onChange: (EngineDraft) -> Unit) {
    val fixed = draft.missingMinutes.trim().toIntOrNull() != null
    Text(if (ar) "عرض جيني فيه السعر وزر القبول بلا رقم دقائق («يبعُد دقائق»)" else "Jeeny offer with fare and accept but no minutes number",
        style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(
            "" to (if (ar) "المدمج (مدة مجهولة)" else "Built-in (unknown)"),
            "unknown" to (if (ar) "مدة مجهولة" else "Unknown"),
            "skip" to (if (ar) "لا يُعدّ عرضًا (كالمرجع)" else "Not an offer (reference)"),
        ).forEach { (value, label) ->
            SabbaqChip(selected = draft.missingMinutes.trim() == value, onClick = { onChange(draft.copy(missingMinutes = value)) }, label = { Text(label) })
        }
    }
    AdminField(if (ar) "أو اعتبره على بعد (دقائق، 0–60)" else "Or treat it as this many minutes away (0–60)",
        if (fixed) draft.missingMinutes.trim() else "", { v -> onChange(draft.copy(missingMinutes = v.filter(Char::isDigit).take(2))) },
        keyboard = KeyboardType.Number, ltr = true)
    Text(if (ar) "الدقائق المجهولة مع شرط الوقت" else "Unknown minutes and a time condition", style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(
            "" to (if (ar) "المدمج (لا تمنع القبول)" else "Built-in (does not block)"),
            "pass" to (if (ar) "لا تمنع القبول" else "Does not block"),
            "fail" to (if (ar) "ترفض العرض (كالمرجع)" else "Rejects (reference)"),
        ).forEach { (value, label) ->
            SabbaqChip(selected = draft.unknownTime.trim() == value, onClick = { onChange(draft.copy(unknownTime = value)) }, label = { Text(label) })
        }
    }
    AdminField(if (ar) "عبارات تعني عددًا من الدقائق (سطر لكل عبارة: نص = دقائق)" else "Phrases that mean minutes (one per line: text = minutes)",
        draft.phrases, { onChange(draft.copy(phrases = it)) }, maxLength = 1200,
        hint = if (ar) "مثال: أقل من دقيقة = 0 · حتى 20 عبارة · تُجرَّب حين لا يظهر رقم" else "Example: less than a minute = 0 · up to 20 · tried when no number shows")
}

/**
 * Schema 5 (docs/REMOTE_ENGINE_V5.md): how a tap is aimed and sent, and ride-app screens described as data. The
 * profiles are checked as typed with the phones' own parser, and a new profile should go out as «shadow» first.
 */
@Composable
private fun ScreensDraft(draft: EngineDraft, ar: Boolean, onChange: (EngineDraft) -> Unit) {
    val tap = EnginePolicy.DEFAULT.tap
    Text(if (ar) "النقر" else "Tapping", style = MaterialTheme.typography.titleSmall)
    AdminField(if (ar) "كم عنصرًا يصعد من نص القبول إلى زر قابل للنقر (0–6)" else "How many parents the accept text may climb to a clickable control (0–6)",
        draft.tapClimb, { v -> onChange(draft.copy(tapClimb = v.filter(Char::isDigit).take(1))) }, keyboard = KeyboardType.Number, ltr = true,
        hint = (if (ar) "المدمج: " else "Built-in: ") + tap.climbHops)
    AdminField(if (ar) "أطول هدف نقر كنسبة من الشاشة (0.05–1.0)" else "Tallest tap target as a share of the screen (0.05–1.0)",
        draft.tapShare, { v -> onChange(draft.copy(tapShare = v.filter { it.isDigit() || it == '.' }.take(4))) }, keyboard = KeyboardType.Decimal, ltr = true,
        hint = (if (ar) "المدمج: ${tap.maxTargetShare} · عنصر أطول يُعدّ بطاقة كاملة فلا يُنقر" else "Built-in: ${tap.maxTargetShare} · anything taller is a whole card and is never tapped"))
    AdminField(if (ar) "ترتيب طرق النقر" else "Tap method order", draft.tapMethods, { onChange(draft.copy(tapMethods = it)) }, ltr = true,
        hint = (if (ar) "المدمج: " else "Built-in: ") + tap.methods.joinToString(", ") + (if (ar) " · semantic نقر العنصر، parent نقر الأب، gesture لمسة" else " · semantic the node, parent its parent, gesture a touch"))
    Text(if (ar) "ملفات الشاشات (JSON)" else "Screen profiles (JSON)", style = MaterialTheme.typography.titleSmall)
    Text(if (ar) "كل ملف يصف شاشة تطبيق رحلات: علاماتها، وزر القبول، والأجرة، والدقائق، والوجهة، وإشارات ما بعد النقر. ابدأ بالوضع shadow (قراءة ومقارنة فقط) ثم live، وblock يوقف النقر على تلك الشاشة فورًا."
         else "Each profile describes a ride-app screen: its markers, accept control, fare, minutes, destination and after-tap signals. Start as shadow (read and compare only), then live; block stops tapping on that screen at once.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    AdminField(if (ar) "الملفات" else "Profiles", draft.profiles, { onChange(draft.copy(profiles = it)) }, maxLength = 40_000, ltr = true,
        hint = if (ar) "مصفوفة JSON · حتى 20 ملفًا · المرجع: docs/REMOTE_ENGINE_V5.md" else "A JSON array · up to 20 profiles · reference: docs/REMOTE_ENGINE_V5.md")
    Text(if (ar) "المناطق والأماكن" else "Zones and places", style = MaterialTheme.typography.titleSmall)
    val z = EnginePolicy.DEFAULT.zones
    listOf(
        Triple("unknown_exclude_radius_km", if (ar) "بُعد منطقة مستثناة يجعل الوجهة المجهولة خطرًا (كم، 1–50)" else "Avoided-zone distance that makes an unknown destination a risk (km, 1–50)", z.unknownExcludeRadiusKm.toString()),
        Triple("verdict_ttl_ms", if (ar) "مدة حفظ حكم الوجهة (مللي ثانية، 0–3600000)" else "How long a destination verdict is kept (ms, 0–3600000)", z.verdictTtlMs.toString()),
        Triple("region_deg", if (ar) "أبعد نتيجة عنوان مقبولة عن السائق (درجات، 0.2–3)" else "Farthest address result accepted from the driver (degrees, 0.2–3)", z.regionDeg.toString()),
        Triple("geocode_order", if (ar) "ترتيب مصادر تحديد العنوان" else "Address lookup order", z.geocodeOrder.joinToString(", ")),
        Triple("corridor_every_ms", if (ar) "تحديث أسماء الطريق إلى المناطق كل (مللي ثانية، 30000–600000)" else "Refresh street names on the way to zones every (ms, 30000–600000)", z.corridorEveryMs.toString()),
    ).forEach { (key, label, builtIn) ->
        AdminField(label, draft.zones[key].orEmpty(), { v -> onChange(draft.copy(zones = draft.zones + (key to v))) }, ltr = true,
            hint = (if (ar) "المدمج: " else "Built-in: ") + builtIn)
    }
    TextButton(onClick = { onChange(draft.copy(profiles = AdminEngine.PROFILE_EXAMPLE)) }) {
        Text(if (ar) "أدرج مثالًا: شاشة عرض جيني 24.1.0" else "Insert an example: Jeeny 24.1.0's offer screen")
    }
}
