package app.sabbaq.ui.admin

import androidx.compose.ui.res.stringResource
import app.sabbaq.admin.R
import app.sabbaq.ui.SabbaqChip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.admin.AdminAccount
import app.sabbaq.admin.AdminAuditEntry
import app.sabbaq.admin.AdminControl
import app.sabbaq.admin.AdminHome
import app.sabbaq.admin.AdminRepository
import app.sabbaq.admin.AdminRevenueMonth
import app.sabbaq.admin.DriverFilter
import app.sabbaq.payments.Payments
import app.sabbaq.ui.SabbaqAnimatedMessage
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import app.sabbaq.ui.SabbaqTone
import kotlinx.coroutines.launch

/** Sub-pages of one section as a row of chips; a count badge marks the ones waiting for a decision. */
@Composable
internal fun <T> AdminSubTabs(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, tag: (T) -> String, badge: (T) -> Int = { 0 }) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (value, label) ->
            val count = badge(value)
            SabbaqChip(
                selected = value == selected, onClick = { onSelect(value) },
                label = {
                    if (count > 0) BadgedBox(badge = { Badge { Text(if (count > 99) "99+" else count.toString()) } }) { Text(label, maxLines = 1) }
                    else Text(label, maxLines = 1)
                },
                modifier = Modifier.testTag(tag(value)).semantics { if (count > 0) contentDescription = "$label ($count)" },
            )
        }
    }
}

/** Where the home page can send the administrator. */
internal sealed interface HomeTarget {
    data class Drivers(val filter: DriverFilter, val query: String = "") : HomeTarget
    data object PaymentRequests : HomeTarget
    data object Revenue : HomeTarget
    data object Agents : HomeTarget
    data object Codes : HomeTarget
    data object Support : HomeTarget
    data object Learning : HomeTarget
    data object GroupMessage : HomeTarget
    data object Engine : HomeTarget
    data object Releases : HomeTarget
    data object LoginProblems : HomeTarget
    data object Journey : HomeTarget
    data class SupportId(val id: String) : HomeTarget
    /** A card of «الإحصائيات», by its key (a notice of the self-repair or the server opens it; 0208). */
    data class StatsCard(val key: String) : HomeTarget
    /** The subscribers and trials who stopped, on the drivers' journey page. */
    data object StuckDrivers : HomeTarget
    /** «الإعدادات ← الأمان». */
    data object Security : HomeTarget
}

