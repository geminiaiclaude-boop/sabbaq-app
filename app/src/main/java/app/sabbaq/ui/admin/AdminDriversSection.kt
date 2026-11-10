package app.sabbaq.ui.admin

import app.sabbaq.ui.SabbaqChip
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.admin.AdminConsole
import app.sabbaq.admin.AdminDriverDetail
import app.sabbaq.admin.AdminDriverList
import app.sabbaq.admin.AdminDriverRow
import app.sabbaq.admin.AdminRepository
import app.sabbaq.admin.DriverFilter
import app.sabbaq.admin.LiveState
import app.sabbaq.admin.PlanState
import app.sabbaq.ui.SabbaqAnimatedMessage
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import app.sabbaq.ui.SabbaqTone
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun driverStatusLabel(status: String): String = when (status) {
    "active" -> (if (LocaleManager.isArabic()) "مفعّل" else "Active")
    "pending" -> (if (LocaleManager.isArabic()) "بانتظار التفعيل" else "Pending activation")
    "rejected" -> (if (LocaleManager.isArabic()) "مرفوض" else "Rejected")
    "banned" -> (if (LocaleManager.isArabic()) "محظور" else "Banned")
    else -> status
}

private val Monitoring = Color(0xFF1E9E5A)
private val OnlineIdle = Color(0xFFE0A100)

@Composable
private fun liveColor(state: LiveState): Color = when (state) {
    LiveState.MONITORING -> Monitoring
    LiveState.ONLINE -> OnlineIdle
    else -> MaterialTheme.colorScheme.outline
}

@Composable
private fun planColors(plan: PlanState): Pair<Color, Color> = when (plan) {
    PlanState.SUBSCRIBED -> Monitoring.copy(alpha = 0.16f) to Monitoring
    PlanState.TRIAL -> OnlineIdle.copy(alpha = 0.18f) to Color(0xFF8A6200)
    PlanState.EXPIRED -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.error
    PlanState.NONE -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
}

/** The plan as a small coloured label: one word per state, never a bare date. */
@Composable
private fun PlanPill(plan: PlanState) {
    val (bg, fg) = planColors(plan)
    Text(
        AdminConsole.planLabel(plan),
        style = MaterialTheme.typography.labelMedium,
        color = fg,
        maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(bg).padding(horizontal = 10.dp, vertical = 3.dp),
    )
}

@Composable
private fun LiveDot(state: LiveState, size: Int = 10) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(liveColor(state)))
}

/**
 * «السائقون»: a table of every account, newest activity first. Each row reads at a glance (live
 * state, name and phone, plan, last seen) and opens the driver's own page. Search and filters run
 * on the server, over every account, not just the loaded page.
 */
