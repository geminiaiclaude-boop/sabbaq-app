package app.sabbaq.ui.admin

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
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.FilterChip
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
    data object Support : HomeTarget
    data object Learning : HomeTarget
    data object GroupMessage : HomeTarget
    data object Engine : HomeTarget
    data object Releases : HomeTarget
    data object LoginProblems : HomeTarget
}

/**
 * «الرئيسية»: what needs a decision now, the fleet in numbers (each number opens its list), this
 * month's income, and a search that finds any driver from here.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdminHomeSection(home: AdminHome?, failure: String?, refreshing: Boolean, onRefresh: () -> Unit, go: (HomeTarget) -> Unit) {
    val ar = LocaleManager.isArabic()
    var query by rememberSaveable { mutableStateOf("") }
    LazyColumn(Modifier.fillMaxSize().testTag("admin-home"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "search") {
            OutlinedTextField(
                value = query, onValueChange = { query = it.take(40) }, singleLine = true,
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                label = { Text(if (ar) "ابحث عن سائق بالاسم أو الجوال" else "Find a driver by name or phone") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { if (query.isNotBlank()) go(HomeTarget.Drivers(DriverFilter.ALL, query.trim())) }),
                modifier = Modifier.fillMaxWidth().testTag("admin-home-search"),
            )
        }
        failure?.let { item(key = "failure") { SabbaqAnimatedMessage(it, SabbaqTone.Error) } }
        if (home == null) {
            item(key = "loading") {
                Text(if (refreshing) (if (ar) "جارٍ التحميل…" else "Loading…") else "", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item(key = "retry") { SabbaqButton(if (ar) "إعادة المحاولة" else "Try again", onClick = onRefresh, style = SabbaqButtonStyle.Secondary) }
            return@LazyColumn
        }
        item(key = "waiting") {
            SabbaqCard(title = if (ar) "تنتظرك" else "Waiting for you", icon = Icons.Outlined.NotificationsActive, modifier = Modifier.testTag("admin-home-waiting")) {
                val rows = buildList {
                    if (home.pendingPayments > 0) add(Triple(if (ar) "تحويلات بانتظار المراجعة" else "Transfers to review", home.pendingPayments, HomeTarget.PaymentRequests))
                    if (home.supportOpen > 0) add(Triple(if (ar) "محادثات دعم غير مقروءة (${home.supportUnread} رسالة)" else "Unread support chats (${home.supportUnread} messages)", home.supportOpen, HomeTarget.Support))
                    if (home.learningWaiting > 0) add(Triple(if (ar) "كلمات تنتظر اعتمادك" else "Words waiting for approval", home.learningWaiting, HomeTarget.Learning))
                    if (home.expiring3d > 0) add(Triple(if (ar) "اشتراكات تنتهي خلال 3 أيام" else "Access ending within 3 days", home.expiring3d, HomeTarget.Drivers(DriverFilter.EXPIRING)))
                }
                if (rows.isEmpty()) Text(if (ar) "لا شيء ينتظرك الآن." else "Nothing waits for you now.", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                rows.forEach { (label, count, target) -> WaitingRow(label, count) { go(target) } }
            }
        }
        item(key = "fleet") {
            SabbaqCard(title = if (ar) "الأسطول الآن" else "The fleet now", icon = Icons.Outlined.Insights) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HomeTile(if (ar) "كل السائقين" else "All drivers", home.drivers, if (ar) "+${home.new7d} هذا الأسبوع" else "+${home.new7d} this week") { go(HomeTarget.Drivers(DriverFilter.ALL)) }
                    HomeTile(if (ar) "أعضاء جدد اليوم" else "New members today", home.newToday, if (ar) "${home.new24h} آخر 24 ساعة" else "${home.new24h} in the last 24 hours") { go(HomeTarget.Drivers(DriverFilter.NEW)) }
                    HomeTile(if (ar) "يراقبون الآن" else "Monitoring now", home.monitoring, if (ar) "${home.online} متصل" else "${home.online} online") { go(HomeTarget.Drivers(DriverFilter.MONITORING)) }
                    HomeTile(if (ar) "مشتركون" else "Subscribers", home.subscribed) { go(HomeTarget.Drivers(DriverFilter.SUBSCRIBED)) }
                    HomeTile(if (ar) "في التجربة" else "On trial", home.trial) { go(HomeTarget.Drivers(DriverFilter.TRIAL)) }
                    HomeTile(if (ar) "ينتهي خلال 3 أيام" else "Ending in 3 days", home.expiring3d) { go(HomeTarget.Drivers(DriverFilter.EXPIRING)) }
                    HomeTile(if (ar) "منتهٍ" else "Expired", home.expired) { go(HomeTarget.Drivers(DriverFilter.EXPIRED)) }
                    HomeTile(if (ar) "موقوف" else "Suspended", home.banned) { go(HomeTarget.Drivers(DriverFilter.BANNED)) }
                }
            }
        }
        item(key = "month") {
            SabbaqCard(title = if (ar) "هذا الشهر" else "This month", icon = Icons.Outlined.Payments) {
                if (home.monthRevenue.isEmpty()) AdminFact(if (ar) "الإيراد" else "Income", if (ar) "لا تحويلات مقبولة بعد" else "No approved transfers yet")
                home.monthRevenue.forEach { (currency, minor) ->
                    AdminFact(if (ar) "الإيراد" else "Income", Payments.money(minor.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) + " " + AdminControl.currencyLabel(currency))
                }
                AdminFact(if (ar) "تحويلات مقبولة" else "Approved transfers", home.monthApproved.toString())
                AdminFact(if (ar) "أكواد مستخدمة" else "Codes redeemed", home.monthCodes.toString())
                TextButton(onClick = { go(HomeTarget.Revenue) }) { Text(if (ar) "تقرير الإيرادات" else "Revenue report") }
            }
        }
        item(key = "quick") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SabbaqButton(if (ar) "إشعار لمجموعة" else "Message a group", onClick = { go(HomeTarget.GroupMessage) }, style = SabbaqButtonStyle.Secondary,
                    modifier = Modifier.weight(1f))
                SabbaqButton(if (ar) "تحديث" else "Refresh", onClick = onRefresh, style = SabbaqButtonStyle.Secondary, busy = refreshing,
                    busyText = if (ar) "جارٍ التحديث…" else "Refreshing…", modifier = Modifier.weight(1f))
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
    SabbaqCard(title = if (ar) "تقرير الإيرادات" else "Revenue report", icon = Icons.Outlined.Insights, modifier = Modifier.testTag("admin-revenue"),
        subtitle = if (ar) "التحويلات التي وافقت عليها الإدارة، بتوقيت السعودية." else "Transfers the administration approved, Saudi time.") {
        AdminChoice(if (ar) "المدة" else "Period", listOf(3 to (if (ar) "3 أشهر" else "3 months"), 6 to (if (ar) "6 أشهر" else "6 months"),
            12 to (if (ar) "سنة" else "A year"), 24 to (if (ar) "سنتان" else "Two years")), months, onSelect = { months = it })
        SabbaqAnimatedMessage(notice?.text, notice?.tone ?: SabbaqTone.Info)
        val list = report
        when {
            list == null -> Text(if (ar) "جارٍ التحميل…" else "Loading…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            list.all { it.transfers.isEmpty() && it.codes == 0 } -> Text(if (ar) "لا إيرادات في هذه المدة." else "No income in this period.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> {
                val totals = list.flatMap { it.transfers }.groupBy { it.currency }.mapValues { (_, l) -> l.sumOf { it.amountMinor } to l.sumOf { it.count } }
                totals.forEach { (c, t) ->
                    Text((if (ar) "المجموع: " else "Total: ") + money(t.first) + " " + AdminControl.currencyLabel(c) + (if (ar) " · ${t.second} تحويل" else " · ${t.second} transfers"),
                        style = MaterialTheme.typography.titleSmall)
                }
                list.forEach { m ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text(AdminControl.monthLabel(m.month), style = MaterialTheme.typography.labelLarge)
                    if (m.transfers.isEmpty()) AdminFact(if (ar) "التحويلات" else "Transfers", if (ar) "لا شيء" else "None")
                    m.transfers.forEach { t ->
                        AdminFact(money(t.amountMinor) + " " + AdminControl.currencyLabel(t.currency),
                            if (ar) "${t.count} تحويل · شهري ${t.month1} · 3 أشهر ${t.month3} · سنوي ${t.month12}" + (if (t.other > 0) " · أخرى ${t.other}" else "")
                            else "${t.count} transfers · monthly ${t.month1} · 3 months ${t.month3} · yearly ${t.month12}" + (if (t.other > 0) " · other ${t.other}" else ""))
                    }
                    if (m.codes > 0) AdminFact(if (ar) "أكواد مستخدمة" else "Codes redeemed", m.codes.toString())
                }
            }
        }
        SabbaqButton(if (ar) "تحديث" else "Refresh", onClick = { reload++ }, style = SabbaqButtonStyle.Secondary)
    }
}

private fun money(minor: Long): String = Payments.money(minor.coerceIn(0, Int.MAX_VALUE.toLong()).toInt())

/** «سجل التدقيق»: every change the administration (and the server for it) made, newest first. */
@Composable
internal fun AdminAuditSection(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    var action by rememberSaveable { mutableStateOf<String?>(null) }
    var items by remember { mutableStateOf<List<AdminAuditEntry>>(emptyList()) }
    var actions by remember { mutableStateOf<List<String>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var hasMore by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    suspend fun load(before: Long?) {
        loading = true
        AdminRepository.auditLog(before, action, PAGE).fold({ page ->
            items = if (before == null) page.items else items + page.items
            if (page.actions.isNotEmpty()) actions = page.actions
            hasMore = page.items.size == PAGE; notice = null
        }, { notice = session.failureOf(it, if (ar) "تعذر تحميل سجل التدقيق." else "Could not load the audit log.") })
        loading = false
    }
    LaunchedEffect(action, reload) { load(null) }

    LazyColumn(Modifier.fillMaxSize().testTag("admin-audit"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "head") {
            SabbaqCard(title = if (ar) "سجل التدقيق" else "Audit log", icon = Icons.Outlined.History,
                subtitle = if (ar) "من غيّر ماذا ومتى. لا يُعدَّل ولا يُحذف." else "Who changed what and when. It cannot be edited or deleted.") {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SabbaqChip(selected = action == null, onClick = { action = null }, label = { Text(if (ar) "الكل" else "All") })
                    actions.forEach { a -> SabbaqChip(selected = action == a, onClick = { action = a }, label = { Text(AdminControl.actionLabel(a), maxLines = 1) }) }
                }
                SabbaqAnimatedMessage(notice?.text, notice?.tone ?: SabbaqTone.Info)
            }
        }
        if (!loading && items.isEmpty()) item(key = "empty") {
            Text(if (ar) "لا سجلات." else "No entries.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(items, key = { it.id }) { e ->
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(AdminControl.actionLabel(e.action), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Text(formatDateTime(e.at), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(listOfNotNull(e.actor?.let { (if (ar) "بواسطة " else "by ") + it }, (e.targetName ?: e.target?.take(40))?.let { (if (ar) "على " else "on ") + it })
                    .joinToString(" · ").ifEmpty { if (ar) "الخادم" else "Server" },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                e.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                HorizontalDivider(Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
        item(key = "more") {
            if (hasMore) SabbaqButton(if (ar) "عرض الأقدم" else "Show older", style = SabbaqButtonStyle.Secondary, busy = loading,
                busyText = if (ar) "جارٍ التحميل…" else "Loading…", onClick = { scope.launch { load(items.lastOrNull()?.id) } })
            else SabbaqButton(if (ar) "تحديث" else "Refresh", style = SabbaqButtonStyle.Secondary, busy = loading,
                busyText = if (ar) "جارٍ التحميل…" else "Loading…", onClick = { reload++ })
        }
    }
}

private const val PAGE = 50

/** «المدراء»: who can open this panel; add by the e-mail or phone of an account that signed in, remove with a confirmation. */
@Composable
internal fun AdminAdminsCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf<List<AdminAccount>?>(null) }
    var identity by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var confirmAdd by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf<AdminAccount?>(null) }
    LaunchedEffect(reload) {
        AdminRepository.admins().fold({ list = it }, { notice = session.failureOf(it, if (ar) "تعذر تحميل المدراء." else "Could not load the administrators.") })
    }
    fun reason(code: String): String = when (code) {
        "no_account" -> if (ar) "لا يوجد حساب بهذا البريد أو الجوال. يجب أن يسجّل الدخول في سبّاق مرة أولًا." else "No account with this e-mail or phone. They must sign in to Sabbaq once first."
        "already_admin" -> if (ar) "هذا الحساب مدير بالفعل." else "This account is already an administrator."
        "ambiguous" -> if (ar) "أكثر من حساب بهذا البريد؛ استخدم الجوال." else "More than one account has this e-mail; use the phone."
        "bad_identity" -> if (ar) "اكتب الجوال كاملًا: 05XXXXXXXX أو +966… أو +962…" else "Write the full phone: 05XXXXXXXX, +966… or +962…"
        "self" -> if (ar) "لا يمكنك إزالة نفسك." else "You cannot remove yourself."
        "last_admin" -> if (ar) "لا يمكن إزالة آخر مدير." else "The last administrator cannot be removed."
        else -> if (ar) "رفض الخادم العملية." else "The server refused the operation."
    }
    LazyColumn(Modifier.fillMaxSize().testTag("admin-admins"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "card") {
            SabbaqCard(title = if (ar) "المدراء" else "Administrators", icon = Icons.Outlined.AdminPanelSettings,
                subtitle = if (ar) "كل مدير يملك لوحة الإدارة كاملة. تُسجَّل كل إضافة وإزالة." else "Every administrator has the full panel. Each addition and removal is audited.") {
                val l = list
                if (l == null) Text(if (ar) "جارٍ التحميل…" else "Loading…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                l?.forEach { a ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(a.label + if (a.me) (if (ar) " (أنت)" else " (you)") else "", style = MaterialTheme.typography.titleSmall)
                            Text((if (ar) "آخر دخول: " else "Last sign-in: ") + formatDateTime(a.lastSignIn), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (!a.me && l.size > 1) TextButton(onClick = { confirmRemove = a }, enabled = !busy) {
                            Text(if (ar) "إزالة" else "Remove", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                AdminField(if (ar) "بريد أو جوال المدير الجديد" else "New administrator's e-mail or phone", identity, { identity = it }, maxLength = 120,
                    ltr = true, enabled = !busy, hint = if (ar) "حساب سجّل الدخول في سبّاق من قبل." else "An account that has signed in to Sabbaq before.",
                    modifier = Modifier.testTag("admin-add-identity"))
                SabbaqButton(if (ar) "إضافة مدير" else "Add administrator", enabled = !busy, busy = busy, busyText = if (ar) "جارٍ التنفيذ…" else "Working…",
                    modifier = Modifier.testTag("admin-add"), onClick = {
                        if (!AdminControl.identityOk(identity)) notice = failure(if (ar) "أدخل بريدًا صحيحًا أو رقم جوال." else "Enter a valid e-mail or phone number.")
                        else confirmAdd = true
                    })
                SabbaqAnimatedMessage(notice?.text, notice?.tone ?: SabbaqTone.Info)
            }
        }
    }
    if (confirmAdd) AdminConfirm(
        title = if (ar) "إضافة مدير" else "Add an administrator",
        text = if (ar) "سيملك ${identity.trim()} لوحة الإدارة كاملة: السائقين والمدفوعات والإعدادات." else "${identity.trim()} will have the full panel: drivers, payments and settings.",
        confirm = if (ar) "إضافة" else "Add",
        onConfirm = {
            scope.launch {
                busy = true
                AdminRepository.addAdmin(identity).fold({ r ->
                    notice = if (r.error == null) success(if (ar) "أُضيف المدير: ${r.added ?: ""}" else "Administrator added: ${r.added ?: ""}").also { identity = ""; reload++ }
                        else failure(reason(r.error))
                }, { notice = session.failureOf(it, if (ar) "تعذرت الإضافة." else "Could not add.") })
                busy = false
            }
        },
        onDismiss = { confirmAdd = false },
    )
    confirmRemove?.let { a ->
        AdminConfirm(
            title = if (ar) "إزالة مدير" else "Remove an administrator",
            text = if (ar) "لن يستطيع ${a.label} فتح لوحة الإدارة بعد الآن." else "${a.label} will no longer be able to open the panel.",
            confirm = if (ar) "إزالة" else "Remove",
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
        )
    }
}