/**
 * «الرئيسية»: what needs a decision now, the fleet in numbers (each number opens its list), this
 * month's income, and a search that finds any driver from here.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdminHomeSection(home: AdminHome?, failure: String?, refreshing: Boolean, onRefresh: () -> Unit, go: (HomeTarget) -> Unit,
                               role: String = AdminRoles.FULL) {
    fun reaches(target: HomeTarget) = AdminRoles.reaches(role, target)
    var query by rememberSaveable { mutableStateOf("") }
    LazyColumn(Modifier.fillMaxSize().testTag("admin-home"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "search") {
            OutlinedTextField(
                value = query, onValueChange = { query = it.take(40) }, singleLine = true,
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                label = { Text(stringResource(R.string.ad_find_a_driver_by_name)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                // A support id (the hex the phone shows) opens its diagnosis; anything else finds drivers (audit 18 §8.6).
                keyboardActions = KeyboardActions(onSearch = {
                    val q = query.trim()
                    if (q.isNotEmpty()) go(if (Regex("^[a-fA-F0-9]{16,64}$").matches(q) && reaches(HomeTarget.SupportId(q))) HomeTarget.SupportId(q.lowercase())
                                           else HomeTarget.Drivers(DriverFilter.ALL, q))
                }),
                modifier = Modifier.fillMaxWidth().testTag("admin-home-search"),
            )
        }
        // Only a phone that puts the panel at risk is said here; the lock and its settings are «الإعدادات ← الأمان».
        item(key = "device-warning") { AdminDeviceWarning { go(HomeTarget.Security) } }
        failure?.let { item(key = "failure") { SabbaqAnimatedMessage(it, SabbaqTone.Error) } }
        if (home == null) {
            item(key = "loading") {
                Text(if (refreshing) (stringResource(app.sabbaq.R.string.ref_loading)) else "", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item(key = "retry") { SabbaqButton(stringResource(app.sabbaq.R.string.zp_map_retry), onClick = onRefresh, style = SabbaqButtonStyle.Secondary) }
            return@LazyColumn
        }
        item(key = "waiting") {
            var lowCodes by remember { mutableStateOf<List<Pair<Int, Int>>>(emptyList()) }
            LaunchedEffect(home) { if (reaches(HomeTarget.Codes)) AdminRepository.codeBatches().onSuccess { lowCodes = it.low } }
            SabbaqCard(title = stringResource(R.string.ad_waiting_for_you), modifier = Modifier.testTag("admin-home-waiting")) {
                val rows = buildList {
                    if (home.pendingPayments > 0) add(Triple(stringResource(R.string.ad_transfers_to_review), home.pendingPayments, HomeTarget.PaymentRequests))
                    if (home.supportOpen > 0) add(Triple(stringResource(R.string.ad_unread_support_chats_messages, home.supportUnread), home.supportOpen, HomeTarget.Support))
                    if (home.learningWaiting > 0) add(Triple(stringResource(R.string.ad_words_waiting_for_approval), home.learningWaiting, HomeTarget.Learning))
                    if (home.expiring3d > 0) add(Triple(stringResource(R.string.ad_access_ending_within_3_days), home.expiring3d, HomeTarget.Drivers(DriverFilter.EXPIRING)))
                    // A duration under the administration's own level (0145, audit 20 §8.7).
                    lowCodes.forEach { (d, n) -> add(Triple(stringResource(R.string.ad_codes_low_home, d), n, HomeTarget.Codes)) }
                }
                // Only what this role opens, and «nothing waits» judged on that (Gemini 279 #9: a support administrator with
                // transfers waiting saw an empty card).
                val visible = rows.filter { reaches(it.third) }
                if (visible.isEmpty()) Text(stringResource(R.string.ad_nothing_waits_for_you_now), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                visible.forEach { (label, count, target) -> WaitingRow(label, count) { go(target) } }
            }
        }
        item(key = "fleet") {
            SabbaqCard(title = stringResource(R.string.ad_the_fleet_now)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HomeTile(stringResource(R.string.ad_all_drivers), home.drivers, stringResource(R.string.ad_this_week, home.new7d)) { go(HomeTarget.Drivers(DriverFilter.ALL)) }
                    HomeTile(stringResource(R.string.ad_new_members_today), home.newToday, stringResource(R.string.ad_in_the_last_24_hours, home.new24h)) { go(HomeTarget.Drivers(DriverFilter.NEW)) }
                    HomeTile(stringResource(R.string.ad_monitoring_now), home.monitoring, stringResource(R.string.ad_online, home.online)) { go(HomeTarget.Drivers(DriverFilter.MONITORING)) }
                    HomeTile(stringResource(R.string.ad_subscribers_2), home.subscribed) { go(HomeTarget.Drivers(DriverFilter.SUBSCRIBED)) }
                    HomeTile(stringResource(R.string.ad_on_trial), home.trial) { go(HomeTarget.Drivers(DriverFilter.TRIAL)) }
                    HomeTile(stringResource(R.string.ad_ending_in_3_days), home.expiring3d) { go(HomeTarget.Drivers(DriverFilter.EXPIRING)) }
                    HomeTile(stringResource(R.string.ad_expired_2), home.expired) { go(HomeTarget.Drivers(DriverFilter.EXPIRED)) }
                    HomeTile(stringResource(R.string.ad_suspended), home.banned) { go(HomeTarget.Drivers(DriverFilter.BANNED)) }
                }
            }
        }
        if (reaches(HomeTarget.Revenue)) item(key = "month") {
            SabbaqCard(title = stringResource(app.sabbaq.R.string.osc_month)) {
                if (home.monthRevenue.isEmpty()) AdminFact(stringResource(R.string.ad_income), stringResource(R.string.ad_no_approved_transfers_yet))
                home.monthRevenue.forEach { (currency, minor) ->
                    AdminFact(stringResource(R.string.ad_income), Payments.money(minor) + " " + AdminControl.currencyLabel(currency))
                }
                AdminFact(stringResource(R.string.ad_approved_transfers), home.monthApproved.toString())
                AdminFact(stringResource(R.string.ad_codes_redeemed), home.monthCodes.toString())
                TextButton(onClick = { go(HomeTarget.Revenue) }) { Text(stringResource(R.string.ad_revenue_report)) }
            }
        }
        item(key = "quick") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (reaches(HomeTarget.GroupMessage)) SabbaqButton(stringResource(R.string.ad_message_a_group), onClick = { go(HomeTarget.GroupMessage) },
                    style = SabbaqButtonStyle.Secondary, modifier = Modifier.weight(1f))
                SabbaqButton(stringResource(app.sabbaq.R.string.sub_refresh), onClick = onRefresh, style = SabbaqButtonStyle.Secondary, busy = refreshing,
                    busyText = stringResource(R.string.ad_refreshing), modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun WaitingRow(label: String, count: Int, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 48.dp).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Badge(containerColor = MaterialTheme.colorScheme.error) { Text(if (count > 99) "99+" else count.toString()) }
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = null)
    }
}

@Composable
private fun HomeTile(label: String, value: Int, note: String? = null, onClick: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp),
        modifier = Modifier.widthIn(min = 120.dp).clickable(onClick = onClick)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(value.toString(), style = MaterialTheme.typography.headlineSmall)
            Text(label, style = MaterialTheme.typography.labelMedium)
            note?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** «تقرير الإيرادات»: approved transfers per month and currency, by plan length, and codes redeemed. */
