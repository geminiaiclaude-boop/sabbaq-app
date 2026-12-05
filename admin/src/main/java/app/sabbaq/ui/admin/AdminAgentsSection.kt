package app.sabbaq.ui.admin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.admin.AdminAgents
import app.sabbaq.admin.AdminDriverRow
import app.sabbaq.admin.AdminInputs
import app.sabbaq.admin.AdminRepository
import app.sabbaq.admin.AgentDetail
import app.sabbaq.admin.AgentDriverRow
import app.sabbaq.admin.AgentNumbersRow
import app.sabbaq.admin.AgentRow
import app.sabbaq.admin.AgentSettingsRow
import app.sabbaq.admin.AgentsPage
import app.sabbaq.admin.DriverFilter
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import app.sabbaq.ui.SabbaqChip
import kotlinx.coroutines.launch

/** One action waiting for its form (a reason, a rate, an amount, a payout method). */
private sealed interface AgentForm {
    data class Grant(val driver: AdminDriverRow) : AgentForm
    data class Status(val agent: AgentRow, val to: String) : AgentForm
    data class Pct(val agent: AgentRow) : AgentForm
    data class DriverPaid(val driver: AgentDriverRow, val state: String) : AgentForm
    data class Attach(val agent: AgentRow, val driver: AdminDriverRow) : AgentForm
    data class Payout(val agent: AgentRow, val currency: String, val amountMinor: Long) : AgentForm
    data class VoidPayout(val payoutId: Long, val label: String) : AgentForm
    data class Approve(val application: app.sabbaq.admin.AgentApplicationRow) : AgentForm
    data class Decline(val application: app.sabbaq.admin.AgentApplicationRow) : AgentForm
}