@Composable
internal fun AdminDriversSection(session: AdminSession, consume: () -> AdminRequest?, open: (AdminRequest) -> Unit) {
    var openDriver by rememberSaveable { mutableStateOf<String?>(null) }
    var preset by remember { mutableStateOf<AdminRequest.OpenDrivers?>(null) }
    // Said on the list the page returns to: the page of a deleted account no longer exists.
    var flash by remember { mutableStateOf<AdminNotice?>(null) }
    LaunchedEffect(Unit) {
        when (val r = consume()) {
            is AdminRequest.OpenDriver -> openDriver = r.driverId
            is AdminRequest.OpenDrivers -> { preset = r; openDriver = null }
            else -> Unit
        }
    }
    BackHandler(enabled = openDriver != null) { openDriver = null }
    val id = openDriver
    if (id != null) {
        AdminDriverPage(session, id, open, onBack = { openDriver = null }, onDeleted = { flash = it; openDriver = null })
    } else {
        DriversTable(session, preset, flash, onOpen = { flash = null; openDriver = it })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DriversTable(session: AdminSession, preset: AdminRequest.OpenDrivers?, flash: AdminNotice?, onOpen: (String) -> Unit) {
    val ar = LocaleManager.isArabic()
    var offset by rememberSaveable { mutableIntStateOf(0) }
    var filter by rememberSaveable { mutableStateOf(DriverFilter.ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    var page by remember { mutableStateOf<AdminDriverList?>(null) }
    var loading by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var exporting by remember { mutableStateOf(false) }
    var pendingCsv by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    // A number on the home page opens its list here.
    LaunchedEffect(preset) { preset?.let { filter = it.filter; query = it.query; offset = 0 } }
    val saveFile = app.sabbaq.ui.rememberLauncherOrNull(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val export = pendingCsv
        pendingCsv = null
        if (uri == null || export == null) return@rememberLauncherOrNull
        scope.launch {
            val written = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(export.first.toByteArray(Charsets.UTF_8)) } != null }
                    .getOrDefault(false)
            }
            notice = if (written) success(if (ar) "حُفظ ملف فيه ${export.second} سائقًا. فيه أرقام جوالات: احفظه في مكان آمن." else "Saved a file with ${export.second} drivers. It holds phone numbers: keep it safe.")
                else failure(if (ar) "تعذر حفظ الملف في الموقع المختار." else "Could not save the file at the chosen location.")
        }
    }

    LaunchedEffect(query, filter, offset, reload) {
        // Typing waits a moment so every letter is not a request.
        if (query.isNotEmpty()) delay(400L)
        loading = true
        AdminRepository.driverList(query, filter, offset, PAGE).fold(
            onSuccess = { page = it; notice = null },
            onFailure = { notice = session.failureOf(it, if (ar) "تعذر تحميل السائقين. تحقق من الاتصال ثم أعد المحاولة." else "Could not load the drivers. Check the connection, then try again.") },
        )
        loading = false
    }
    // The live column ages on its own: refresh every minute while the table is open.
    LaunchedEffect(Unit) { while (true) { delay(60_000L); reload++ } }

    LazyColumn(Modifier.fillMaxSize().testTag("admin-drivers"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
        item(key = "head") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 10.dp)) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it.take(40); offset = 0 }, singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    label = { Text(if (ar) "بحث بالاسم أو رقم الجوال" else "Search by name or phone") },
                    modifier = Modifier.fillMaxWidth().testTag("admin-drivers-search"),
                )
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DriverFilter.entries.forEach { f ->
                        val count = page?.counts?.get(f)
                        SabbaqChip(
                            selected = filter == f,
                            onClick = { filter = f; offset = 0 },
                            label = { Text(AdminConsole.filterLabel(f) + (count?.let { " $it" } ?: ""), maxLines = 1) },
                            modifier = Modifier.testTag("admin-drivers-filter-${f.wire}"),
                        )
                    }
                }
                val message = notice ?: flash
                SabbaqAnimatedMessage(message?.text, message?.tone ?: SabbaqTone.Info)
                OutlinedButton(enabled = !exporting && saveFile != null, modifier = Modifier.testTag("admin-drivers-export"), onClick = {
                    scope.launch {
                        exporting = true
                        AdminRepository.exportDrivers().fold(
                            onSuccess = { csv -> pendingCsv = csv; saveFile?.launch("sabbaq_drivers.csv") },
                            onFailure = { notice = session.failureOf(it, if (ar) "تعذر تصدير السائقين." else "Could not export the drivers.") },
                        )
                        exporting = false
                    }
                }) { Text(if (exporting) (if (ar) "جارٍ التصدير…" else "Exporting…") else (if (ar) "تصدير كل السائقين (CSV)" else "Export every driver (CSV)")) }
                page?.let { p ->
                    Text(
                        if (ar) "${p.total} سائق" + (if (loading) " · جارٍ التحديث…" else "") else "${p.total} drivers" + (if (loading) " · updating…" else ""),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item(key = "columns") { TableHeader() }
        val items = page?.items.orEmpty()
        if (!loading && page != null && items.isEmpty()) item(key = "empty") {
            Text(if (ar) "لا يوجد سائق يطابق البحث أو التصفية." else "No driver matches the search or filter.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 16.dp))
        }
        items(items, key = { it.id }) { row ->
            DriverTableRow(row) { onOpen(row.id) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        item(key = "pager") {
            Box(Modifier.padding(top = 12.dp)) {
                AdminPager(offset, PAGE, page?.hasMore == true, loading) { direction -> offset = (offset + direction * PAGE).coerceAtLeast(0) }
            }
        }
    }
}

private const val PAGE = 50

@Composable
private fun TableHeader() {
    val ar = LocaleManager.isArabic()
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (ar) "السائق" else "Driver", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
            Text(if (ar) "الاشتراك" else "Plan", style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(86.dp))
            Text(if (ar) "آخر ظهور" else "Last seen", style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(72.dp))
        }
    }
}

@Composable
private fun DriverTableRow(row: AdminDriverRow, onClick: () -> Unit) {
    val ar = LocaleManager.isArabic()
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = if (ar) "فتح صفحة السائق" else "Open driver page", onClick = onClick)
            .heightIn(min = 60.dp).padding(horizontal = 12.dp, vertical = 8.dp).testTag("admin-driver-row-${row.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LiveDot(row.live)
        Column(Modifier.weight(1f)) {
            Text(row.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val second = buildList {
                add(row.phone.ifEmpty { if (ar) "بلا رقم" else "no phone" })
                if (row.status != "active") add(driverStatusLabel(row.status))
                AdminConsole.issueLabel(row.issue)?.takeIf { row.live == LiveState.ONLINE }?.let { add(it) }
            }.joinToString(" · ")
            Text(second, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.width(86.dp)) { PlanPill(row.plan) }
        Text(
            if (row.live == LiveState.MONITORING) (if (ar) "يراقب الآن" else "live") else AdminConsole.ago(row.lastSeen),
            style = MaterialTheme.typography.labelMedium,
            color = if (row.live == LiveState.MONITORING) Monitoring else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            modifier = Modifier.width(72.dp),
        )
    }
}

/** Everything about one driver, and every action on the account, on its own page. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdminDriverPage(session: AdminSession, driverId: String, open: (AdminRequest) -> Unit, onBack: () -> Unit, onDeleted: (AdminNotice) -> Unit) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var detail by remember { mutableStateOf<AdminDriverDetail?>(null) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    var resetting by remember { mutableStateOf(false) }
    var zoneLimit by remember { mutableStateOf(false) }
    var editCode by remember { mutableStateOf(false) }
    var resetCode by remember(driverId) { mutableStateOf<String?>(null) }

    LaunchedEffect(driverId, reload) {
        loading = true
        AdminRepository.driverDetail(driverId).fold(
            onSuccess = { detail = it },
            onFailure = { notice = session.failureOf(it, if (ar) "تعذر تحميل صفحة السائق." else "Could not load the driver page.") },
        )
        loading = false
    }

    // The result of an action shows where the administrator is looking (owner, 2026-11-04): a
    // message at the top of a long page went unseen and the action was repeated. It floats at the
    // bottom over the page; a success fades after a few seconds, a failure stays until tapped.
    LaunchedEffect(notice) {
        if (notice?.tone == SabbaqTone.Success) { delay(6_000); notice = null }
    }
    Box(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize().testTag("admin-driver-page"), contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "back") {
            Row(
                Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable(onClick = onBack).heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = null)
                Text(if (ar) "كل السائقين" else "All drivers", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
        val d = detail
        if (d == null) {
            item(key = "loading") {
                Text(if (loading) (if (ar) "جارٍ التحميل…" else "Loading…") else "", style = MaterialTheme.typography.bodyMedium)
            }
            return@LazyColumn
        }
        val r = d.row
        item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(r.name, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LiveDot(r.live, 12)
                    Text(AdminConsole.liveLabel(r.live), style = MaterialTheme.typography.titleSmall, color = liveColor(r.live))
                    PlanPill(r.plan)
                    if (r.status != "active") Text(driverStatusLabel(r.status), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error)
                }
            }
        }
        item(key = "live") {
            SabbaqCard(title = if (ar) "التطبيق الآن" else "The app now") {
                AdminFact(if (ar) "الحالة" else "State", AdminConsole.liveLabel(r.live))
                AdminConsole.issueLabel(r.issue)?.let { AdminFact(if (ar) "ما يمنعه" else "What stops it", it) }
                AdminFact(if (ar) "آخر ظهور" else "Last seen", formatDateTime(r.lastSeen) + " (" + AdminConsole.ago(r.lastSeen) + ")")
                AdminFact(if (ar) "آخر نبضة من التطبيق" else "Last app heartbeat", formatDateTime(d.heartbeatAt))
                AdminFact(if (ar) "آخر تحقق من الاشتراك" else "Last licence check", formatDateTime(d.licenceCheckAt))
                AdminFact(if (ar) "إصدار سبّاق" else "Sabbaq version",
                    listOfNotNull(r.versionName, r.versionCode?.let { "($it)" }).joinToString(" ").ifBlank { if (ar) "غير معروف" else "Unknown" }, ltr = true)
                d.androidApi?.let { api -> AdminFact(if (ar) "أندرويد" else "Android", app.sabbaq.admin.AdminInputs.androidRelease(api) ?: "API $api", ltr = true) }
                d.rideAppVersion?.let { AdminFact(if (ar) "إصدار تطبيق الرحلات" else "Ride app version", it, ltr = true) }
                AdminConsole.deviceLine(d.device)?.let { AdminFact(if (ar) "الجهاز" else "Device", it) }
                if (d.flags.isNotEmpty()) FlagsRow(d.flags)
            }
        }
        item(key = "region") {
            val rg = d.region
            val context = androidx.compose.ui.platform.LocalContext.current
            val cityName = remember(rg.city) { rg.city?.let { app.sabbaq.service.maps.MapPackStore.cityName(context, it) } }
            SabbaqCard(title = if (ar) "الدولة والمدينة والمناطق" else "Country, city and zones") {
                AdminFact(if (ar) "الدولة" else "Country", app.sabbaq.admin.DriverRegion.countryLine(rg))
                app.sabbaq.admin.DriverRegion.lines(rg, cityName).forEach { (label, value) -> AdminFact(label, value) }
                rg.regionAt?.let { AdminFact(if (ar) "آخر تقرير" else "Last report", formatDateTime(it) + " (" + AdminConsole.ago(it) + ")") }
                app.sabbaq.admin.DriverRegion.rideAppsLine(rg.rideApps)?.let { AdminFact(if (ar) "تطبيقات الرحلات" else "Ride apps", it) }
                app.sabbaq.admin.DriverRegion.hints(rg).forEach { app.sabbaq.ui.SabbaqMessage(it, tone = SabbaqTone.Info) }
            }
        }
        item(key = "plan") {
            SabbaqCard(title = if (ar) "الاشتراك" else "Subscription") {
                AdminFact(if (ar) "الحالة" else "State", AdminConsole.planLabel(r.plan))
                when (r.plan) {
                    PlanState.SUBSCRIBED -> AdminFact(if (ar) "ينتهي في" else "Ends on", formatDate(r.proUntil) + daysLeftText(r.proUntil))
                    PlanState.TRIAL -> AdminFact(if (ar) "التجربة تنتهي في" else "Trial ends on", formatDate(r.trialUntil) + daysLeftText(r.trialUntil))
                    PlanState.EXPIRED -> AdminFact(if (ar) "انتهى في" else "Ended on", formatDate(r.planUntil))
                    PlanState.NONE -> AdminFact(if (ar) "التفاصيل" else "Details", if (ar) "لم يبدأ تجربة ولم يشترك بعد" else "No trial or subscription yet")
                }
                if (d.codes.isEmpty()) {
                    Text(if (ar) "لم يستخدم أي كود تفعيل." else "No activation code used.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(if (ar) "أكواد التفعيل المستخدمة" else "Activation codes used", style = MaterialTheme.typography.labelLarge)
                    d.codes.forEach { c ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(c.code, style = MaterialTheme.typography.bodyMedium)
                                Text(listOfNotNull(c.days?.let { if (ar) "$it يوم" else "$it days" }, c.batch, formatDate(c.redeemedAt)).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { clipboard.setText(AnnotatedString(c.code)); notice = success(if (ar) "نُسخ الكود." else "Code copied.") }) {
                                Icon(Icons.Outlined.ContentCopy, contentDescription = if (ar) "نسخ الكود" else "Copy code")
                            }
                        }
                    }
                }
            }
        }
        if (d.conditions.isNotEmpty()) item(key = "conditions") { DriverConditions(d.conditions, ar) }
        item(key = "activity") {
            SabbaqCard(title = if (ar) "النشاط" else "Activity") {
                Text(if (ar) "آخر 24 ساعة" else "Last 24 hours", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Stat(if (ar) "طلبات رآها" else "Offers seen", d.dayOffers)
                    Stat(if (ar) "طابقت شروطه" else "Matched", d.dayMatched)
                    Stat(if (ar) "رُفضت" else "Rejected", d.dayRejected)
                    Stat(if (ar) "نقرات قبول" else "Accept taps", d.dayTaps)
                    Stat(if (ar) "قبول مؤكد" else "Confirmed", d.dayConfirmed)
                }
                Text(if (ar) "آخر 7 أيام" else "Last 7 days", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Stat(if (ar) "طلبات رآها" else "Offers seen", d.weekOffers)
                    Stat(if (ar) "طابقت شروطه" else "Matched", d.weekMatched)
                    Stat(if (ar) "رُفضت" else "Rejected", d.weekRejected)
                    Stat(if (ar) "نقرات قبول" else "Accept taps", d.weekTaps)
                    Stat(if (ar) "قبول مؤكد" else "Confirmed", d.weekConfirmed)
                }
                Text(if (ar) "أكثر أسباب الرفض: اليوم (آخر 24 ساعة)" else "Top rejection reasons: today (last 24 hours)", style = MaterialTheme.typography.labelLarge)
                if (d.rejectReasonsDay.isEmpty()) Text(if (ar) "لم يُرفض أي طلب خلال 24 ساعة." else "No offer was rejected in 24 hours.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                d.rejectReasonsDay.forEach { AdminFact(AdminConsole.reasonLabel(it.code), it.count.toString()) }
                Text(if (ar) "أكثر أسباب الرفض: آخر 7 أيام" else "Top rejection reasons: last 7 days", style = MaterialTheme.typography.labelLarge)
                if (d.rejectReasons.isEmpty()) Text(if (ar) "لم يُرفض أي طلب خلال 7 أيام." else "No offer was rejected in 7 days.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                d.rejectReasons.forEach { AdminFact(AdminConsole.reasonLabel(it.code), it.count.toString()) }
                RejectionVerdict(d.rejectInsight, ar)
            }
        }
        item(key = "complaints") { ComplaintAssistantCard(d, ar) }
        item(key = "account") {
            SabbaqCard(title = if (ar) "الحساب" else "Account") {
                // The same ID the driver copies from «حسابي» (0070 finds the account by it).
                app.sabbaq.ui.AccountId.of(r.id)?.let { AdminFact(if (ar) "المعرّف (ID)" else "ID", it, ltr = true) }
                AdminFact(if (ar) "الجوال" else "Phone", r.phone.ifEmpty { if (ar) "بلا رقم" else "None" }, ltr = r.phone.isNotEmpty())
                d.phoneAccount?.let { pa ->
                    // Registered without an SMS code (0060): the administration confirms it after speaking to the driver as Sabbaq.
                    AdminFact(if (ar) "تأكيد الرقم" else "Number check", if (pa.verifiedAt != null)
                        (if (ar) "مؤكد في ${formatDate(pa.verifiedAt)}" else "Confirmed on ${formatDate(pa.verifiedAt)}")
                        else (if (ar) "غير مؤكد: سجّل بلا رمز تحقق" else "Unverified: registered without a code"))
                    pa.resetUntil?.let { AdminFact(if (ar) "رمز كلمة مرور صالح حتى" else "Password code valid until", formatDateTime(it)) }
                    pa.lastLoginAt?.let { AdminFact(if (ar) "آخر دخول بالرقم" else "Last phone sign-in", formatDateTime(it)) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            scope.launch {
                                AdminRepository.verifyPhone(d.row.id, pa.verifiedAt == null).fold(
                                    onSuccess = { notice = success(if (pa.verifiedAt == null) (if (ar) "تم تأكيد الرقم." else "The number is confirmed.") else (if (ar) "أُلغي تأكيد الرقم." else "The confirmation was withdrawn.")); reload++ },
                                    onFailure = { notice = session.failureOf(it, if (ar) "تعذر تغيير تأكيد الرقم." else "Could not change the number check.") },
                                )
                            }
                        }) { Text(if (pa.verifiedAt == null) (if (ar) "تأكيد الرقم" else "Confirm the number") else (if (ar) "إلغاء التأكيد" else "Withdraw")) }
                        TextButton(onClick = {
                            scope.launch {
                                AdminRepository.passwordResetCode(d.row.id).fold(
                                    onSuccess = { code -> resetCode = code; reload++ },
                                    onFailure = { notice = session.failureOf(it, if (ar) "تعذر إنشاء رمز كلمة المرور." else "Could not make a password code.") },
                                )
                            }
                        }) { Text(if (ar) "رمز لكلمة مرور جديدة" else "Code for a new password") }
                    }
                    resetCode?.let { code ->
                        // The code goes to the account's own number only (WhatsApp or a plain call): never to whoever wrote from another number.
                        val message = if (ar) "رمز سبّاق لتعيين كلمة مرور جديدة: $code — اكتبه في صفحة الدخول بعد «نسيت كلمة المرور؟» خلال 30 دقيقة، ولا تعطه لأحد."
                            else "Sabbaq code to set a new password: $code. Enter it on the sign-in page after «Forgot the password?» within 30 minutes, and never share it."
                        val digits = pa.phone.filter(Char::isDigit)
                        val context = androidx.compose.ui.platform.LocalContext.current
                        app.sabbaq.ui.SabbaqMessage(if (ar) "الرمز: $code (30 دقيقة، 5 محاولات). أعطه لرقم الحساب ${pa.phone} نفسه فقط: برسالة واتساب إليه، أو بمكالمة إليه إن لم يكن عليه واتساب. لا تعطه لمن تواصل من رقم آخر."
                            else "Code: $code (30 minutes, five tries). Give it to the account's own number ${pa.phone} only: a WhatsApp message to it, or a call to it when it has no WhatsApp. Never to whoever contacted you from another number.", tone = SabbaqTone.Info)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = {
                                runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse("https://wa.me/$digits?text=" + android.net.Uri.encode(message)))) }
                            }) { Text(if (ar) "واتساب إلى الرقم" else "WhatsApp the number") }
                            TextButton(onClick = {
                                runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_DIAL, android.net.Uri.parse("tel:+$digits"))) }
                            }) { Text(if (ar) "اتصل بالرقم" else "Call the number") }
                        }
                    }
                }
                d.email?.let { AdminFact(if (ar) "البريد" else "Email", it, ltr = true) }
                AdminFact(if (ar) "حالة الحساب" else "Account status", driverStatusLabel(r.status))
                AdminFact(if (ar) "تاريخ التسجيل" else "Registered", formatDate(r.createdAt))
                AdminFact(if (ar) "الجهاز المرتبط" else "Linked device", d.deviceId ?: (if (ar) "غير مرتبط" else "Not linked"), ltr = d.deviceId != null)
                d.deviceBoundAt?.let { AdminFact(if (ar) "رُبط في" else "Linked on", formatDate(it)) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { AdminFact(if (ar) "رمز الدعوة" else "Invite code", d.referralCode ?: (if (ar) "لا يوجد" else "None"), ltr = d.referralCode != null) }
                    TextButton(onClick = { editCode = true }) { Text(if (ar) "تعديل" else "Edit") }
                }
                d.referredByName?.let { AdminFact(if (ar) "دعاه" else "Invited by", it) }
                AdminFact(if (ar) "دعوات" else "Invites", if (ar) "${d.invited} (كوفئ عن ${d.rewarded})" else "${d.invited} (${d.rewarded} rewarded)")
                AdminFact(if (ar) "حدّ المناطق" else "Zone limit", d.maxActiveZones?.let { if (it == 0) (if (ar) "بلا حد" else "No limit") else it.toString() }
                    ?: (if (ar) "الافتراضي" else "Default"))
                AdminFact(if (ar) "الدعم" else "Support", when (d.supportStatus) {
                    null -> if (ar) "لا محادثة" else "No conversation"
                    "open" -> (if (ar) "مفتوحة" else "Open") + " · ${d.supportMessages}" + (if (d.supportUnread > 0) (if (ar) " · ${d.supportUnread} غير مقروءة" else " · ${d.supportUnread} unread") else "")
                    else -> (if (ar) "مغلقة" else "Closed") + " · ${d.supportMessages}"
                })
                AdminFact(if (ar) "إشعارات (30 يومًا)" else "Notifications (30 days)", d.notifications30d.toString())
                d.note?.let { AdminFact(if (ar) "ملاحظة" else "Note", it) }
            }
        }
        item(key = "actions") {
            SabbaqCard(title = if (ar) "إجراءات" else "Actions") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(onClick = { open(AdminRequest.DiagnoseDriver(r.id, r.name)) }) { Text(if (ar) "تشخيص الشكوى" else "Diagnose complaint") }
                    OutlinedButton(onClick = { open(AdminRequest.MessageDriver(r.id)) }) { Text(if (ar) "مراسلة" else "Message") }
                    OutlinedButton(onClick = { open(AdminRequest.NotifyDriver(r.id, r.name)) }) { Text(if (ar) "إرسال إشعار" else "Send notification") }
                    OutlinedButton(onClick = { zoneLimit = true }) { Text(if (ar) "حدّ المناطق" else "Zone limit") }
                    OutlinedButton(onClick = { reload++ }) { Text(if (ar) "تحديث" else "Refresh") }
                }
                if (d.deviceId != null) {
                    SabbaqButton(if (ar) "فك ربط الجهاز" else "Unlink the device", onClick = { confirmReset = true }, style = SabbaqButtonStyle.Destructive,
                        busy = resetting, busyText = if (ar) "جارٍ فك الربط…" else "Unlinking…")
                }
            }
        }
        item(key = "access") {
            AdminDriverAccessCard(session, d.row.id, d.row.name, d.row.status, onChanged = { reload++ }, onDeleted = onDeleted)
        }
    }

    if (zoneLimit) detail?.let { d -> AdminDriverZoneLimitDialog(session, d.row.id, d.row.name) { zoneLimit = false; reload++ } }
    if (editCode) detail?.let { d ->
        AdminReferralCodeDialog(session, d.row.id, d.referralCode.orEmpty(), onDone = { message -> editCode = false; message?.let { notice = it }; reload++ },
            onDismiss = { editCode = false })
    }
    if (confirmReset) detail?.let { d ->
        AdminConfirm(
            title = if (ar) "فك ربط الجهاز" else "Unlink the device",
            text = if (ar) "هل أنت متأكد من فك ربط جهاز ${d.row.name}؟ سيُطلب منه الدخول من جديد، ويُربط حسابه بأول جهاز يدخل منه."
                else "Are you sure you want to unlink ${d.row.name}'s device? They will be asked to sign in again, and their account links to the first device they sign in from.",
            confirm = if (ar) "فك الربط" else "Unlink",
            onConfirm = {
                confirmReset = false
                scope.launch {
                    resetting = true
                    AdminRepository.resetDevice(d.row.id).fold(
                        onSuccess = { notice = success(if (ar) "تم فك ربط الجهاز." else "The device was unlinked."); reload++ },
                        onFailure = { notice = session.failureOf(it, if (ar) "تعذر فك ربط الجهاز." else "Could not unlink the device.") },
                    )
                    resetting = false
                }
            },
            onDismiss = { confirmReset = false },
        )
    }
    SabbaqAnimatedMessage(notice?.text, notice?.tone ?: SabbaqTone.Info,
        Modifier.align(Alignment.BottomCenter).padding(16.dp).clickable { notice = null }.testTag("admin-driver-notice"))
    }
}

private fun daysLeftText(until: java.time.Instant?): String {
    val left = AdminConsole.daysLeft(until) ?: return ""
    return if (LocaleManager.isArabic()) " (باقي $left يوم)" else " ($left days left)"
}

@Composable
private fun Stat(label: String, value: Long) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(value.toString(), style = MaterialTheme.typography.titleMedium)
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The heartbeat's switches in words: green when on, red when off. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlagsRow(flags: Map<String, Boolean>) {
    val ar = LocaleManager.isArabic()
    val names = mapOf(
        "a11y" to (if (ar) "إذن المتابعة" else "Accessibility"), "svc" to (if (ar) "الخدمة متصلة" else "Service"),
        "act" to (if (ar) "المتابعة" else "Monitoring"), "lic" to (if (ar) "الاشتراك" else "Licence"),
        "tgt" to (if (ar) "تطبيق الرحلات" else "Ride app"), "net" to (if (ar) "الإنترنت" else "Network"),
        "bat" to (if (ar) "البطارية بلا قيود" else "Battery free"), "ntf" to (if (ar) "الإشعارات" else "Notifications"),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        names.forEach { (key, label) ->
            val on = flags[key] ?: return@forEach
            val color = if (on) Monitoring else MaterialTheme.colorScheme.error
            Text(label, style = MaterialTheme.typography.labelSmall, color = color,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.12f)).padding(horizontal = 8.dp, vertical = 3.dp))
        }
    }
}

/**
 * «مساعد الشكاوى»: what is wrong with this driver now, and the answer to the complaint the administration picks,
 * with the words to tell the driver (ComplaintAssistant).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ComplaintAssistantCard(d: app.sabbaq.admin.AdminDriverDetail, ar: Boolean) {
    var picked by rememberSaveable(d.row.id) { mutableStateOf<String?>(null) }
    val now = remember(d) { java.time.Instant.now() }
    val problems = remember(d) { app.sabbaq.admin.ComplaintAssistant.scan(d, now) }
    SabbaqCard(title = if (ar) "مساعد الشكاوى" else "Complaint assistant", modifier = Modifier.testTag("admin-complaint-assistant"),
        subtitle = if (ar) "ما يواجهه السائق الآن، ثم اختر ما يشتكي منه لترى السبب وما تقوله له." else "What the driver faces now; pick the complaint to see the cause and what to tell them.") {
        if (problems.isEmpty()) Text(if (ar) "لا مشكلة ظاهرة في بيانات جواله الآن." else "No visible problem in their phone's data now.", style = MaterialTheme.typography.bodyMedium)
        else problems.forEach { FindingLine(it, ar) }
        HorizontalDivider()
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            app.sabbaq.admin.ComplaintAssistant.Complaint.entries.forEach { c ->
                SabbaqChip(selected = picked == c.name, onClick = { picked = if (picked == c.name) null else c.name },
                    label = { Text(app.sabbaq.admin.ComplaintAssistant.label(c)) })
            }
        }
        val complaint = app.sabbaq.admin.ComplaintAssistant.Complaint.entries.firstOrNull { it.name == picked }
        if (complaint != null) {
            val answer = remember(d, complaint) { app.sabbaq.admin.ComplaintAssistant.answer(complaint, d, now) }
            Text(answer.summary, style = MaterialTheme.typography.titleSmall)
            answer.findings.forEach { FindingLine(it, ar) }
        }
    }
}

@Composable
private fun FindingLine(f: app.sabbaq.admin.ComplaintAssistant.Finding, ar: Boolean) {
    val color = when (f.level) {
        app.sabbaq.admin.ComplaintAssistant.Level.PROBLEM -> MaterialTheme.colorScheme.error
        app.sabbaq.admin.ComplaintAssistant.Level.NOTE -> MaterialTheme.colorScheme.onSurface
        app.sabbaq.admin.ComplaintAssistant.Level.OK -> Monitoring
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("• " + f.text, style = MaterialTheme.typography.bodySmall, color = color)
        f.tell?.let { Text((if (ar) "قل له: " else "Tell them: ") + it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/**
 * The 7-day rejection analysis in sentences (RejectionExplain): what the offers were against the driver's limits,
 * what that means, and what to do.
 */
@Composable
private fun RejectionVerdict(insight: List<app.sabbaq.admin.AdminReason>, ar: Boolean) {
    val text = app.sabbaq.admin.RejectionExplain.of(insight)
    Text(text.title, style = MaterialTheme.typography.labelLarge)
    text.lines.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
    Text(text.advice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The driver's conditions as the phone reports them (no values), and the switches that reject on a missing value. */
@Composable
private fun DriverConditions(c: Map<String, String>, ar: Boolean) {
    fun on(k: String) = c[k] == "1"
    val names = linkedMapOf(
        "pr" to (if (ar) "شرط السعر" else "Fare condition"), "tm" to (if (ar) "شرط وقت الوصول" else "Pickup-time condition"),
        "inc" to (if (ar) "وجهات أريدها (كلمات)" else "Wanted destinations (words)"), "exc" to (if (ar) "وجهات أتجنبها (كلمات)" else "Avoided destinations (words)"),
        "zi" to (if (ar) "مناطق أذهب إليها" else "Zones I go to"), "ze" to (if (ar) "مناطق أتجنبها" else "Zones I avoid"),
        "sd" to (if (ar) "الوجهة الذكية" else "Smart destination"), "pay" to (if (ar) "شرط طريقة الدفع" else "Payment condition"),
    )
    val unknown = linkedMapOf(
        "iu" to (if (ar) "يرفض إذا لم تُعرف الوجهة (وجهات أريدها)" else "Rejects when the destination is unknown (wanted)"),
        "eu" to (if (ar) "يرفض إذا لم تُعرف الوجهة (وجهات أتجنبها)" else "Rejects when the destination is unknown (avoided)"),
        "zu" to (if (ar) "يرفض إذا لم تُعرف الوجهة (مناطق أذهب إليها)" else "Rejects when the destination is unknown (zones I go to)"),
        "zxu" to (if (ar) "يرفض إذا لم تُعرف الوجهة قرب منطقة يتجنبها" else "Rejects when the destination is unknown near a zone they avoid"),
    )
    SabbaqCard(title = if (ar) "شروط السائق" else "Driver's conditions") {
        val active = names.filterKeys(::on).values
        Text(if (active.isEmpty()) (if (ar) "لا شرط مفعّل: يقبل كل طلب." else "No condition on: accepts every offer.")
             else active.joinToString(if (ar) "، " else ", "), style = MaterialTheme.typography.bodyMedium)
        Text((if (ar) "الربط بين الشروط: " else "Conditions combine with: ") + if (on("or")) (if (ar) "أيّها (أو)" else "any (OR)") else (if (ar) "كلها (و)" else "all (AND)"),
            style = MaterialTheme.typography.bodySmall)
        if (!on("nd")) Text(if (ar) "لا يقبل الطلبات بلا وجهة." else "Does not take offers without a destination.", style = MaterialTheme.typography.bodySmall)
        unknown.filterKeys(::on).values.forEach {
            // Jeeny often hides the destination: these switches can refuse most offers.
            Text("⚠ $it — " + (if (ar) "جيني تُخفي الوجهة كثيرًا، فقد يُرفض أغلب الطلبات." else "Jeeny often hides the destination, so most offers may be refused."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (on("gzo")) Text(if (ar) "المناطق الجاهزة مطفأة عنده (الافتراضي)؛ لا تُرفض طلباته بسببها." else "The ready-made zones are off for them (the default); they reject nothing.", style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * Full control of one driver's access from the app's administration (owner, 2026-11-03): extend
 * the subscription, end it now, suspend the account or reactivate it. Each change is audited on
 * the server and reaches the driver's phone at once (push, then a licence check). Deleting the
 * account permanently (owner, 2026-11-06) needs a typed word after reading what it takes with it.
 */
@androidx.compose.runtime.Composable
private fun AdminDriverAccessCard(
    session: AdminSession, driverId: String, name: String, status: String,
    onChanged: () -> Unit, onDeleted: (AdminNotice) -> Unit,
) {
    val ar = LocaleManager.isArabic()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var deletion by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<app.sabbaq.admin.AdminDeletionCheck?>(null) }
    var days by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("30") }
    var note by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
    var busy by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var confirm by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    // Which action runs now, and the outcome of the last one, shown inside this card right under
    // its buttons so the administrator sees it was done and does not press again.
    var running by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var result by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<AdminNotice?>(null) }
    val working = if (ar) "جارٍ التنفيذ…" else "Working…"
    fun onFailed(n: AdminNotice) { result = n }
    fun run(what: String, done: String, failed: String, call: suspend () -> Result<Unit>) = scope.launch {
        busy = true; running = what; result = null
        call().fold({ result = success("✓ $done"); onChanged() }, { result = session.failureOf(it, failed) })
        busy = false; running = null
    }
    SabbaqCard(title = if (ar) "التحكم في الاشتراك" else "Access control", modifier = Modifier.testTag("admin-access")) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("7", "30", "90", "365").forEach { v ->
                SabbaqChip(selected = days == v, onClick = { days = v }, label = { Text(v) })
            }
        }
        AdminField(if (ar) "أيام التمديد (1–3650)" else "Days to add (1–3650)", days, { days = it.filter(Char::isDigit).take(4) }, enabled = !busy)
        SabbaqButton(if (running == "extend") working else if (ar) "تمديد الاشتراك" else "Extend the subscription", enabled = !busy, modifier = Modifier.testTag("admin-extend"), onClick = {
            val n = days.toIntOrNull()
            if (n == null || n !in 1..3650) { onFailed(AdminNotice(if (ar) "أيام التمديد بين 1 و3650." else "Days must be 1–3650.", app.sabbaq.ui.SabbaqTone.Error)); return@SabbaqButton }
            run("extend", if (ar) "مُدّد اشتراك $name $n يومًا." else "$name's subscription was extended by $n days.",
                if (ar) "تعذر التمديد." else "Could not extend.") { AdminRepository.grantDays(driverId, n) }
        })
        AdminField(if (ar) "سبب للسائق عند الإنهاء أو الإيقاف (اختياري)" else "Reason for the driver when ending or suspending (optional)",
            note, { note = it.take(200) }, enabled = !busy)
        SabbaqButton(if (running == "end") working else if (ar) "إنهاء الاشتراك الآن" else "End the subscription now", style = SabbaqButtonStyle.Destructive, enabled = !busy,
            onClick = { confirm = "end" })
        if (status == "banned") SabbaqButton(if (running == "active") working else if (ar) "إعادة تفعيل الحساب" else "Reactivate the account", enabled = !busy, style = SabbaqButtonStyle.Secondary,
            onClick = { run("active", if (ar) "أُعيد تفعيل حساب $name." else "$name's account was reactivated.", if (ar) "تعذرت إعادة التفعيل." else "Could not reactivate.") {
                AdminRepository.setStatus(driverId, "active", note) } })
        else SabbaqButton(if (running == "ban") working else if (ar) "إيقاف الحساب" else "Suspend the account", style = SabbaqButtonStyle.Destructive, enabled = !busy,
            onClick = { confirm = "ban" })
        // Blocks the person behind the account, not only this one account: a competitor who opens a
        // new Google account on the same phone is refused too. Reversible with «رفع الحظر».
        SabbaqButton(if (running == "block") working else if (ar) "حظر الشخص والجهاز" else "Block the person and device", style = SabbaqButtonStyle.Destructive, enabled = !busy,
            modifier = Modifier.testTag("admin-block"), onClick = { confirm = "block" })
        SabbaqButton(if (running == "unblock") working else if (ar) "رفع الحظر" else "Lift the block", style = SabbaqButtonStyle.Secondary, enabled = !busy,
            onClick = { run("unblock", if (ar) "رُفع الحظر عن $name." else "The block on $name was lifted.", if (ar) "تعذر رفع الحظر." else "Could not lift the block.") {
                AdminRepository.unblockAccount(driverId) } })
        SabbaqButton(if (running == "delete") working else if (ar) "حذف الحساب نهائيًا" else "Delete the account permanently", style = SabbaqButtonStyle.Destructive, enabled = !busy,
            modifier = Modifier.testTag("admin-delete-account"), onClick = {
                scope.launch {
                    busy = true; running = "delete"; result = null
                    AdminRepository.accountDeletionCheck(driverId).fold(
                        onSuccess = { c -> c.refusal?.let { result = failure(app.sabbaq.admin.AdminControl.deletionRefusal(it)) } ?: run { deletion = c } },
                        onFailure = { result = session.failureOf(it, if (ar) "تعذر فحص الحساب قبل حذفه." else "Could not check the account before deleting it.") },
                    )
                    busy = false; running = null
                }
            })
        SabbaqAnimatedMessage(result?.text, result?.tone ?: app.sabbaq.ui.SabbaqTone.Info, Modifier.testTag("admin-access-result"))
    }
    confirm?.let { what ->
        AdminConfirm(
            title = if (what == "end") (if (ar) "إنهاء الاشتراك" else "End the subscription") else if (what == "block") (if (ar) "حظر الشخص والجهاز" else "Block the person and device") else (if (ar) "إيقاف الحساب" else "Suspend the account"),
            text = if (what == "end") (if (ar) "سينتهي اشتراك $name وتجربته الآن، ويتوقف القبول على جواله فورًا." else "$name's trial and subscription end now; accepting stops on their phone at once.")
                else if (what == "block") (if (ar) "يُحظر $name وجهازه وهويته نهائيًا. أي حساب يفتحه بنفس الجوال أو بريده أو رقمه يُرفض. استخدمه للمنافسين فقط. يمكن رفعه لاحقًا." else "$name, their device and identity are blocked. Any account they open on the same phone, email or number is refused. For competitors only; it can be lifted later.")
                else (if (ar) "لن يعمل سبّاق على حساب $name حتى تعيد تفعيله." else "Sabbaq will not run on $name's account until you reactivate it."),
            confirm = if (what == "end") (if (ar) "إنهاء" else "End") else if (what == "block") (if (ar) "حظر" else "Block") else (if (ar) "إيقاف" else "Suspend"),
            onConfirm = {
                confirm = null
                if (what == "end") run("end", if (ar) "أُنهي اشتراك $name." else "$name's subscription was ended.", if (ar) "تعذر الإنهاء." else "Could not end it.") {
                    AdminRepository.endAccess(driverId, note) }
                else if (what == "block") run("block", if (ar) "حُظر $name وجهازه." else "$name and their device were blocked.", if (ar) "تعذر الحظر." else "Could not block.") {
                    AdminRepository.blockAccount(driverId, note) }
                else run("ban", if (ar) "أُوقف حساب $name." else "$name's account was suspended.", if (ar) "تعذر الإيقاف." else "Could not suspend.") {
                    AdminRepository.setStatus(driverId, "banned", note) }
            },
            onDismiss = { confirm = null },
        )
    }
    deletion?.let { check ->
        AdminDeleteAccountDialog(session, driverId, name, check, onDeleted = { deletion = null; onDeleted(it) }, onDismiss = { deletion = null })
    }
}

/**
 * The last step of a permanent deletion: what goes with the account, then a typed word. The dialog
 * stays open while it runs and says why it failed, so the administrator can try again.
 */
@Composable
private fun AdminDeleteAccountDialog(
    session: AdminSession, driverId: String, name: String, check: app.sabbaq.admin.AdminDeletionCheck,
    onDeleted: (AdminNotice) -> Unit, onDismiss: () -> Unit,
) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var word by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val gone = success(if (ar) "✓ حُذف حساب $name نهائيًا." else "✓ $name's account was deleted permanently.")
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (ar) "حذف حساب $name نهائيًا" else "Delete $name's account permanently") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (ar) "لا يمكن التراجع. يُحذف ملف السائق وسجلاته ومحادثة الدعم وصور الإيصالات، ويخرج من جواله."
                    else "This cannot be undone. The driver's profile, records, support conversation and receipt photos are deleted, and their phone is signed out.")
                if (check.activeSubscription) Text(if (ar) "⚠ لديه اشتراك مدفوع ساري ينتهي بالحذف." else "⚠ They have an active paid subscription, which ends with the deletion.", color = MaterialTheme.colorScheme.error)
                if (check.approvedTransfers > 0) Text(if (ar) "⚠ ${check.approvedTransfers} تحويل مقبول: يُحذف وينقص من تقرير الإيرادات." else "⚠ ${check.approvedTransfers} approved transfer(s) are deleted and leave the revenue report.", color = MaterialTheme.colorScheme.error)
                if (check.pendingTransfers > 0) Text(if (ar) "⚠ ${check.pendingTransfers} تحويل بانتظار المراجعة يُحذف." else "⚠ ${check.pendingTransfers} transfer(s) waiting for review are deleted.", color = MaterialTheme.colorScheme.error)
                if (check.supportMessages > 0) Text(if (ar) "${check.supportMessages} رسالة دعم تُحذف." else "${check.supportMessages} support message(s) are deleted.")
                if (check.referrals > 0) Text(if (ar) "${check.referrals} سائق دعاهم يبقون بلا صاحب دعوة." else "${check.referrals} driver(s) they invited stay, without their inviter.")
                Text(if (ar) "يستطيع التسجيل من جديد بحساب جديد، بلا تجربة مجانية إن كان استهلكها. لمنعه من العمل استخدم «إيقاف الحساب» بدل الحذف."
                    else "They can register again with a new account, without a free trial if they used one. To keep them from working, suspend the account instead.",
                    style = MaterialTheme.typography.bodySmall)
                AdminField(if (ar) "اكتب «حذف» للتأكيد" else "Type DELETE to confirm", word, { word = it; error = null }, error = error, enabled = !busy, maxLength = 10,
                    modifier = Modifier.testTag("admin-delete-word"))
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && app.sabbaq.admin.AdminControl.deletionWordOk(word), modifier = Modifier.testTag("admin-delete-confirm"), onClick = {
                scope.launch {
                    busy = true
                    AdminRepository.deleteAccount(driverId).fold(
                        // «not_found» is a deletion whose answer was lost on an earlier try.
                        onSuccess = { refusal ->
                            if (refusal == null || refusal == "not_found") onDeleted(gone)
                            else { error = app.sabbaq.admin.AdminControl.deletionRefusal(refusal) }
                        },
                        onFailure = { error = session.failureOf(it, if (ar) "تعذر الحذف. تحقق من الاتصال ثم أعد المحاولة." else "Could not delete. Check the connection, then try again.").text },
                    )
                    busy = false
                }
            }) { Text(if (busy) (if (ar) "جارٍ الحذف…" else "Deleting…") else (if (ar) "حذف نهائي" else "Delete permanently"), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(if (ar) "إلغاء" else "Cancel") } },
    )
}