@Composable
internal fun AdminRevenueCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    var months by rememberSaveable { mutableIntStateOf(6) }
    var report by remember { mutableStateOf<List<AdminRevenueMonth>?>(null) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(months, reload) {
        AdminRepository.revenue(months).fold({ report = it; notice = null },
            { notice = session.failureOf(it, if (ar) "تعذر تحميل تقرير الإيرادات." else "Could not load the revenue report.") })
    }
    SabbaqCard(title = stringResource(R.string.ad_revenue_report), modifier = Modifier.testTag("admin-revenue"),
        subtitle = stringResource(R.string.ad_transfers_the_administration_approved_saudi)) {
        AdminChoice(stringResource(R.string.ad_period), listOf(3 to (stringResource(R.string.ad_3_months)), 6 to (stringResource(R.string.ad_6_months)),
            12 to (stringResource(R.string.ad_a_year)), 24 to (stringResource(R.string.ad_two_years))), months, onSelect = { months = it })
        AdminNoticeLine(notice)
        val list = report
        when {
            // A failed load says so with a retry; «loading…» stayed under the failure before (audit 05 M-03).
            list == null && notice != null -> SabbaqButton(stringResource(app.sabbaq.R.string.ss_retry), onClick = { reload++ }, fillWidth = false)
            list == null -> Text(stringResource(app.sabbaq.R.string.ref_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
            list.all { it.transfers.isEmpty() && it.codes == 0 } -> Text(stringResource(R.string.ad_no_income_in_this_period),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> {
                val totals = list.flatMap { it.transfers }.groupBy { it.currency }.mapValues { (_, l) -> l.sumOf { it.amountMinor } to l.sumOf { it.count } }
                totals.forEach { (c, t) ->
                    Text((stringResource(R.string.ad_total_2)) + money(t.first) + " " + AdminControl.currencyLabel(c) + (stringResource(R.string.ad_transfers, t.second)),
                        style = MaterialTheme.typography.titleSmall)
                }
                list.forEach { m ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text(AdminControl.monthLabel(m.month), style = MaterialTheme.typography.labelLarge)
                    if (m.transfers.isEmpty()) AdminFact(stringResource(R.string.ad_transfers_2), stringResource(R.string.ad_none))
                    m.transfers.forEach { t ->
                        AdminFact(money(t.amountMinor) + " " + AdminControl.currencyLabel(t.currency),
                            stringResource(R.string.ad_revenue_transfers,
                                t.count, t.month1, t.month3, t.month12) +
                                (if (t.other > 0) stringResource(R.string.ad_revenue_other, t.other) else ""))
                    }
                    if (m.codes > 0) AdminFact(stringResource(R.string.ad_codes_redeemed), m.codes.toString())
                }
            }
        }
        SabbaqButton(stringResource(app.sabbaq.R.string.sub_refresh), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary)
    }
}

private fun money(minor: Long): String = Payments.money(minor.coerceAtLeast(0))

/** «سجل التدقيق»: every change the administration (and the server for it) made, newest first. */
@Composable
internal fun AdminAuditSection(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    var action by rememberSaveable { mutableStateOf<String?>(null) }
    var actor by rememberSaveable { mutableStateOf<String?>(null) }
    var items by remember { mutableStateOf<List<AdminAuditEntry>>(emptyList()) }
    var actions by remember { mutableStateOf<List<String>>(emptyList()) }
    var actors by remember { mutableStateOf<List<Pair<String, String?>>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var hasMore by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    // A target, a driver's name or a word of the details, and the chips' own filter (audit 20 N-02: 70 actions in a row).
    var query by rememberSaveable { mutableStateOf("") }
    var actionFilter by rememberSaveable { mutableStateOf("") }
    // The period read (null = all) and the group of actions the chips show (audit 20 §8.14).
    var fromDays by rememberSaveable { mutableStateOf<Int?>(null) }
    var group by rememberSaveable { mutableStateOf<AdminControl.ActionGroup?>(null) }
    // The rows opened to their whole detail.
    val opened = remember { androidx.compose.runtime.mutableStateListOf<Long>() }

    // Each load is numbered: an answer for filters no longer on screen is dropped, and a row is never twice in the list
    // (audit A6-06: a repeated id crashed the list's keys).
    var generation by remember { mutableIntStateOf(0) }
    suspend fun load(before: Long?) {
        val mine = if (before == null) ++generation else generation
        loading = true
        AdminRepository.auditLog(before, action, PAGE, actor, query, fromDays).fold({ page ->
            if (mine != generation) return@fold
            items = if (before == null) page.items else (items + page.items).distinctBy { it.id }
            if (page.actions.isNotEmpty()) actions = page.actions
            if (page.actors.isNotEmpty()) actors = page.actors
            hasMore = page.items.size == PAGE; notice = null
        }, { notice = session.failureOf(it, if (ar) "تعذر تحميل سجل التدقيق." else "Could not load the audit log.") })
        loading = false
    }
    LaunchedEffect(action, actor, reload, query, fromDays) {
        if (query.isNotBlank()) kotlinx.coroutines.delay(400)
        load(null)
    }
    // The log as a file with the filters on screen (0123).
    var exportDays by rememberSaveable { mutableIntStateOf(30) }
    // Read page by page into a cache file with the filters on screen, then saved or shared (audit 20 U-03).
    val export = rememberAdminExport(session)
    val exporting = export.progress != null

    LazyColumn(Modifier.fillMaxSize().testTag("admin-audit"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "head") {
            SabbaqCard(title = stringResource(R.string.ad_audit_log),
                subtitle = stringResource(R.string.ad_who_changed_what_and_when)) {
                AdminField(stringResource(R.string.ad_audit_search), query, { query = it.take(60) }, maxLength = 60,
                    modifier = Modifier.testTag("admin-audit-search"))
                AdminField(stringResource(R.string.ad_audit_action_filter), actionFilter, { actionFilter = it.take(30) }, maxLength = 30)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (listOf<AdminControl.ActionGroup?>(null) + AdminControl.ActionGroup.entries).forEach { g ->
                        SabbaqChip(selected = group == g, onClick = { group = g }, label = { Text(stringResource(when (g) {
                            null -> R.string.ad_audit_group_all
                            AdminControl.ActionGroup.SECURITY -> R.string.ad_audit_group_security
                            AdminControl.ActionGroup.FINANCE -> R.string.ad_audit_group_finance
                            AdminControl.ActionGroup.ZONES -> R.string.ad_audit_group_zones
                            AdminControl.ActionGroup.ENGINE -> R.string.ad_audit_group_engine
                            AdminControl.ActionGroup.OTHER -> R.string.ad_audit_group_other
                        }), maxLines = 1) })
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf<Int?>(null, 1, 7, 30, 90).forEach { d ->
                        SabbaqChip(selected = fromDays == d, onClick = { fromDays = d },
                            label = { Text(if (d == null) stringResource(R.string.ad_audit_period_all) else stringResource(R.string.ad_audit_period_days, d), maxLines = 1) })
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SabbaqChip(selected = action == null, onClick = { action = null }, label = { Text(stringResource(app.sabbaq.R.string.afe_target_all)) })
                    actions.filter { (group == null || AdminControl.actionGroup(it) == group) &&
                            (actionFilter.isBlank() || AdminControl.actionLabel(it).contains(actionFilter.trim(), ignoreCase = true)) || action == it }
                        .forEach { a -> SabbaqChip(selected = action == a, onClick = { action = a }, label = { Text(AdminControl.actionLabel(a), maxLines = 1) }) }
                }
                // Who did it (0113): every administrator who acted in 90 days, and the server's own changes.
                if (actors.isNotEmpty()) {
                    Text(stringResource(R.string.ad_audit_by_label), style = MaterialTheme.typography.labelLarge)
                    Row(Modifier.horizontalScroll(rememberScrollState()).testTag("admin-audit-actors"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SabbaqChip(selected = actor == null, onClick = { actor = null }, label = { Text(stringResource(app.sabbaq.R.string.afe_target_all)) })
                        actors.forEach { (id, label) ->
                            SabbaqChip(selected = actor == id, onClick = { actor = id }, label = {
                                Text(if (id == AdminControl.SERVER_ACTOR) stringResource(R.string.ad_audit_server_actor) else label ?: id.take(8), maxLines = 1)
                            })
                        }
                    }
                }
                Text(stringResource(R.string.ad_audit_export_days), style = MaterialTheme.typography.labelLarge)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(7, 30, 90, 365).forEach { d ->
                        SabbaqChip(selected = exportDays == d, onClick = { exportDays = d }, label = { Text(stringResource(R.string.ad_days, d)) })
                    }
                }
                SabbaqButton(stringResource(R.string.ad_audit_export), style = SabbaqButtonStyle.Secondary, busy = exporting,
                    enabled = !exporting, modifier = Modifier.testTag("admin-audit-export"), onClick = {
                        val d = exportDays; val a = action; val by = actor
                        export.start("sabbaq_audit_${d}d.csv") { out, progress -> AdminRepository.exportAudit(out, d, a, by, progress) }
                    })
                AdminNoticeLine(notice)
            }
        }
        if (!loading && items.isEmpty()) item(key = "empty") {
            Text(stringResource(R.string.ad_no_entries), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(items, key = { it.id }) { e ->
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(AdminControl.actionLabel(e.action), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Text(formatDateTime(e.at), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(listOfNotNull(e.actor?.let { (stringResource(R.string.ad_by)) + it }, (e.targetName ?: e.target?.take(40))?.let { (stringResource(R.string.ad_on)) + it })
                    .joinToString(" · ").ifEmpty { stringResource(R.string.ad_server) },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                // A tap opens the whole detail, every field on its line (audit 20 §8.14: it was cut at 160 characters).
                if (e.detailFull != null && e.id in opened) Text(e.detailFull, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth().clickable { opened.remove(e.id) })
                else e.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().clickable { opened.add(e.id) }) }
                HorizontalDivider(Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
        item(key = "more") {
            if (hasMore) SabbaqButton(stringResource(R.string.ad_show_older), style = SabbaqButtonStyle.Secondary, busy = loading,
                busyText = stringResource(app.sabbaq.R.string.ref_loading), onClick = { if (!loading) scope.launch { load(items.lastOrNull()?.id) } })
            else SabbaqButton(stringResource(app.sabbaq.R.string.sub_refresh), style = SabbaqButtonStyle.Secondary, busy = loading,
                busyText = stringResource(app.sabbaq.R.string.ref_loading), onClick = { reload++ })
        }
    }
}

private const val PAGE = 50

/** «المدراء»: who can open this panel; add by the e-mail or phone of an account that signed in, remove with a confirmation. */
@Composable
internal fun AdminAdminsCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var admins by remember { mutableStateOf<AdminUiState<List<AdminAccount>>>(AdminUiState.Loading) }
    var identity by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var confirmAdd by remember { mutableStateOf(false) }
    var confirmRole by remember { mutableStateOf<Pair<AdminAccount, String>?>(null) }
    var newRole by remember { mutableStateOf(AdminRoles.SUPPORT) }
    var confirmRemove by remember { mutableStateOf<AdminAccount?>(null) }
    // A failed load said «loading» for ever with no way to try again (review admin #10). A reload keeps the list on screen
    // until the new one comes; only a failed one goes back to «loading».
    LaunchedEffect(reload) {
        if (admins is AdminUiState.Failed) admins = AdminUiState.Loading
        AdminRepository.admins().fold({ admins = AdminUiState.Ready(it) }, {
            val why = session.failureOf(it, if (ar) "تعذر تحميل المدراء." else "Could not load the administrators.")
            admins = AdminUiState.Failed(why)
            notice = why
        })
    }
    // The words come from the panel's one table of refusals (Gemini 279 #184).
    fun reason(code: String): String = app.sabbaq.admin.AdminErrors.text(code)
        ?: if (ar) "رفض الخادم العملية." else "The server refused the operation."
    LazyColumn(Modifier.fillMaxSize().testTag("admin-admins"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "card") {
            SabbaqCard(title = stringResource(R.string.ad_administrators),
                subtitle = stringResource(R.string.ad_every_administrator_has_the_full)) {
                val state = admins
                val l = state.value
                if (state is AdminUiState.Failed) {
                    Text(stringResource(R.string.ad_load_failed_retry), color = MaterialTheme.colorScheme.error)
                    SabbaqButton(stringResource(app.sabbaq.R.string.ss_retry), style = SabbaqButtonStyle.Secondary, modifier = Modifier.testTag("admin-admins-retry"),
                        onClick = { reload++ })
                } else if (l == null) Text(stringResource(app.sabbaq.R.string.ref_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
                l?.forEach { a ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(a.label + if (a.me) (stringResource(R.string.ad_you)) else "", style = MaterialTheme.typography.titleSmall)
                            Text((stringResource(R.string.ad_last_sign_in)) + formatDateTime(a.lastSignIn), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(stringResource(R.string.ad_role_line, AdminRoles.label(a.role), AdminRoles.describe(a.role)),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            // A full administrator changes another's role (0124); one's own stays as it is.
                            if (!a.me && session.role == AdminRoles.FULL) Row(Modifier.horizontalScroll(rememberScrollState()).testTag("admin-role-${a.userId}"),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                AdminRoles.ALL.forEach { r ->
                                    // A role changes only after its own confirmation (audit 20 H-05: a tap while scrolling made an owner).
                                    SabbaqChip(selected = a.role == r, enabled = !busy, label = { Text(AdminRoles.label(r)) }, onClick = {
                                        if (r != a.role) confirmRole = a to r
                                    })
                                }
                            }
                        }
                        // Signed out on every phone without losing the role (audit 18 §8.4: a phone lost with the panel open).
                        if (!a.me && session.role == AdminRoles.FULL) TextButton(enabled = !busy, onClick = {
                            scope.launch {
                                busy = true
                                AdminRepository.signOutDriver(a.userId, "admin_sign_out").fold(
                                    { notice = success(if (ar) "سُجّل خروج ${a.label} من كل الأجهزة." else "${a.label} was signed out on every phone.") },
                                    { notice = session.failureOf(it, if (ar) "تعذر تسجيل الخروج." else "Could not sign out.") })
                                busy = false
                            }
                        }) { Text(stringResource(R.string.ad_admin_sign_out_all)) }
                        if (!a.me && l.size > 1) TextButton(onClick = { confirmRemove = a }, enabled = !busy) {
                            Text(stringResource(R.string.ad_remove), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                // What each role opens, section by section (audit 20 §8.15), from the same lists the panel and the server use.
                var matrix by rememberSaveable { mutableStateOf(false) }
                TextButton(onClick = { matrix = !matrix }) { Text(stringResource(if (matrix) R.string.ad_roles_matrix_hide else R.string.ad_roles_matrix)) }
                if (matrix) Column(Modifier.fillMaxWidth().testTag("admin-roles-matrix")) {
                    Row { Text("", Modifier.weight(1.4f)); AdminRoles.ALL.forEach { r -> Text(AdminRoles.label(r), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium) } }
                    AdminSection.entries.forEach { s ->
                        Row {
                            Text(stringResource(s.labelRes), Modifier.weight(1.4f), style = MaterialTheme.typography.bodySmall)
                            AdminRoles.ALL.forEach { r ->
                                val has = s in AdminRoles.sections(r)
                                Text(if (has) "✓" else "—", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                                    color = if (has) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                // The new administrator's role is chosen before adding, the least one by default (audit 20 H-05).
                AdminChoice(stringResource(R.string.ad_new_admin_role), AdminRoles.ALL.map { it to AdminRoles.label(it) }, newRole, { newRole = it }, enabled = !busy)
                AdminField(stringResource(R.string.ad_new_administrator_s_e_mail), identity, { identity = it }, maxLength = 120,
                    ltr = true, enabled = !busy, hint = stringResource(R.string.ad_an_account_that_has_signed),
                    modifier = Modifier.testTag("admin-add-identity"))
                SabbaqButton(stringResource(R.string.ad_add_administrator), enabled = !busy, busy = busy, busyText = stringResource(R.string.ad_working),
                    modifier = Modifier.testTag("admin-add"), onClick = {
                        if (!AdminControl.identityOk(identity)) notice = failure(if (ar) "أدخل بريدًا صحيحًا أو رقم جوال." else "Enter a valid e-mail or phone number.")
                        else confirmAdd = true
                    })
                AdminNoticeLine(notice)
            }
        }
    }
    if (confirmAdd) AdminConfirm(
        title = stringResource(R.string.ad_add_an_administrator),
        text = stringResource(R.string.ad_will_have_the_role, identity.trim(), AdminRoles.label(newRole), AdminRoles.describe(newRole)),
        confirm = stringResource(R.string.ad_add),
        onConfirm = {
            scope.launch {
                busy = true
                AdminRepository.addAdmin(identity, newRole).fold({ r ->
                    notice = if (r.error == null) success(if (ar) "أُضيف المدير: ${r.added ?: ""}" else "Administrator added: ${r.added ?: ""}").also { identity = ""; reload++ }
                        else failure(reason(r.error))
                }, { notice = session.failureOf(it, if (ar) "تعذرت الإضافة." else "Could not add.") })
                busy = false
            }
        },
        onDismiss = { confirmAdd = false },
     destructive = true)
    confirmRole?.let { (a, r) ->
        AdminConfirm(
            title = stringResource(R.string.ad_change_role_t),
            text = stringResource(R.string.ad_change_role_q, a.label, AdminRoles.label(a.role), AdminRoles.label(r), AdminRoles.describe(r)),
            confirm = stringResource(R.string.ad_change_role),
            onConfirm = {
                confirmRole = null
                scope.launch {
                    busy = true
                    AdminRepository.setAdminRole(a.userId, r).fold(
                        { notice = success(if (ar) "صلاحيات ${a.label}: ${AdminRoles.label(r)}." else "${a.label}: ${AdminRoles.label(r)}."); reload++ },
                        { notice = session.failureOf(it, if (ar) "لم تتغير الصلاحيات." else "The role did not change.") })
                    busy = false
                }
            },
            onDismiss = { confirmRole = null }, destructive = true)
    }
    confirmRemove?.let { a ->
        AdminConfirm(
            title = stringResource(R.string.ad_remove_an_administrator),
            text = stringResource(R.string.ad_will_no_longer_be_able, a.label),
            confirm = stringResource(R.string.ad_remove),
            onConfirm = {
                scope.launch {
                    busy = true
                    AdminRepository.removeAdmin(a.userId).fold({ err ->
                        notice = if (err == null) success(if (ar) "أُزيل المدير." else "Administrator removed.").also { reload++ } else failure(reason(err))
                    }, { notice = session.failureOf(it, if (ar) "تعذرت الإزالة." else "Could not remove.") })
                    busy = false
                }
            },
            onDismiss = { confirmRemove = null },
         destructive = true)
    }
}

/** The phone the panel runs on (audit 22 §4.1): no screen lock leaves the lock without a guard; USB debugging lets a computer read it. */
@Composable
private fun rememberPhoneRisks(): Pair<Boolean, Boolean> {
    val context = androidx.compose.ui.platform.LocalContext.current
    val keyguard = remember { context.getSystemService(android.app.KeyguardManager::class.java) }
    val noLock = keyguard?.isDeviceSecure != true
    val adb = remember { runCatching { android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.ADB_ENABLED, 0) == 1 }.getOrDefault(false) }
    return noLock to adb
}

/** On «الرئيسية» only when this phone puts the panel at risk, with the way to the security page; nothing otherwise. */
@Composable
internal fun AdminDeviceWarning(onOpen: () -> Unit) {
    val (noLock, adb) = rememberPhoneRisks()
    if (!noLock && !adb) return
    app.sabbaq.ui.SabbaqCard(title = stringResource(R.string.ad_device_warning_title), destructive = true,
        modifier = Modifier.testTag("admin-device-warning")) {
        if (noLock) Text(stringResource(R.string.ad_device_no_lock), style = MaterialTheme.typography.bodySmall)
        if (adb) Text(stringResource(R.string.ad_device_adb), style = MaterialTheme.typography.bodySmall)
        app.sabbaq.ui.SabbaqButton(stringResource(R.string.ad_device_warning_open), onClick = onOpen,
            style = app.sabbaq.ui.SabbaqButtonStyle.Secondary, fillWidth = false)
    }
}

/**
 * «الإعدادات ← الأمان» (owner, 2026-12-05: the lock card sat second on «الرئيسية», settings rarely changed among the
 * day's work): the phone's state, the idle lock, quiet nights and screen protection, each in its own card with what it
 * does. Locking now is the lock in the panel's top bar, reachable from every section.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdminSecuritySection(onLockNow: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences(app.sabbaq.admin.AdminPrefs.FILE, android.content.Context.MODE_PRIVATE) }
    var idle by remember { mutableStateOf(prefs.getLong(app.sabbaq.admin.AdminPrefs.IDLE_MS, AdminSession.IDLE_LIMIT_MILLIS)) }
    var quiet by remember { mutableStateOf(prefs.getBoolean(app.sabbaq.admin.AdminPrefs.QUIET_NIGHTS, false)) }
    var secure by remember { mutableStateOf(prefs.getBoolean(app.sabbaq.admin.AdminPrefs.SECURE_SCREEN, false)) }
    val (noLock, adb) = rememberPhoneRisks()
    LazyColumn(Modifier.fillMaxSize().testTag("admin-security"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "phone") {
            app.sabbaq.ui.SabbaqCard(title = stringResource(R.string.ad_sec_phone_title), destructive = noLock || adb) {
                if (noLock) Text(stringResource(R.string.ad_device_no_lock), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                if (adb) Text(stringResource(R.string.ad_device_adb), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                if (!noLock && !adb) Text(stringResource(R.string.ad_sec_phone_ok), style = MaterialTheme.typography.bodyMedium)
                app.sabbaq.ui.SabbaqButton(stringResource(R.string.ad_lock_now), onClick = onLockNow, style = app.sabbaq.ui.SabbaqButtonStyle.Secondary,
                    modifier = Modifier.testTag("admin-lock-now"))
            }
        }
        item(key = "idle") {
            app.sabbaq.ui.SabbaqCard(title = stringResource(R.string.ad_sec_idle_title), subtitle = stringResource(R.string.ad_sec_idle_sub)) {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(60_000L, 5 * 60_000L, 15 * 60_000L).forEach { ms ->
                        app.sabbaq.ui.SabbaqChip(selected = idle == ms, onClick = {
                            idle = ms; AdminSession.idleLimitMillis = ms
                            prefs.edit().putLong(app.sabbaq.admin.AdminPrefs.IDLE_MS, ms).apply()
                        }, label = { Text(stringResource(R.string.ad_lock_after, (ms / 60_000L).toInt())) })
                    }
                }
            }
        }
        item(key = "quiet") {
            AdminSecuritySwitch(stringResource(R.string.ad_sec_quiet_title), stringResource(R.string.ad_quiet_nights), quiet, "admin-quiet-nights") {
                quiet = it; prefs.edit().putBoolean(app.sabbaq.admin.AdminPrefs.QUIET_NIGHTS, it).apply()
            }
        }
        item(key = "secure") {
            AdminSecuritySwitch(stringResource(R.string.ad_sec_screen_title), stringResource(R.string.ad_secure_screen), secure, "admin-secure-screen") {
                secure = it; prefs.edit().putBoolean(app.sabbaq.admin.AdminPrefs.SECURE_SCREEN, it).apply()
                (context as? android.app.Activity)?.let(app.sabbaq.admin.AdminActivity::applySecureScreen)
            }
        }
    }
}

/** One setting of the security page: its title and what it does on the left, its switch on the right; the row toggles. */
@Composable
private fun AdminSecuritySwitch(title: String, what: String, on: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    app.sabbaq.ui.SabbaqCard {
        Row(Modifier.fillMaxWidth().clickable { onChange(!on) }.testTag(tag), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(what, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            androidx.compose.material3.Switch(checked = on, onCheckedChange = onChange)
        }
    }
}