/**
 * «المدفوعات ← الوكلاء» (0210): the marketing agents. Settings (full administrators), granting an agency to a driver,
 * every agent with their link and numbers, and one agent in full: their drivers paid or not paid (which moves the
 * commission at once), a driver tied by hand, the commission ledger, payouts and their voiding, and CSV files.
 * Every rule is the server's; this page carries the administrator's choice and says the server's answer in words.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdminAgentsSection(session: AdminSession, openDriver: (String) -> Unit) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val full = session.role == AdminRoles.FULL
    var reload by remember { mutableIntStateOf(0) }
    var page by remember { mutableStateOf<AgentsPage?>(null) }
    var applications by remember { mutableStateOf<List<app.sabbaq.admin.AgentApplicationRow>>(emptyList()) }
    var failed by remember { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<Long?>(null) }
    var detail by remember { mutableStateOf<AgentDetail?>(null) }
    var detailFailed by remember { mutableStateOf(false) }
    var form by remember { mutableStateOf<AgentForm?>(null) }
    var busy by remember { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<List<AdminDriverRow>>(emptyList()) }
    var attachSearch by rememberSaveable { mutableStateOf("") }
    var attachFound by remember { mutableStateOf<List<AdminDriverRow>>(emptyList()) }
    var settings by remember { mutableStateOf<AgentSettingsRow?>(null) }
    var pctText by rememberSaveable { mutableStateOf("") }
    var holdText by rememberSaveable { mutableStateOf("") }
    var windowText by rememberSaveable { mutableStateOf("") }
    val export = rememberAdminExport(session)

    fun said(code: String) = AdminAgents.errorText(code, ar)
    fun act(call: suspend () -> Result<*>, done: String) {
        busy = true
        scope.launch {
            call().fold({ AdminToast.show(success(done)); form = null; reload++ }, { e ->
                if (e is AdminAgents.AgentRefused) AdminToast.show(failure(said(e.code)))
                else AdminToast.show(session.failureOf(e, if (ar) "تعذر التنفيذ." else "Could not do it."))
            })
            busy = false
        }
    }

    LaunchedEffect(reload) {
        applications = AdminAgents.applications().getOrNull().orEmpty()
        AdminAgents.load().fold({ p ->
            page = p; failed = false
            if (settings == null || reload == 0) {
                settings = p.settings
                pctText = AdminAgents.pctText(p.settings.defaultPct); holdText = p.settings.holdDays.toString(); windowText = p.settings.windowDays.toString()
            }
        }, { failed = true; AdminToast.show(session.failureOf(it, if (ar) "تعذر تحميل الوكلاء." else "Could not load the agents.")) })
        selected?.let { id ->
            AdminAgents.detail(id).fold({ detail = it; detailFailed = false; if (it == null) selected = null }, { detailFailed = true })
        }
    }
    LaunchedEffect(selected) {
        val id = selected ?: run { detail = null; return@LaunchedEffect }
        detail = null; detailFailed = false
        AdminAgents.detail(id).fold({ detail = it; if (it == null) selected = null }, { detailFailed = true })
    }
    // Typing a name or number finds drivers on the server (every account, not one page).
    LaunchedEffect(search) {
        if (search.trim().length < 2) { found = emptyList(); return@LaunchedEffect }
        kotlinx.coroutines.delay(400)
        found = AdminRepository.driverList(search, DriverFilter.ALL, 0, 10).getOrNull()?.items.orEmpty()
    }
    LaunchedEffect(attachSearch) {
        if (attachSearch.trim().length < 2) { attachFound = emptyList(); return@LaunchedEffect }
        kotlinx.coroutines.delay(400)
        attachFound = AdminRepository.driverList(attachSearch, DriverFilter.ALL, 0, 10).getOrNull()?.items.orEmpty()
    }

    BackHandler(enabled = selected != null) { selected = null }

    form?.let { f -> AgentFormDialog(f, ar, full, busy, onDismiss = { if (!busy) form = null }) { fields ->
        when (f) {
            is AgentForm.Grant -> act({ AdminAgents.grant(f.driver.id, fields.pct) }, if (ar) "صار ${f.driver.name} وكيلًا." else "${f.driver.name} is now an agent.")
            is AgentForm.Status -> act({ AdminAgents.setStatus(f.agent.id, f.to, fields.reason) }, if (ar) "حُفظت حالة الوكيل." else "Agent status saved.")
            is AgentForm.Pct -> act({ AdminAgents.setPct(f.agent.id, fields.pct) }, if (ar) "حُفظت نسبة الوكيل." else "Agent rate saved.")
            is AgentForm.DriverPaid -> act({ AdminAgents.driverPaid(f.driver.driverId, f.state, fields.amountMinor, fields.currency, fields.reason) },
                if (ar) "حُفظت حالة دفع السائق والعمولة معها." else "The driver's payment state and its commission are saved.")
            is AgentForm.Attach -> act({ AdminAgents.attach(f.driver.id, f.agent.id, fields.reason) }, if (ar) "رُبط السائق بالوكيل." else "Driver tied to the agent.")
            is AgentForm.Payout -> act({ AdminAgents.payout(f.agent.id, f.currency, fields.method, fields.reference) },
                if (ar) "سُجّل الصرف وأُشعر الوكيل." else "Payout recorded and the agent notified.")
            is AgentForm.VoidPayout -> act({ AdminAgents.voidPayout(f.payoutId, fields.reason) }, if (ar) "أُلغي الصرف وعادت عمولاته مستحقة." else "Payout voided; its commissions are payable again.")
            is AgentForm.Approve -> act({ AdminAgents.decide(f.application.id, true, null, fields.pct) },
                if (ar) "قُبل الطلب وصار ${f.application.name} وكيلًا، وأُشعر." else "Approved: ${f.application.name} is an agent and was told.")
            is AgentForm.Decline -> act({ AdminAgents.decide(f.application.id, false, fields.reason, null) },
                if (ar) "رُفض الطلب وأُشعر السائق بالسبب." else "Declined; the driver was told why.")
        }
    } }

    val d = detail
    if (selected != null) {
        LazyColumn(Modifier.fillMaxSize().testTag("admin-agent-detail"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item(key = "back") {
                SabbaqButton(if (ar) "كل الوكلاء" else "All agents", onClick = { selected = null }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
            }
            if (d == null) {
                item(key = "loading") {
                    SabbaqCard {
                        Text(if (detailFailed) (if (ar) "تعذر تحميل الوكيل." else "Could not load the agent.") else (if (ar) "جارٍ التحميل…" else "Loading…"))
                        if (detailFailed) SabbaqButton(if (ar) "حاول مرة أخرى" else "Try again", onClick = { reload++ }, fillWidth = false)
                    }
                }
                return@LazyColumn
            }
            val a = d.agent
            item(key = "head") {
                SabbaqCard(title = a.name.ifBlank { if (ar) "وكيل" else "Agent" }, subtitle = statusText(a.status, ar) + " · " + AdminAgents.pctText(a.effectivePct) + "%") {
                    a.phone?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    a.statusReason?.let { Text((if (ar) "السبب: " else "Reason: ") + it, style = MaterialTheme.typography.bodySmall) }
                    Text(a.link, style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SabbaqButton(if (ar) "نسخ الرابط" else "Copy link", onClick = { clipboard.setText(AnnotatedString(a.link)); AdminToast.show(info(if (ar) "نُسخ الرابط." else "Link copied.")) },
                            style = SabbaqButtonStyle.Secondary, fillWidth = false)
                        SabbaqButton(if (ar) "صفحة السائق" else "Driver page", onClick = { openDriver(a.driverId) }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
                        if (a.status != "revoked") SabbaqButton(if (ar) "النسبة" else "Rate", onClick = { form = AgentForm.Pct(a) }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
                        if (a.status == "active") SabbaqButton(if (ar) "إيقاف مؤقت" else "Suspend", onClick = { form = AgentForm.Status(a, "suspended") }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
                        if (a.status == "suspended") SabbaqButton(if (ar) "إعادة التفعيل" else "Reactivate", onClick = { form = AgentForm.Status(a, "active") }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
                        if (a.status != "revoked") SabbaqButton(if (ar) "سحب الوكالة" else "Revoke agency", onClick = { form = AgentForm.Status(a, "revoked") }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
                    }
                }
            }
            item(key = "numbers") {
                SabbaqCard(title = if (ar) "الأداء" else "Performance") {
                    NumbersLines(if (ar) "هذا الشهر" else "This month", d.month, ar)
                    NumbersLines(if (ar) "الكل" else "All", a.numbers, ar)
                }
            }
            item(key = "payout") {
                SabbaqCard(title = if (ar) "الصرف" else "Payout", subtitle = if (ar) "يصرف كل المستحق بعملة واحدة دفعة واحدة، ويُشعر الوكيل." else "Pays everything payable in one currency at once, and tells the agent.") {
                    val payable = a.numbers.money.filterValues { it.payable > 0 }
                    if (payable.isEmpty()) Text(if (ar) "لا مستحق الآن." else "Nothing payable now.", style = MaterialTheme.typography.bodyMedium)
                    payable.forEach { (cur, m) ->
                        SabbaqButton((if (ar) "صرف " else "Pay ") + AdminAgents.amount(m.payable, cur), onClick = { form = AgentForm.Payout(a, cur, m.payable) })
                    }
                }
            }
            item(key = "attach") {
                SabbaqCard(title = if (ar) "ربط سائق يدويًا" else "Tie a driver by hand",
                    subtitle = if (ar) "للتثبيت الذي لم يحمل الرابط. بالقواعد نفسها: لا يُربط سائق مرتبط أو دفع قبل أو هو الوكيل نفسه." else "For an install the link did not carry. Same rules: no driver already tied, already paid, or the agent themself.") {
                    AdminField(if (ar) "اسم السائق أو جواله" else "Driver name or phone", attachSearch, { attachSearch = it }, maxLength = 40)
                    attachFound.forEach { r -> DriverPick(r) { form = AgentForm.Attach(a, r) } }
                }
            }
            item(key = "drivers-title") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text((if (ar) "سائقو الوكيل: " else "Agent's drivers: ") + d.drivers.size, style = MaterialTheme.typography.titleMedium)
                    if (d.drivers.isNotEmpty()) SabbaqButton("CSV", onClick = {
                        export.start("agent-${a.id}-drivers.csv") { out, progress ->
                            out.append(AdminAgents.driversCsv(d.drivers, ar)); progress(d.drivers.size); Result.success(d.drivers.size)
                        }
                    }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
                }
            }
            items(d.drivers, key = { "d-" + it.driverId }) { r ->
                SabbaqCard {
                    Text("#${r.n} · ${r.name}" + (r.phone?.let { " · $it" } ?: ""), style = MaterialTheme.typography.titleSmall)
                    Text(listOf(r.attributedAt, channelText(r.channel, ar), if (r.paid) (if (ar) "دفع" else "paid") else (if (ar) "لم يدفع" else "not paid"),
                        r.state?.let { (if (ar) "بقرار الإدارة: " else "set by the administration: ") + if (it == "paid") (if (ar) "دفع" else "paid") else (if (ar) "لم يدفع" else "not paid") })
                        .filterNotNull().joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (full) SabbaqButton(if (ar) "دفع (يدوي)" else "Paid (by hand)", onClick = { form = AgentForm.DriverPaid(r, "paid") }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
                        SabbaqButton(if (ar) "لم يدفع" else "Not paid", onClick = { form = AgentForm.DriverPaid(r, "not_paid") }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
                        if (r.state != null) SabbaqButton(if (ar) "حسب التحويلات" else "As the transfers say", onClick = { form = AgentForm.DriverPaid(r, "auto") }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
                        SabbaqButton(if (ar) "صفحته" else "Their page", onClick = { openDriver(r.driverId) }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
                    }
                }
            }
            item(key = "ledger-title") { Text(if (ar) "سجل العمولات" else "Commission ledger", style = MaterialTheme.typography.titleMedium) }
            if (d.commissions.isEmpty()) item(key = "ledger-empty") { Text(if (ar) "لا عمولات بعد." else "No commissions yet.") }
            items(d.commissions, key = { "c-" + it.id }) { c ->
                Text(listOf(c.createdAt, sourceText(c.source, ar), AdminAgents.amount(c.amountMinor, c.currency),
                    if (c.source == "adjustment") null else "${AdminAgents.pctText(c.pct)}% ${if (ar) "من" else "of"} ${AdminAgents.amount(c.baseMinor, c.currency)}",
                    commissionStatusText(c.status, ar)).filterNotNull().joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            }
            item(key = "payouts-title") { Text(if (ar) "الصرف السابق" else "Past payouts", style = MaterialTheme.typography.titleMedium) }
            if (d.payouts.isEmpty()) item(key = "payouts-empty") { Text(if (ar) "لا صرف بعد." else "No payout yet.") }
            items(d.payouts, key = { "p-" + it.id }) { p ->
                SabbaqCard {
                    Text("${p.paidAt} · ${AdminAgents.amount(p.amountMinor, p.currency)} · ${p.method}" + (p.reference?.let { " · $it" } ?: "") +
                        if (p.voided) " · " + (if (ar) "أُلغي" else "voided") else "", style = MaterialTheme.typography.bodyMedium)
                    if (!p.voided) SabbaqButton(if (ar) "إلغاء هذا الصرف" else "Void this payout",
                        onClick = { form = AgentForm.VoidPayout(p.id, AdminAgents.amount(p.amountMinor, p.currency)) }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
                }
            }
        }
        return
    }

    val pg = page
    LazyColumn(Modifier.fillMaxSize().testTag("admin-agents"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (pg == null) {
            item(key = "loading") {
                SabbaqCard {
                    Text(if (failed) (if (ar) "تعذر تحميل الوكلاء." else "Could not load the agents.") else (if (ar) "جارٍ التحميل…" else "Loading…"))
                    if (failed) SabbaqButton(if (ar) "حاول مرة أخرى" else "Try again", onClick = { reload++ }, fillWidth = false)
                }
            }
            return@LazyColumn
        }
        val st = settings ?: pg.settings
        item(key = "settings") {
            SabbaqCard(title = if (ar) "إعدادات الوكلاء" else "Agent settings",
                subtitle = if (ar) "النسبة من كل دفعة يدفعها سائق الوكيل. التعديل لمدير كامل الصلاحيات." else "The share of every payment an agent's driver makes. Full administrators edit it.") {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(if (ar) "الوكلاء مفعّلون (روابط جديدة تُحسب)" else "Agents on (new links count)", modifier = Modifier.weight(1f))
                    Switch(checked = st.enabled, enabled = full, onCheckedChange = { settings = st.copy(enabled = it) })
                }
                AdminField(if (ar) "النسبة الافتراضية %" else "Default rate %", pctText, { pctText = AdminInputs.normalizeDigits(it).take(6) }, enabled = full, keyboard = KeyboardType.Decimal)
                AdminField(if (ar) "أيام الحجز قبل الاستحقاق (0 = فورًا)" else "Hold days before payable (0 = at once)", holdText, { holdText = AdminInputs.digits(it).take(3) },
                    enabled = full, keyboard = KeyboardType.Number)
                AdminField(if (ar) "مدة ربط التثبيت بالحساب (أيام)" else "Days an install may be tied to an account", windowText, { windowText = AdminInputs.digits(it).take(3) },
                    enabled = full, keyboard = KeyboardType.Number)
                if (full) SabbaqButton(if (ar) "حفظ الإعدادات" else "Save settings", busy = busy, onClick = {
                    val pct = AdminAgents.parsePct(pctText); val hold = holdText.toIntOrNull(); val window = windowText.toIntOrNull()
                    if (pct == null || hold == null || hold !in 0..365 || window == null || window !in 1..365) {
                        AdminToast.show(failure(if (ar) "النسبة من 0 إلى 100، والحجز 0–365 يومًا، والربط 1–365 يومًا." else "Rate 0 to 100, hold 0–365 days, tie 1–365 days."))
                        return@SabbaqButton
                    }
                    act({ AdminAgents.saveSettings(st.copy(defaultPct = pct, holdDays = hold, windowDays = window)) }, if (ar) "حُفظت الإعدادات." else "Settings saved.")
                })
            }
        }
        // Drivers who applied from the agency page (0212), oldest decision first to the administration's eye.
        if (applications.isNotEmpty()) item(key = "applications") {
            SabbaqCard(title = (if (ar) "طلبات الانضمام: " else "Applications: ") + applications.size,
                subtitle = if (ar) "سائقون طلبوا أن يكونوا وكلاء من صفحة الوكالة." else "Drivers who asked to be agents from the agency page.") {
                applications.forEach { a ->
                    Text(a.name.ifBlank { "—" } + (a.phone?.let { " · $it" } ?: "") + " · " + a.createdAt +
                        if (a.paid) (if (ar) " · مشترك دفع" else " · has paid") else "", style = MaterialTheme.typography.titleSmall)
                    a.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SabbaqButton(if (ar) "قبول" else "Approve", onClick = { form = AgentForm.Approve(a) }, fillWidth = false)
                        SabbaqButton(if (ar) "رفض" else "Decline", onClick = { form = AgentForm.Decline(a) }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
                        SabbaqButton(if (ar) "صفحته" else "Their page", onClick = { openDriver(a.driverId) }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
                    }
                }
            }
        }
        item(key = "grant") {
            SabbaqCard(title = if (ar) "منح وكالة" else "Grant an agency",
                subtitle = if (ar) "الوكيل حساب سائق عادي؛ يرى «بوابة الوكيل» برابطه الخاص. لا يكون مديرًا." else "An agent is an ordinary driver account; they see the agent portal with their own link. Never an administrator.") {
                AdminField(if (ar) "اسم السائق أو جواله" else "Driver name or phone", search, { search = it }, maxLength = 40)
                found.forEach { r -> DriverPick(r) { form = AgentForm.Grant(r) } }
            }
        }
        item(key = "list-title") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text((if (ar) "الوكلاء: " else "Agents: ") + pg.agents.size, style = MaterialTheme.typography.titleMedium)
                if (pg.agents.isNotEmpty()) SabbaqButton("CSV", onClick = {
                    export.start("agents.csv") { out, progress -> out.append(AdminAgents.agentsCsv(pg.agents, ar)); progress(pg.agents.size); Result.success(pg.agents.size) }
                }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
            }
        }
        if (pg.agents.isEmpty()) item(key = "empty") { Text(if (ar) "لا وكلاء بعد." else "No agents yet.") }
        items(pg.agents, key = { "a-" + it.id }) { a ->
            SabbaqCard(onClick = { selected = a.id }, modifier = Modifier.testTag("admin-agent-row")) {
                Text(a.name.ifBlank { if (ar) "وكيل" else "Agent" } + (a.phone?.let { " · $it" } ?: ""), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                Text(statusText(a.status, ar) + " · " + AdminAgents.pctText(a.effectivePct) + "%" + if (a.pct == null) (if (ar) " (الافتراضية)" else " (default)") else "",
                    style = MaterialTheme.typography.bodySmall)
                NumbersLines(null, a.numbers, ar)
            }
        }
    }
}

@Composable
private fun DriverPick(r: AdminDriverRow, onPick: () -> Unit) {
    SabbaqCard(onClick = onPick) {
        Text(r.name.ifBlank { "—" } + " · " + r.phone, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun NumbersLines(title: String?, n: AgentNumbersRow, ar: Boolean) {
    Column {
        title?.let { Text(it, style = MaterialTheme.typography.labelLarge) }
        Text(if (ar) "التنزيلات ${n.downloads} · التثبيتات ${n.installs} · المسجّلون ${n.registered} · الدافعون ${n.paid}"
            else "Downloads ${n.downloads} · installs ${n.installs} · registered ${n.registered} · paid ${n.paid}", style = MaterialTheme.typography.bodySmall)
        n.money.forEach { (cur, m) ->
            Text((if (ar) "مستحق " else "Payable ") + AdminAgents.amount(m.payable, cur) +
                (if (m.pending != 0L) (if (ar) " · محجوز " else " · held ") + AdminAgents.amount(m.pending, cur) else "") +
                (if (ar) " · صُرف " else " · paid out ") + AdminAgents.amount(m.paid, cur), style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun statusText(s: String, ar: Boolean) = when (s) {
    "active" -> if (ar) "نشط" else "Active"
    "suspended" -> if (ar) "موقوف مؤقتًا" else "Suspended"
    "revoked" -> if (ar) "سُحبت الوكالة" else "Revoked"
    else -> s
}

private fun channelText(c: String, ar: Boolean) = when (c) {
    "apk" -> if (ar) "من رابط التحميل" else "from the download link"
    "play" -> if (ar) "من Google Play" else "from Google Play"
    "manual" -> if (ar) "ربط يدوي" else "tied by hand"
    else -> c
}

private fun sourceText(s: String, ar: Boolean) = when (s) {
    "transfer" -> if (ar) "تحويل" else "transfer"
    "manual" -> if (ar) "دفع يدوي" else "payment by hand"
    "adjustment" -> if (ar) "تصحيح" else "correction"
    else -> s
}

private fun commissionStatusText(s: String, ar: Boolean) = when (s) {
    "held" -> if (ar) "محجوزة (الوكيل موقوف)" else "held (agent suspended)"
    "pending" -> if (ar) "في الحجز" else "on hold"
    "payable" -> if (ar) "مستحقة" else "payable"
    "paid" -> if (ar) "صُرفت" else "paid out"
    "void" -> if (ar) "ملغاة" else "void"
    else -> s
}

private class AgentFields(val reason: String, val pct: Double?, val amountMinor: Long?, val currency: String?, val method: String, val reference: String?)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgentFormDialog(form: AgentForm, ar: Boolean, full: Boolean, busy: Boolean, onDismiss: () -> Unit, onConfirm: (AgentFields) -> Unit) {
    var reason by remember(form) { mutableStateOf("") }
    var pct by remember(form) { mutableStateOf(if (form is AgentForm.Pct) form.agent.pct?.let { AdminAgents.pctText(it) }.orEmpty() else "") }
    var amount by remember(form) { mutableStateOf("") }
    var currency by remember(form) { mutableStateOf("SAR") }
    var method by remember(form) { mutableStateOf("") }
    var reference by remember(form) { mutableStateOf("") }
    var error by remember(form) { mutableStateOf<String?>(null) }
    val (title, text) = when (form) {
        is AgentForm.Grant -> (if (ar) "منح وكالة" else "Grant an agency") to
            (if (ar) "يصير ${form.driver.name} (${form.driver.phone}) وكيلًا برابط خاص. النسبة فارغة = النسبة الافتراضية." else "${form.driver.name} (${form.driver.phone}) becomes an agent with their own link. An empty rate = the default rate.")
        is AgentForm.Status -> when (form.to) {
            "suspended" -> (if (ar) "إيقاف الوكيل مؤقتًا" else "Suspend the agent") to
                (if (ar) "لا يُربط به سائق جديد، وعمولاته الجديدة محجوزة حتى يعود. يبقى له ما استحقه." else "No new driver is tied to them, and new commissions are held until they return. What they earned stays theirs.")
            "revoked" -> (if (ar) "سحب الوكالة" else "Revoke the agency") to
                (if (ar) "يتوقف رابطه نهائيًا ولا يُربط به أحد. مستحقاته تبقى حتى تُصرف. لا رجوع عن هذا إلا بمنح جديد برابط جديد." else "Their link stops for good and no one is tied to them. What is due stays until paid. Only a new grant with a new link undoes this.")
            else -> (if (ar) "إعادة تفعيل الوكيل" else "Reactivate the agent") to
                (if (ar) "يعود رابطه، وتصير عمولاته المحجوزة مستحقة." else "Their link works again, and their held commissions become payable.")
        }
        is AgentForm.Pct -> (if (ar) "نسبة الوكيل" else "Agent's rate") to
            (if (ar) "تُطبَّق على الدفعات القادمة؛ ما سُجّل يبقى بنسبته. فارغة = النسبة الافتراضية." else "Applies to coming payments; recorded ones keep their rate. Empty = the default rate.")
        is AgentForm.DriverPaid -> when (form.state) {
            "paid" -> (if (ar) "دفع السائق (خارج التحويلات)" else "The driver paid (outside the transfers)") to
                (if (ar) "يسجّل دفعة بالمبلغ والعملة فتُحسب عمولة الوكيل منها فورًا." else "Records a payment of this amount and currency; the agent's commission is counted from it at once.")
            "not_paid" -> (if (ar) "السائق لم يدفع" else "The driver did not pay") to
                (if (ar) "تُلغى كل عمولة من دفعاته فورًا بقيد تصحيح، ولا تُحسب له دفعة حتى تختار «حسب التحويلات»." else "Every commission from their payments is reversed at once by a correction, and none counts until you choose «as the transfers say».")
            else -> (if (ar) "حسب التحويلات" else "As the transfers say") to
                (if (ar) "يُرفع قرار الإدارة، وتُحسب العمولة من كل تحويل مقبول له." else "The administration's decision is lifted, and the commission counts from each approved transfer.")
        }
        is AgentForm.Attach -> (if (ar) "ربط سائق بالوكيل" else "Tie a driver to the agent") to
            (if (ar) "يُربط ${form.driver.name} (${form.driver.phone}) بالوكيل ${form.agent.name} نهائيًا." else "${form.driver.name} (${form.driver.phone}) is tied to ${form.agent.name} for good.")
        is AgentForm.Payout -> (if (ar) "صرف المستحق" else "Pay what is due") to
            (if (ar) "يُسجَّل صرف ${AdminAgents.amount(form.amountMinor, form.currency)} للوكيل ${form.agent.name}، وتُغلق به كل العمولات المستحقة بهذه العملة، ويُشعر الوكيل." else "Records paying ${AdminAgents.amount(form.amountMinor, form.currency)} to ${form.agent.name}; every payable commission in this currency is closed with it and the agent is told.")
        is AgentForm.Approve -> (if (ar) "قبول طلب الوكالة" else "Approve the application") to
            (if (ar) "يصير ${form.application.name} وكيلًا برابط خاص ويُشعر. النسبة فارغة = النسبة الافتراضية." else "${form.application.name} becomes an agent with their own link and is told. An empty rate = the default rate.")
        is AgentForm.Decline -> (if (ar) "رفض طلب الوكالة" else "Decline the application") to
            (if (ar) "يُشعر ${form.application.name} بالسبب، ويستطيع التقديم مجددًا بعد 7 أيام." else "${form.application.name} is told the reason and can apply again after 7 days.")
        is AgentForm.VoidPayout -> (if (ar) "إلغاء الصرف" else "Void the payout") to
            (if (ar) "يُلغى صرف ${form.label} المسجّل خطأً، وتعود عمولاته مستحقة." else "The ${form.label} payout recorded by mistake is voided; its commissions are payable again.")
    }
    val needsReason = form is AgentForm.Status || form is AgentForm.DriverPaid || form is AgentForm.Attach || form is AgentForm.VoidPayout ||
        form is AgentForm.Decline
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text)
            if (form is AgentForm.Grant || form is AgentForm.Pct || form is AgentForm.Approve) AdminField(if (ar) "النسبة % (اختياري)" else "Rate % (optional)", pct,
                { pct = AdminInputs.normalizeDigits(it).take(6) }, keyboard = KeyboardType.Decimal)
            if (form is AgentForm.DriverPaid && form.state == "paid") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("SAR", "JOD").forEach { c -> SabbaqChip(selected = currency == c, onClick = { currency = c }, label = { Text(c) }) }
                }
                AdminField(if (ar) "المبلغ" else "Amount", amount, { amount = AdminInputs.normalizeDigits(it).take(12) }, keyboard = KeyboardType.Decimal)
            }
            if (form is AgentForm.Payout) {
                AdminField(if (ar) "طريقة الصرف (تحويل، نقد…)" else "Method (transfer, cash…)", method, { method = it }, maxLength = 60)
                AdminField(if (ar) "رقم المرجع (اختياري)" else "Reference (optional)", reference, { reference = it }, maxLength = 80)
            }
            if (needsReason) AdminField(if (ar) "السبب" else "Reason", reason, { reason = it }, maxLength = 200)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }, confirmButton = {
        TextButton(enabled = !busy, onClick = {
            val p = if (pct.isBlank()) null else AdminAgents.parsePct(pct)
            if (pct.isNotBlank() && p == null) { error = if (ar) "النسبة من 0 إلى 100." else "The rate is 0 to 100."; return@TextButton }
            if (needsReason && reason.trim().length < 2) { error = if (ar) "اكتب السبب." else "Write the reason."; return@TextButton }
            val minor = if (form is AgentForm.DriverPaid && form.state == "paid") AdminAgents.minor(amount, currency) else null
            if (form is AgentForm.DriverPaid && form.state == "paid" && (minor == null || !full)) {
                error = if (ar) "اكتب مبلغًا أكبر من صفر." else "Write an amount above zero."; return@TextButton
            }
            if (form is AgentForm.Payout && method.trim().length < 2) { error = if (ar) "اكتب طريقة الصرف." else "Write the method."; return@TextButton }
            onConfirm(AgentFields(reason.trim(), p, minor, if (minor != null) currency else null, method.trim(), reference.trim().ifEmpty { null }))
        }) { Text(if (ar) "تأكيد" else "Confirm") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text(if (ar) "إلغاء" else "Cancel") } })
}