/** Sets one driver's invite code (for example a marketer's own code); the server refuses a taken code. */
@androidx.compose.runtime.Composable
private fun AdminReferralCodeDialog(session: AdminSession, driverId: String, current: String, onDone: (AdminNotice?) -> Unit, onDismiss: () -> Unit) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf(current) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (ar) "رمز الدعوة" else "Invite code") },
        text = {
            AdminField(if (ar) "الرمز (4–20 حرفًا إنجليزيًا أو رقمًا)" else "Code (4-20 letters or digits)", code,
                { code = it.uppercase().filter { c -> c.isLetterOrDigit() || c == '-' }.take(20); error = null }, error = error, ltr = true, enabled = !busy)
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                val clean = code.trim().uppercase()
                if (!AdminRepository.REFERRAL_CODE.matches(clean)) { error = if (ar) "من 4 إلى 20 حرفًا إنجليزيًا أو رقمًا." else "4 to 20 letters, digits or '-'."; return@TextButton }
                scope.launch {
                    busy = true
                    AdminRepository.setReferralCode(driverId, clean).fold(
                        onSuccess = { onDone(success(if (ar) "صار رمز الدعوة $it." else "The invite code is now $it.")) },
                        onFailure = { error = session.failureOf(it, if (ar) "تعذر الحفظ: قد يكون الرمز مستخدمًا لسائق آخر." else "Could not save: the code may belong to another driver.").text },
                    )
                    busy = false
                }
            }) { Text(if (ar) "حفظ" else "Save") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(if (ar) "إلغاء" else "Cancel") } },
    )
}
