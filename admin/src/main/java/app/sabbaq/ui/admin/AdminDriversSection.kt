package app.sabbaq.ui.admin

import androidx.compose.ui.res.stringResource
import app.sabbaq.admin.R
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
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Close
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
import androidx.lifecycle.repeatOnLifecycle
import app.sabbaq.admin.AdminConsole
import app.sabbaq.admin.AdminDriverDetail
import app.sabbaq.admin.AdminDriverList
import app.sabbaq.admin.AdminDriverRow
import app.sabbaq.admin.AdminRepository
import app.sabbaq.admin.DriverFilter
import app.sabbaq.admin.LiveState
import app.sabbaq.admin.PlanState
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import app.sabbaq.ui.SabbaqTone
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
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
    // Said on the list the page returns to: the page of a deleted account no longer exists.
    var flash by remember { mutableStateOf<AdminNotice?>(null) }
    // The table's search, filter and page live here, above the table: opening a driver takes the table out of the
    // screen, and its own state went with it, so «back» showed the first page of every driver again.
    val table = rememberSaveable(saver = DriversTableState.Saver) { DriversTableState() }
    // «رحلة السائق» (0118, merged with the stuck drivers), opened from here on every running trial and plan, or from the
    // statistics on the new drivers; a driver's page opens over it and «back» returns to it.
    var showJourney by rememberSaveable { mutableStateOf(false) }
    var journeyScope by rememberSaveable { mutableStateOf(app.sabbaq.admin.DriverJourneys.ACTIVE) }
    LaunchedEffect(AdminRequestTick.n) {
        when (val r = consume()) {
            is AdminRequest.OpenDriver -> openDriver = r.driverId
            // Applied once here: the table's own effect ran again each time it came back from a driver's page.
            is AdminRequest.OpenDrivers -> { table.filter = r.filter; table.query = r.query; table.offset = 0; openDriver = null; showJourney = false }
            is AdminRequest.OpenJourney -> { openDriver = null; journeyScope = r.scope; showJourney = true }
            else -> Unit
        }
    }
    BackHandler(enabled = openDriver != null) { openDriver = null }
    BackHandler(enabled = openDriver == null && showJourney) { showJourney = false }
    val id = openDriver
    if (id != null) {
        // Keyed by the driver: every state of the page (a confirmation, a code, a deletion check) is the shown driver's,
        // never the one opened before it (audit A6-15).
        androidx.compose.runtime.key(id) { AdminDriverPage(session, id, open, onDeleted = { flash = it; openDriver = null }) }
    } else if (showJourney) {
        AdminJourneyPage(session, journeyScope, onOpen = { openDriver = it })
    } else {
        Column(Modifier.fillMaxSize()) {
            // The journeys are the support's and the full role's (audit 19 C-02: payments opened a page the server refuses).
            if (AdminRoles.can(session.role, AdminRoles.Ability.JOURNEY)) TextButton(onClick = { journeyScope = app.sabbaq.admin.DriverJourneys.ACTIVE; showJourney = true }, modifier = Modifier.padding(horizontal = 12.dp).testTag("admin-stuck-open")) {
                Text(stringResource(R.string.ad_stuck_open))
            }
            DriversTable(session, table, flash, onOpen = { flash = null; openDriver = it })
        }
    }
}

/** Whether a driver's page shows its failure and «try again» instead of the page (nothing loaded, not loading, failed). */
internal object DriverPageLoad {
    fun failed(loaded: Boolean, loading: Boolean, failed: Boolean): Boolean = !loaded && !loading && failed
}

/** What the drivers table shows: kept by [AdminDriversSection] while a driver's page is open. */
internal class DriversTableState(offset: Int = 0, filter: DriverFilter = DriverFilter.ALL, query: String = "") {
    var offset by mutableIntStateOf(offset)
    var filter by mutableStateOf(filter)
    var query by mutableStateOf(query)

    companion object {
        val Saver: androidx.compose.runtime.saveable.Saver<DriversTableState, Any> = androidx.compose.runtime.saveable.listSaver(
            save = { listOf(it.offset, it.filter.name, it.query) },
            restore = { DriversTableState(it[0] as Int, DriverFilter.entries.firstOrNull { f -> f.name == it[1] } ?: DriverFilter.ALL, it[2] as String) },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DriversTable(session: AdminSession, state: DriversTableState, flash: AdminNotice?, onOpen: (String) -> Unit) {
    val ar = LocaleManager.isArabic()
    var offset by state::offset
    var filter by state::filter
    var query by state::query
    var page by remember { mutableStateOf<AdminDriverList?>(null) }
    var loading by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var renewing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    // Read page by page into a cache file, then saved or shared (audit 20 U-03); a file at the server's limit says so.
    val export = rememberAdminExport(session)
    val exporting = export.progress != null

    // The minute's refresh moves «quiet» only (audit 19 N-02: it waited like typing and flashed the spinner over the list).
    var quietTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(quietTick) {
        if (quietTick == 0) return@LaunchedEffect
        AdminRepository.driverList(query, filter, offset, PAGE).onSuccess { page = it }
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
    // The live column ages on its own: refresh every minute while the table is on screen.
    // Not under the idle lock, nor in the background (audit A6-03; audit 05 M-04: it ran in the background).
    val tableLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(session.locked, tableLifecycle) {
        if (session.locked != null) return@LaunchedEffect
        tableLifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) { delay(60_000L); if (session.lockIfIdle()) break; quietTick++ }
        }
    }

    LazyColumn(Modifier.fillMaxSize().testTag("admin-drivers"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
        item(key = "head") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 10.dp)) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it.take(40); offset = 0 }, singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    // Cleared in one tap (audit 19 §7.2).
                    trailingIcon = { if (query.isNotEmpty()) androidx.compose.material3.IconButton(onClick = { query = ""; offset = 0 }) {
                        Icon(androidx.compose.material.icons.Icons.Outlined.Close, contentDescription = stringResource(app.sabbaq.R.string.ss_cancel)) } },
                    label = { Text(stringResource(R.string.ad_search_by_name_or_phone)) },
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
                AdminNoticeLine(message)
                if (AdminRoles.can(session.role, AdminRoles.Ability.EXPORT_DRIVERS)) OutlinedButton(enabled = !exporting, modifier = Modifier.testTag("admin-drivers-export"), onClick = {
                    val q = query; val f = filter
                    export.start(if (q.isBlank() && f == DriverFilter.ALL) "sabbaq_drivers.csv" else "sabbaq_drivers_${f.wire}.csv") { out, progress ->
                        AdminRepository.exportDrivers(out, q, f, progress).also { r ->
                            if ((r.getOrNull() ?: 0) >= AdminRepository.EXPORT_DRIVERS_CAP) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                AdminToast.show(info(context.getString(R.string.ad_export_capped, AdminRepository.EXPORT_DRIVERS_CAP)))
                            }
                        }
                    }
                }) {
                    // The table's search or filter narrows the file to what is shown (audit 19 §8.9).
                    Text(when {
                        exporting -> stringResource(R.string.ad_exporting)
                        query.isBlank() && filter == DriverFilter.ALL -> stringResource(R.string.ad_export_every_driver_csv)
                        else -> stringResource(R.string.ad_export_shown_drivers_csv)
                    })
                }
                if (AdminRoles.can(session.role, AdminRoles.Ability.RENEW_EXPIRED)) OutlinedButton(onClick = { renewing = true }, modifier = Modifier.testTag("admin-renew-expired")) {
                    Text(stringResource(R.string.ad_renew_expired))
                }
                if (renewing) RenewExpiredDialog(session, onRenewed = { done -> notice = done; reload++ }, onDismiss = { renewing = false })
                page?.let { p ->
                    Text(
                        stringResource(R.string.ad_drivers_total, p.total) +
                            (if (loading) stringResource(R.string.ad_drivers_updating) else ""),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item(key = "columns") { TableHeader() }
        val items = page?.items.orEmpty()
        if (!loading && page != null && items.isEmpty()) item(key = "empty") {
            Text(stringResource(R.string.ad_no_driver_matches_the_search),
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
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.ad_driver), style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.ad_plan), style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(86.dp))
            Text(stringResource(R.string.ad_last_seen), style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(72.dp))
        }
    }
}

@Composable
private fun DriverTableRow(row: AdminDriverRow, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.ad_open_driver_page), onClick = onClick)
            .heightIn(min = 60.dp).padding(horizontal = 12.dp, vertical = 8.dp).testTag("admin-driver-row-${row.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LiveDot(row.live)
        Column(Modifier.weight(1f)) {
            Text(row.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val second = buildList {
                add(row.phone.ifEmpty { stringResource(R.string.ad_no_phone) })
                if (row.status != "active") add(driverStatusLabel(row.status))
                AdminConsole.issueLabel(row.issue)?.takeIf { row.live == LiveState.ONLINE }?.let { add(it) }
            }.joinToString(" · ")
            Text(second, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.width(86.dp)) { PlanPill(row.plan) }
        Text(
            if (row.live == LiveState.MONITORING) (stringResource(R.string.ad_live_2)) else AdminConsole.ago(row.lastSeen),
            style = MaterialTheme.typography.labelMedium,
            color = if (row.live == LiveState.MONITORING) Monitoring else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            modifier = Modifier.width(72.dp),
        )
    }
}

/** The driver page's reads started with its detail, for its cards to take. */
internal class DriverPrefetch(
    val journey: kotlinx.coroutines.Deferred<Result<app.sabbaq.admin.DriverJourney?>>?,
    val notes: kotlinx.coroutines.Deferred<Result<List<AdminRepository.DriverNote>>>,
)

/** [prefetched] the first time a card reads it, else null (the card then reads by itself). */
internal fun <T> takePrefetch(prefetched: kotlinx.coroutines.Deferred<T>?, taken: MutableSet<Any>): kotlinx.coroutines.Deferred<T>? =
    prefetched?.takeIf { taken.add(it) }

/** Everything about one driver, and every action on the account, on its own page. */
@OptIn(ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun AdminDriverPage(session: AdminSession, driverId: String, open: (AdminRequest) -> Unit, onDeleted: (AdminNotice) -> Unit) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var detail by remember { mutableStateOf<AdminDriverDetail?>(null) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    // The page's part shown (audit 19 §7.2أ); «all» by default, so nothing is out of sight until the administrator picks.
    var tab by rememberSaveable(driverId) { mutableStateOf(DriverPageTab.ALL) }
    var confirmReset by remember { mutableStateOf(false) }
    var resetting by remember { mutableStateOf(false) }
    var zoneLimit by remember { mutableStateOf(false) }
    var editCode by remember { mutableStateOf(false) }
    var resetCode by remember(driverId) { mutableStateOf<String?>(null) }
    // «verify», «unverify» or «reset»: the number action waiting for its yes (review admin #15).
    var phoneAsk by remember(driverId) { mutableStateOf<String?>(null) }
    // One account action at a time: a second tap made a second reset code, which voids the first one already given to
    // the driver (audit A6-05).
    var accountActing by remember { mutableStateOf(false) }
    fun verifyPhone(on: Boolean) {
        if (accountActing) return
        accountActing = true
        scope.launch {
            try {
                AdminRepository.verifyPhone(driverId, on).fold(
                    onSuccess = { notice = success(if (on) (if (ar) "تم تأكيد الرقم." else "The number is confirmed.") else (if (ar) "أُلغي تأكيد الرقم." else "The confirmation was withdrawn.")); reload++ },
                    onFailure = { notice = session.failureOf(it, if (ar) "تعذر تغيير تأكيد الرقم." else "Could not change the number check.") },
                )
            } finally { accountActing = false }
        }
    }
    fun makeResetCode() {
        if (accountActing) return
        accountActing = true
        scope.launch {
            try {
                AdminRepository.passwordResetCode(driverId).fold(
                    onSuccess = { code -> resetCode = code; reload++ },
                    onFailure = { notice = session.failureOf(it, if (ar) "تعذر إنشاء رمز كلمة المرور." else "Could not make a password code.") },
                )
            } finally { accountActing = false }
        }
    }

    // The page's three reads go out together (Gemini 279 #193): the journey and the notes cards are composed only once
    // the detail came, so their reads waited for it and the cards filled in one after another. Each card takes its
    // read from here, and reads again by itself only for its own retry or a later change.
    var prefetch by remember(driverId) { mutableStateOf<DriverPrefetch?>(null) }
    LaunchedEffect(driverId, reload) {
        loading = true
        prefetch = DriverPrefetch(
            journey = if (AdminRoles.can(session.role, AdminRoles.Ability.JOURNEY)) scope.async { AdminRepository.driverJourney(driverId) } else null,
            notes = scope.async { AdminRepository.driverNotes(driverId) })
        AdminRepository.driverDetail(driverId).fold(
            onSuccess = { detail = it },
            onFailure = { notice = session.failureOf(it, if (ar) "تعذر تحميل صفحة السائق." else "Could not load the driver page.") },
        )
        loading = false
    }

    // The result of an action floats at the top of the panel (AdminToast), which times a success out itself; this page
    // kept a second, longer timer of its own (audit 05 N-08).
    Box(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize().testTag("admin-driver-page"), contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val d = detail
        if (d == null) {
            item(key = "loading") {
                // A first load that failed left a blank page: say so and offer to try again.
                if (loading || !DriverPageLoad.failed(loaded = false, loading = loading, failed = notice?.tone == SabbaqTone.Error)) {
                    Text(if (loading) (stringResource(app.sabbaq.R.string.ref_loading)) else "", style = MaterialTheme.typography.bodyMedium)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.ad_driver_page_failed), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                        SabbaqButton(stringResource(app.sabbaq.R.string.ref_retry), onClick = { notice = null; reload++ }, modifier = Modifier.testTag("admin-driver-retry"))
                    }
                }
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
        stickyHeader(key = "tabs") {
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DriverPageTab.entries.forEach { t ->
                    SabbaqChip(selected = tab == t, onClick = { tab = t }, label = { Text(stringResource(t.label), maxLines = 1) },
                        modifier = Modifier.testTag("admin-driver-tab-${t.name.lowercase()}"))
                }
            }
        }
        if (AdminRoles.can(session.role, AdminRoles.Ability.JOURNEY)) if (tab.shows(DriverPageTab.JOURNEY)) item(key = "journey") { DriverJourneyCard(session, driverId, r.name, r.phone, reload, prefetch?.journey) }
        if (tab.shows(DriverPageTab.JOURNEY)) item(key = "notes") { DriverNotesCard(session, driverId, reload, prefetch?.notes) }
        if (tab.shows(DriverPageTab.JOURNEY) && AdminRoles.can(session.role, AdminRoles.Ability.DEVICE_INTEGRITY)) item(key = "integrity") { DeviceIntegrityCard(session, driverId, reload) }
        if (tab.shows(DriverPageTab.JOURNEY)) item(key = "timeline") { DriverTimelineCard(session, driverId) }
        if (tab.shows(DriverPageTab.OVERVIEW)) item(key = "live") {
            SabbaqCard(title = stringResource(R.string.ad_the_app_now)) {
                AdminFact(stringResource(R.string.ad_state), AdminConsole.liveLabel(r.live))
                AdminConsole.issueLabel(r.issue)?.let { AdminFact(stringResource(R.string.ad_what_stops_it), it) }
                AdminFact(stringResource(R.string.ad_last_seen), formatDateTime(r.lastSeen) + " (" + AdminConsole.ago(r.lastSeen) + ")")
                AdminFact(stringResource(R.string.ad_last_app_heartbeat), formatDateTime(d.heartbeatAt))
                AdminFact(stringResource(R.string.ad_last_licence_check), formatDateTime(d.licenceCheckAt))
                AdminFact(stringResource(R.string.ad_sabbaq_version),
                    listOfNotNull(r.versionName, r.versionCode?.let { "($it)" }).joinToString(" ").ifBlank { stringResource(R.string.ad_unknown) }, ltr = true)
                d.androidApi?.let { api -> AdminFact(stringResource(R.string.ad_android), app.sabbaq.admin.AdminInputs.androidRelease(api) ?: "API $api", ltr = true) }
                d.rideAppVersion?.let { AdminFact(stringResource(R.string.ad_ride_app_version), it, ltr = true) }
                AdminConsole.deviceLine(d.device)?.let { AdminFact(stringResource(R.string.ad_device), it) }
                if (d.flags.isNotEmpty()) FlagsRow(d.flags)
            }
        }
        if (tab.shows(DriverPageTab.OVERVIEW)) item(key = "region") {
            val rg = d.region
            val context = androidx.compose.ui.platform.LocalContext.current
            val cityName = remember(rg.city) { rg.city?.let { app.sabbaq.service.maps.MapPackStore.cityName(context, it) } }
            SabbaqCard(title = stringResource(R.string.ad_country_city_and_zones)) {
                AdminFact(stringResource(R.string.ad_country), app.sabbaq.admin.DriverRegion.countryLine(rg))
                app.sabbaq.admin.DriverRegion.lines(rg, cityName).forEach { (label, value) -> AdminFact(label, value) }
                rg.regionAt?.let { AdminFact(stringResource(R.string.ad_last_report), formatDateTime(it) + " (" + AdminConsole.ago(it) + ")") }
                app.sabbaq.admin.DriverRegion.rideAppsLine(rg.rideApps)?.let { AdminFact(stringResource(R.string.ad_ride_apps), it) }
                app.sabbaq.admin.DriverRegion.hints(rg).forEach { app.sabbaq.ui.SabbaqMessage(it, tone = SabbaqTone.Info) }
            }
        }
        if (tab.shows(DriverPageTab.ACTIVITY)) item(key = "plan") {
            SabbaqCard(title = stringResource(app.sabbaq.R.string.sub_sec_subscription)) {
                AdminFact(stringResource(R.string.ad_state), AdminConsole.planLabel(r.plan))
                when (r.plan) {
                    PlanState.SUBSCRIBED -> AdminFact(stringResource(R.string.ad_ends_on), formatDate(r.proUntil) + daysLeftText(r.proUntil))
                    PlanState.TRIAL -> AdminFact(stringResource(R.string.ad_trial_ends_on), formatDate(r.trialUntil) + daysLeftText(r.trialUntil))
                    PlanState.EXPIRED -> AdminFact(stringResource(R.string.ad_ended_on), formatDate(r.planUntil))
                    PlanState.NONE -> AdminFact(stringResource(R.string.ad_details), stringResource(R.string.ad_no_trial_or_subscription_yet))
                }
                if (d.codes.isEmpty()) {
                    Text(stringResource(R.string.ad_no_activation_code_used), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(stringResource(R.string.ad_activation_codes_used), style = MaterialTheme.typography.labelLarge)
                    d.codes.forEach { c ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(c.code, style = MaterialTheme.typography.bodyMedium)
                                Text(listOfNotNull(c.days?.let { stringResource(R.string.ad_days, it) }, c.batch, formatDate(c.redeemedAt)).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { clipboard.setText(AnnotatedString(c.code)); notice = success(if (ar) "نُسخ الكود." else "Code copied.") }) {
                                Icon(Icons.Outlined.ContentCopy, contentDescription = stringResource(R.string.ad_copy_code))
                            }
                        }
                    }
                }
            }
        }
        if (d.conditions.isNotEmpty()) if (tab.shows(DriverPageTab.ACTIVITY)) item(key = "conditions") { DriverConditions(d.conditions) }
        if (tab.shows(DriverPageTab.ACTIVITY)) item(key = "activity") {
            SabbaqCard(title = stringResource(R.string.ad_activity)) {
                Text(stringResource(R.string.ad_last_24_hours), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Stat(stringResource(R.string.ad_offers_seen), d.dayOffers)
                    Stat(stringResource(R.string.ad_matched), d.dayMatched)
                    Stat(stringResource(R.string.ad_rejected), d.dayRejected)
                    Stat(stringResource(R.string.ad_undecided), d.dayUndecided)
                    Stat(stringResource(R.string.ad_accept_taps), d.dayTaps)
                    Stat(stringResource(R.string.ad_confirmed), d.dayConfirmed)
                    Stat(stringResource(R.string.ad_unconfirmed), d.dayUnconfirmed)
                }
                Text(stringResource(R.string.ad_last_7_days), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Stat(stringResource(R.string.ad_offers_seen), d.weekOffers)
                    Stat(stringResource(R.string.ad_matched), d.weekMatched)
                    Stat(stringResource(R.string.ad_rejected), d.weekRejected)
                    Stat(stringResource(R.string.ad_undecided), d.weekUndecided)
                    Stat(stringResource(R.string.ad_accept_taps), d.weekTaps)
                    Stat(stringResource(R.string.ad_confirmed), d.weekConfirmed)
                    Stat(stringResource(R.string.ad_unconfirmed), d.weekUnconfirmed)
                }
                Text(stringResource(R.string.ad_funnel_adds_up), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.ad_top_rejection_reasons_today_last), style = MaterialTheme.typography.labelLarge)
                if (d.rejectReasonsDay.isEmpty()) Text(stringResource(R.string.ad_no_offer_was_rejected_in),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                d.rejectReasonsDay.forEach { AdminFact(AdminConsole.reasonLabel(it.code), it.count.toString()) }
                Text(stringResource(R.string.ad_top_rejection_reasons_last_7), style = MaterialTheme.typography.labelLarge)
                if (d.rejectReasons.isEmpty()) Text(stringResource(R.string.ad_no_offer_was_rejected_in_2),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                d.rejectReasons.forEach { AdminFact(AdminConsole.reasonLabel(it.code), it.count.toString()) }
                RejectionVerdict(d.rejectInsight)
            }
        }
        if (tab.shows(DriverPageTab.OVERVIEW)) item(key = "complaints") { ComplaintAssistantCard(d) }
        if (tab.shows(DriverPageTab.JOURNEY)) item(key = "announce") { DriverAnnouncementCard(session, driverId, r.name) }
        if (tab.shows(DriverPageTab.ACCOUNT)) item(key = "account") {
            SabbaqCard(title = stringResource(app.sabbaq.R.string.ma_sec_account)) {
                // The same ID the driver copies from «حسابي» (0070 finds the account by it).
                app.sabbaq.ui.AccountId.of(r.id)?.let { AdminFact(stringResource(app.sabbaq.R.string.acc_id_label), it, ltr = true) }
                AdminFact(stringResource(R.string.ad_phone), r.phone.ifEmpty { stringResource(R.string.ad_none_2) }, ltr = r.phone.isNotEmpty())
                // Message the driver on WhatsApp, or call, from their page (owner, 2026-11-16).
                (app.sabbaq.admin.AdminInputs.whatsapp(r.phone) as? app.sabbaq.admin.AdminInputs.Whatsapp.Valid)?.digits?.let { digits ->
                    val context = androidx.compose.ui.platform.LocalContext.current
                    val greeting = stringResource(R.string.ad_whatsapp_driver_greeting, r.name.ifBlank { stringResource(R.string.ad_stuck_no_name) })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SabbaqButton(stringResource(R.string.ad_whatsapp_the_driver), fillWidth = false, modifier = Modifier.testTag("admin-driver-whatsapp"), onClick = {
                            runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                                android.net.Uri.parse(app.sabbaq.admin.AdminInputs.whatsappLink(digits, greeting)))) }
                                .onFailure { notice = failure(context.getString(R.string.ad_whatsapp_open_failed)) }
                        })
                        SabbaqButton(stringResource(R.string.ad_call_the_number), fillWidth = false, style = SabbaqButtonStyle.Secondary, onClick = {
                            runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_DIAL, android.net.Uri.parse("tel:+$digits"))) }
                        })
                    }
                }
                d.phoneAccount?.let { pa ->
                    // Registered without an SMS code (0060): the administration confirms it after speaking to the driver as Sabbaq.
                    AdminFact(stringResource(R.string.ad_number_check), if (pa.verifiedAt != null)
                        (stringResource(R.string.ad_confirmed_on, formatDate(pa.verifiedAt)))
                        else (stringResource(R.string.ad_unverified_registered_without_a_code)))
                    pa.resetUntil?.let { AdminFact(stringResource(R.string.ad_password_code_valid_until), formatDateTime(it)) }
                    pa.lastLoginAt?.let { AdminFact(stringResource(R.string.ad_last_phone_sign_in), formatDateTime(it)) }
                    if (AdminRoles.can(session.role, AdminRoles.Ability.PHONE)) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(modifier = Modifier.testTag("admin-verify-phone"), enabled = !accountActing, onClick = { phoneAsk = if (pa.verifiedAt == null) "verify" else "unverify" }) {
                            Text(if (pa.verifiedAt == null) (stringResource(R.string.ad_confirm_the_number)) else (stringResource(R.string.ad_withdraw)))
                        }
                        // A blocked account gets no password code (the server refuses it, account_blocked): not offered.
                        if (r.status != "banned") TextButton(modifier = Modifier.testTag("admin-reset-code"), enabled = !accountActing, onClick = { phoneAsk = "reset" }) {
                            Text(stringResource(R.string.ad_code_for_a_new_password))
                        }
                    }
                    phoneAsk?.let { what ->
                        AdminConfirm(
                            title = stringResource(when (what) { "verify" -> R.string.ad_confirm_the_number; "unverify" -> R.string.ad_withdraw; else -> R.string.ad_code_for_a_new_password }),
                            text = stringResource(when (what) {
                                "verify" -> R.string.ad_ask_verify_phone; "unverify" -> R.string.ad_ask_unverify_phone; else -> R.string.ad_ask_reset_code
                            }, pa.phone),
                            confirm = stringResource(when (what) { "verify" -> R.string.ad_confirm_the_number; "unverify" -> R.string.ad_withdraw; else -> R.string.ad_ask_make_code }),
                            onConfirm = { phoneAsk = null; if (what == "reset") makeResetCode() else verifyPhone(what == "verify") },
                            onDismiss = { phoneAsk = null },
                        )
                    }
                    resetCode?.let { code ->
                        // The code goes to the account's own number only (WhatsApp or a plain call): never to whoever wrote from another number.
                        val message = stringResource(R.string.ad_sabbaq_code_to_set_a, code)
                        // In international form: a local «05…» number made a wa.me link that opens nothing (audit A6-18).
                        val digits = (app.sabbaq.admin.AdminInputs.whatsapp(pa.phone) as? app.sabbaq.admin.AdminInputs.Whatsapp.Valid)?.digits
                            ?: app.sabbaq.admin.AdminInputs.digits(pa.phone)
                        val context = androidx.compose.ui.platform.LocalContext.current
                        app.sabbaq.ui.SabbaqMessage(stringResource(R.string.ad_code_30_minutes_five_tries, code, pa.phone), tone = SabbaqTone.Info)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = {
                                runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse("https://wa.me/$digits?text=" + android.net.Uri.encode(message)))) }
                            }) { Text(stringResource(R.string.ad_whatsapp_the_number)) }
                            TextButton(onClick = {
                                runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_DIAL, android.net.Uri.parse("tel:+$digits"))) }
                            }) { Text(stringResource(R.string.ad_call_the_number)) }
                        }
                    }
                }
                d.email?.let { AdminFact(stringResource(R.string.ad_email), it, ltr = true) }
                AdminFact(stringResource(R.string.ad_account_status), driverStatusLabel(r.status))
                AdminFact(stringResource(R.string.ad_registered), formatDate(r.createdAt))
                AdminFact(stringResource(R.string.ad_linked_device), d.deviceId ?: (stringResource(R.string.ad_not_linked)), ltr = d.deviceId != null)
                d.deviceBoundAt?.let { AdminFact(stringResource(R.string.ad_linked_on), formatDate(it)) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { AdminFact(stringResource(app.sabbaq.R.string.ref_code), d.referralCode ?: (stringResource(R.string.ad_none_3)), ltr = d.referralCode != null) }
                    if (AdminRoles.can(session.role, AdminRoles.Ability.REFERRAL_CODE)) TextButton(onClick = { editCode = true }) { Text(stringResource(app.sabbaq.R.string.zp_edit)) }
                }
                d.referredByName?.let { AdminFact(stringResource(R.string.ad_invited_by), it) }
                AdminFact(stringResource(R.string.ad_invites), stringResource(R.string.ad_rewarded, d.invited, d.rewarded))
                AdminFact(stringResource(R.string.ad_zone_limit), d.maxActiveZones?.let { if (it == 0) (stringResource(R.string.ad_no_limit)) else it.toString() }
                    ?: (stringResource(R.string.ad_default)))
                AdminFact(stringResource(R.string.adm_sec_support), when (d.supportStatus) {
                    null -> stringResource(R.string.ad_no_conversation)
                    "open" -> (stringResource(R.string.ad_open)) + " · ${d.supportMessages}" + (if (d.supportUnread > 0) (stringResource(R.string.ad_unread, d.supportUnread)) else "")
                    else -> (stringResource(R.string.ad_closed)) + " · ${d.supportMessages}"
                })
                AdminFact(stringResource(R.string.ad_notifications_30_days), d.notifications30d.toString())
                d.note?.let { AdminFact(stringResource(R.string.ad_note), it) }
            }
        }
        if (tab.shows(DriverPageTab.OVERVIEW)) item(key = "actions") {
            SabbaqCard(title = stringResource(R.string.ad_actions)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val role = session.role
                    if (AdminRoles.diagnoses(role)) OutlinedButton(onClick = { open(AdminRequest.DiagnoseDriver(r.id, r.name)) }) { Text(stringResource(R.string.ad_diagnose_complaint)) }
                    if (AdminRoles.messages(role)) OutlinedButton(onClick = { open(AdminRequest.MessageDriver(r.id)) }) { Text(stringResource(R.string.ad_message)) }
                    if (AdminRoles.notifies(role)) OutlinedButton(onClick = { open(AdminRequest.NotifyDriver(r.id, r.name)) }) { Text(stringResource(R.string.ad_send_notification)) }
                    if (AdminRoles.can(role, AdminRoles.Ability.ZONE_LIMIT)) OutlinedButton(onClick = { zoneLimit = true }) { Text(stringResource(R.string.ad_zone_limit)) }
                    OutlinedButton(onClick = { reload++ }) { Text(stringResource(app.sabbaq.R.string.sub_refresh)) }
                }
                if (d.deviceId != null && AdminRoles.can(session.role, AdminRoles.Ability.RESET_DEVICE)) {
                    SabbaqButton(stringResource(R.string.ad_unlink_the_device), onClick = { confirmReset = true }, style = SabbaqButtonStyle.Destructive,
                        busy = resetting, busyText = stringResource(R.string.ad_unlinking))
                }
            }
        }
        if (tab.shows(DriverPageTab.ACCOUNT)) item(key = "security") { AdminDriverSecurityCard(session, d.row.id, d.row.name, onChanged = { reload++ }) }
        if (AdminRoles.can(session.role, AdminRoles.Ability.GRANT_DAYS) || AdminRoles.can(session.role, AdminRoles.Ability.ACCOUNT)) if (tab.shows(DriverPageTab.ACCOUNT)) item(key = "access") {
            AdminDriverAccessCard(session, d.row.id, d.row.name, d.row.status, d.row.trialUntil, d.row.proUntil, onChanged = { reload++ }, onDeleted = onDeleted)
        }
    }

    if (zoneLimit) detail?.let { d -> AdminDriverZoneLimitDialog(session, d.row.id, d.row.name) { zoneLimit = false; reload++ } }
    if (editCode) detail?.let { d ->
        AdminReferralCodeDialog(session, d.row.id, d.referralCode.orEmpty(), onDone = { message -> editCode = false; message?.let { notice = it }; reload++ },
            onDismiss = { editCode = false })
    }
    if (confirmReset) detail?.let { d ->
        AdminConfirm(
            title = stringResource(R.string.ad_unlink_the_device),
            text = stringResource(R.string.ad_are_you_sure_you_want, d.row.name),
            confirm = stringResource(R.string.ad_unlink),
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
    AdminNoticeLine(notice)
    }
}

private fun daysLeftText(until: java.time.Instant?): String {
    val left = AdminConsole.daysLeft(until) ?: return ""
    return " (" + app.sabbaq.ui.ArabicCount.daysLeft(left.toInt()) + ")"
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
    // Every key DeviceHealth.flags() sends has words; a key a newer phone adds shows raw (review admin #16).
    val names = mapOf(
        "a11y" to (stringResource(R.string.ad_accessibility)), "svc" to (stringResource(R.string.ad_service)),
        "act" to (stringResource(R.string.ad_monitoring)), "lic" to (stringResource(R.string.ad_licence)),
        "tgt" to (stringResource(app.sabbaq.R.string.afe_target_title)), "net" to (stringResource(R.string.ad_network)),
        "bat" to (stringResource(R.string.ad_battery_free)), "ntf" to (stringResource(app.sabbaq.R.string.np_bell_cd)),
        "dis" to stringResource(R.string.ad_flag_dis), "ses" to stringResource(R.string.ad_flag_ses),
        "bg" to stringResource(R.string.ad_flag_bg), "pwr" to stringResource(R.string.ad_flag_pwr),
        "oth" to stringResource(R.string.ad_flag_oth), "unk" to stringResource(R.string.ad_flag_unk),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        app.sabbaq.admin.HeartbeatFlags.ordered(flags).forEach { (key, on) ->
            val label = names[key] ?: "$key=${if (on) 1 else 0}"
            val color = if (app.sabbaq.admin.HeartbeatFlags.good(key, on)) Monitoring else MaterialTheme.colorScheme.error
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
private fun ComplaintAssistantCard(d: app.sabbaq.admin.AdminDriverDetail) {
    var picked by rememberSaveable(d.row.id) { mutableStateOf<String?>(null) }
    val now = remember(d) { java.time.Instant.now() }
    val problems = remember(d) { app.sabbaq.admin.ComplaintAssistant.scan(d, now) }
    SabbaqCard(title = stringResource(R.string.ad_complaint_assistant), modifier = Modifier.testTag("admin-complaint-assistant"),
        subtitle = stringResource(R.string.ad_what_the_driver_faces_now)) {
        // What the data shows first; settings that could cause trouble, with no trace yet, apart and not in red.
        val shown = problems.filter { it.level == app.sabbaq.admin.ComplaintAssistant.Level.PROBLEM }
        val risks = problems.filter { it.level == app.sabbaq.admin.ComplaintAssistant.Level.RISK }
        if (shown.isEmpty()) Text(stringResource(R.string.ad_no_visible_problem_in_their), style = MaterialTheme.typography.bodyMedium)
        else shown.forEach { FindingLine(it, d.row.phone, d.row.name) }
        if (risks.isNotEmpty()) {
            Text(stringResource(R.string.ad_complaint_risks), style = MaterialTheme.typography.labelLarge)
            risks.forEach { FindingLine(it, d.row.phone, d.row.name) }
        }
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
            answer.findings.forEach { FindingLine(it, d.row.phone, d.row.name) }
        }
    }
}

@Composable
private fun FindingLine(f: app.sabbaq.admin.ComplaintAssistant.Finding, phone: String? = null, name: String = "") {
    val color = when (f.level) {
        app.sabbaq.admin.ComplaintAssistant.Level.PROBLEM -> MaterialTheme.colorScheme.error
        app.sabbaq.admin.ComplaintAssistant.Level.RISK -> MaterialTheme.colorScheme.onSurfaceVariant
        app.sabbaq.admin.ComplaintAssistant.Level.NOTE -> MaterialTheme.colorScheme.onSurface
        app.sabbaq.admin.ComplaintAssistant.Level.OK -> Monitoring
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("• " + f.text, style = MaterialTheme.typography.bodySmall, color = color)
        f.tell?.let { tell ->
            Text((stringResource(R.string.ad_tell_them)) + tell, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // What to tell them, sent in one tap (audit 19 §7.2): copied, or in a WhatsApp chat with their number.
            val context = androidx.compose.ui.platform.LocalContext.current
            val copied = stringResource(app.sabbaq.R.string.pay_copied)
            val openFailed = stringResource(R.string.ad_whatsapp_open_failed)
            val greeting = stringResource(R.string.ad_whatsapp_driver_greeting, name.ifBlank { stringResource(R.string.ad_stuck_no_name) })
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = {
                    (context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager)
                        ?.setPrimaryClip(android.content.ClipData.newPlainText("sabbaq", tell))
                    AdminToast.show(success(copied))
                }) { Text(stringResource(R.string.ad_tell_copy), style = MaterialTheme.typography.labelMedium) }
                (app.sabbaq.admin.AdminInputs.whatsapp(phone.orEmpty()) as? app.sabbaq.admin.AdminInputs.Whatsapp.Valid)?.digits?.let { digits ->
                    TextButton(onClick = {
                        runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse(app.sabbaq.admin.AdminInputs.whatsappLink(digits, greeting + "\n" + tell)))) }
                            .onFailure { AdminToast.show(failure(openFailed)) }
                    }) { Text(stringResource(R.string.ad_tell_whatsapp), style = MaterialTheme.typography.labelMedium) }
                }
            }
        }
    }
}

/**
 * The 7-day rejection analysis in sentences (RejectionExplain): what the offers were against the driver's limits,
 * what that means, and what to do.
 */
@Composable
private fun RejectionVerdict(insight: List<app.sabbaq.admin.AdminReason>) {
    val text = app.sabbaq.admin.RejectionExplain.of(insight)
    Text(text.title, style = MaterialTheme.typography.labelLarge)
    text.lines.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
    Text(text.advice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The driver's conditions as the phone reports them (no values), and the switches that reject on a missing value. */
@Composable
private fun DriverConditions(c: Map<String, String>) {
    fun on(k: String) = c[k] == "1"
    val names = linkedMapOf(
        "pr" to (stringResource(R.string.ad_fare_condition)), "tm" to (stringResource(R.string.ad_pickup_time_condition)),
        "inc" to (stringResource(R.string.ad_wanted_destinations_words)), "exc" to (stringResource(R.string.ad_avoided_destinations_words)),
        "zi" to (stringResource(R.string.ad_zones_i_go_to)), "ze" to (stringResource(R.string.ad_zones_i_avoid)),
        "sd" to (stringResource(R.string.ad_smart_destination)), "pay" to (stringResource(R.string.ad_payment_condition)),
    )
    val unknown = linkedMapOf(
        "iu" to (stringResource(R.string.ad_rejects_when_the_destination_is)),
        "eu" to (stringResource(R.string.ad_rejects_when_the_destination_is_2)),
        "zu" to (stringResource(R.string.ad_rejects_when_the_destination_is_3)),
        "zxu" to (stringResource(R.string.ad_rejects_when_the_destination_is_4)),
    )
    SabbaqCard(title = stringResource(R.string.ad_driver_s_conditions)) {
        val active = names.filterKeys(::on).values
        Text(if (active.isEmpty()) (stringResource(R.string.ad_no_condition_on_accepts_every))
             else active.joinToString(stringResource(R.string.ad)), style = MaterialTheme.typography.bodyMedium)
        Text((stringResource(R.string.ad_conditions_combine_with)) + if (on("or")) (stringResource(R.string.ad_any_or)) else (stringResource(R.string.ad_all_and)),
            style = MaterialTheme.typography.bodySmall)
        if (!on("nd")) Text(stringResource(R.string.ad_does_not_take_offers_without), style = MaterialTheme.typography.bodySmall)
        unknown.filterKeys(::on).values.forEach {
            // These switches refuse an offer whenever Sabbaq has not read or placed its destination.
            Text("⚠ $it — " + (stringResource(R.string.ad_rejects_when_destination_unread)),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        // The rejecting conditions «x» carries (ConditionFlags.extra; audit 08 UPG-12).
        val extra = app.sabbaq.core.engine.ConditionFlags.extra(c)
        if ("rt" in extra) Text(stringResource(R.string.ad_rating_condition), style = MaterialTheme.typography.bodySmall)
        if ("ws" in extra) Text(stringResource(R.string.ad_wait_save_condition), style = MaterialTheme.typography.bodySmall)
        if ("km" in extra) Text(stringResource(R.string.ad_pickup_km_condition), style = MaterialTheme.typography.bodySmall)
        if ("bm" in extra) Text(stringResource(R.string.ad_bypass_ceiling_condition), style = MaterialTheme.typography.bodySmall)
        if ("dk" in extra) Text(stringResource(R.string.ad_dest_km_condition), style = MaterialTheme.typography.bodySmall)
        for ((k, label) in listOf("pu" to R.string.ad_rejects_payment_unknown, "ru" to R.string.ad_rejects_rating_unknown)) {
            if (k in extra) Text("⚠ " + stringResource(label) + " — " + stringResource(R.string.ad_rejects_when_unread),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (on("gzo")) Text(stringResource(R.string.ad_the_ready_made_zones_are), style = MaterialTheme.typography.bodySmall)
        if (on("dl")) Text(stringResource(R.string.ad_smart_delay_on), style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * Which access buttons a driver's status allows: a rejected account could not be reactivated from the app. «Lift the
 * block» stays on every account: a side account refused by another's block keeps its own status (0041), and lifting
 * from it is the only way when the blocked account was deleted (0048); the driver page carries no block flag.
 */
internal object DriverAccessButtons {
    fun reactivate(status: String): Boolean = status == "banned" || status == "rejected"
    fun suspend(status: String): Boolean = status != "banned"
}

/**
 * Full control of one driver's access from the app's administration (owner, 2026-11-03): extend
 * the subscription, end it now, suspend the account or reactivate it. Each change is audited on
 * the server and reaches the driver's phone at once (push, then a licence check). Deleting the
 * account permanently (owner, 2026-11-06) needs a typed word after reading what it takes with it.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@androidx.compose.runtime.Composable
private fun AdminDriverAccessCard(
    session: AdminSession, driverId: String, name: String, status: String, trialUntil: java.time.Instant?, proUntil: java.time.Instant?,
    onChanged: () -> Unit, onDeleted: (AdminNotice) -> Unit,
) {
    val ar = LocaleManager.isArabic()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var deletion by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<app.sabbaq.admin.AdminDeletionCheck?>(null) }
    var days by rememberSaveable(driverId) { androidx.compose.runtime.mutableStateOf("30") }
    var note by rememberSaveable(driverId) { androidx.compose.runtime.mutableStateOf("") }
    // One id per extension: sent twice after a lost answer, the days are given once (0138, audit 15 §8.2).
    var extendId by rememberSaveable(driverId) { androidx.compose.runtime.mutableStateOf(AdminRepository.newClientId()) }
    // One id per action until it succeeds (Gemini 279 #192): a retry after a lost answer is the same action, not a second.
    var endId by rememberSaveable(driverId) { androidx.compose.runtime.mutableStateOf(AdminRepository.newClientId()) }
    var blockId by rememberSaveable(driverId) { androidx.compose.runtime.mutableStateOf(AdminRepository.newClientId()) }
    var busy by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var confirm by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    // Which action runs now, and the outcome of the last one, shown inside this card right under
    // its buttons so the administrator sees it was done and does not press again.
    var running by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var result by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<AdminNotice?>(null) }
    val working = stringResource(R.string.ad_working)
    fun onFailed(n: AdminNotice) { result = n }
    fun run(what: String, done: String, failed: String, call: suspend () -> Result<Unit>) = scope.launch {
        busy = true; running = what; result = null
        // A note belongs to the one action it was sent with (review admin #13): the next action starts without it.
        call().fold({ result = success("✓ $done"); note = ""; onChanged() }, { result = session.failureOf(it, failed) })
        busy = false; running = null
    }
    SabbaqCard(title = stringResource(R.string.ad_access_control), modifier = Modifier.testTag("admin-access")) {
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf("7", "30", "90", "365").forEach { v ->
                SabbaqChip(selected = days == v, onClick = { days = v }, label = { Text(v) })
            }
        }
        AdminField(stringResource(R.string.ad_days_to_add_1_3650), days, { days = app.sabbaq.admin.AdminInputs.digits(it).take(4) }, enabled = !busy)
        SabbaqButton(if (running == "extend") working else stringResource(R.string.ad_extend_the_subscription), enabled = !busy, modifier = Modifier.testTag("admin-extend"), onClick = {
            val n = app.sabbaq.admin.AdminInputs.normalizeDigits(days).trim().toIntOrNull()
            if (n == null || n !in 1..3650) { onFailed(AdminNotice(if (ar) "أيام التمديد بين 1 و3650." else "Days must be 1–3650.", app.sabbaq.ui.SabbaqTone.Error)); return@SabbaqButton }
            // Days are money given: they need their reason in the audit like ending and blocking (audit 22 §4.1).
            if (!AdminRepository.reasonOk(note)) { onFailed(AdminNotice(if (ar) "اكتب سبب التمديد (3 أحرف على الأقل): يُحفظ في سجل التدقيق ويصل للسائق."
                else "Write the reason for the days (3 characters or more): the audit keeps it and the driver reads it.", app.sabbaq.ui.SabbaqTone.Error)); return@SabbaqButton }
            confirm = "extend"
        })
        val account = AdminRoles.can(session.role, AdminRoles.Ability.ACCOUNT)
        // The reason reaches the driver with the days too (0137, audit 14 §8.7), so the payments role sees it.
        if (account || AdminRoles.can(session.role, AdminRoles.Ability.GRANT_DAYS)) {
            AdminField(stringResource(R.string.ad_reason_for_the_driver_when), note, { note = it.take(200) }, enabled = !busy)
            // The usual reasons in one tap (audit 19 H-04); ending, suspending and blocking need one.
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(R.string.ad_reason_transfer, R.string.ad_reason_compensation, R.string.ad_reason_multi_accounts, R.string.ad_reason_abuse).forEach { id ->
                    val text = stringResource(id)
                    app.sabbaq.ui.SabbaqChip(selected = note.trim() == text, enabled = !busy, onClick = { note = text }, label = { Text(text) })
                }
            }
        }
        val needReason = if (ar) "اكتب السبب (3 أحرف على الأقل): يُحفظ في سجل التدقيق." else "Write the reason (3 characters or more): the audit keeps it."
        fun withReason(what: String) { if (AdminRepository.reasonOk(note)) confirm = what else onFailed(AdminNotice(needReason, app.sabbaq.ui.SabbaqTone.Error)) }
        if (account) SabbaqButton(if (running == "end") working else stringResource(R.string.ad_end_the_subscription_now), style = SabbaqButtonStyle.Destructive, enabled = !busy,
            onClick = { withReason("end") })
        if (account && DriverAccessButtons.reactivate(status)) SabbaqButton(if (running == "active") working else stringResource(R.string.ad_reactivate_the_account), enabled = !busy, style = SabbaqButtonStyle.Secondary,
            modifier = Modifier.testTag("admin-reactivate"), onClick = { confirm = "active" })
        if (account && DriverAccessButtons.suspend(status)) SabbaqButton(if (running == "ban") working else stringResource(R.string.ad_suspend_the_account), style = SabbaqButtonStyle.Destructive, enabled = !busy,
            onClick = { withReason("ban") })
        // Blocks the person behind the account, not only this one account: a competitor who opens a
        // new Google account on the same phone is refused too. Reversible with «رفع الحظر».
        if (account) SabbaqButton(if (running == "block") working else stringResource(R.string.ad_block_the_person_and_device), style = SabbaqButtonStyle.Destructive, enabled = !busy,
            modifier = Modifier.testTag("admin-block"), onClick = { withReason("block") })
        if (account) SabbaqButton(if (running == "unblock") working else stringResource(R.string.ad_lift_the_block), style = SabbaqButtonStyle.Secondary, enabled = !busy,
            modifier = Modifier.testTag("admin-unblock"), onClick = { confirm = "unblock" })
        if (account) SabbaqButton(if (running == "delete") working else stringResource(R.string.ad_delete_the_account_permanently), style = SabbaqButtonStyle.Destructive, enabled = !busy,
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
        AdminNoticeLine(result)
    }
    confirm?.let { what ->
        val n = app.sabbaq.admin.AdminInputs.normalizeDigits(days).trim().toIntOrNull() ?: 0
        // Every access action asks with the sentence of its effect, and the note it carries (review admin #12, #13).
        val effect = when (what) {
            "end" -> stringResource(R.string.ad_s_trial_and_subscription_end, name)
            "block" -> stringResource(R.string.ad_their_device_and_identity_are, name)
            "extend" -> stringResource(R.string.ad_ask_extend, name, app.sabbaq.ui.ArabicCount.days(n),
                formatDate(AdminConsole.extendedEnd(trialUntil, proUntil, java.time.Instant.now(), n)))
            "active" -> stringResource(R.string.ad_ask_reactivate, name)
            "unblock" -> stringResource(R.string.ad_ask_unblock, name)
            else -> stringResource(R.string.ad_sabbaq_will_not_run_on, name)
        }
        val carriesNote = what == "end" || what == "block" || what == "ban" || what == "active" || what == "extend"
        AdminConfirm(
            title = when (what) {
                "end" -> stringResource(R.string.ad_end_the_subscription); "block" -> stringResource(R.string.ad_block_the_person_and_device)
                "extend" -> stringResource(R.string.ad_extend_the_subscription); "active" -> stringResource(R.string.ad_reactivate_the_account)
                "unblock" -> stringResource(R.string.ad_lift_the_block); else -> stringResource(R.string.ad_suspend_the_account)
            },
            text = if (carriesNote && note.isNotBlank()) effect + "\n\n" + stringResource(R.string.ad_ask_with_note, note.trim()) else effect,
            confirm = when (what) {
                "end" -> stringResource(R.string.ad_end); "block" -> stringResource(R.string.ad_block)
                "extend" -> stringResource(R.string.ad_extend_the_subscription); "active" -> stringResource(R.string.ad_reactivate_the_account)
                "unblock" -> stringResource(R.string.ad_lift_the_block); else -> stringResource(R.string.ad_suspend)
            },
            // Every decision on an account's access asks the phone's own unlock (security review: lifting a block or
            // giving days changed access as much as ending it).
            destructive = true,
            onConfirm = {
                confirm = null
                if (what == "extend") run("extend", if (ar) "مُدّد اشتراك $name $n يومًا." else "$name's subscription was extended by $n days.",
                    if (ar) "تعذر التمديد." else "Could not extend.") {
                    AdminRepository.grantDays(driverId, n, note, extendId).onSuccess { extendId = AdminRepository.newClientId() } }
                else if (what == "active") run("active", if (ar) "أُعيد تفعيل حساب $name." else "$name's account was reactivated.", if (ar) "تعذرت إعادة التفعيل." else "Could not reactivate.") {
                    AdminRepository.setStatus(driverId, "active", note) }
                else if (what == "unblock") run("unblock", if (ar) "رُفع الحظر عن $name." else "The block on $name was lifted.", if (ar) "تعذر رفع الحظر." else "Could not lift the block.") {
                    AdminRepository.unblockAccount(driverId) }
                else if (what == "end") run("end", if (ar) "أُنهي اشتراك $name." else "$name's subscription was ended.", if (ar) "تعذر الإنهاء." else "Could not end it.") {
                    AdminRepository.endAccess(driverId, note, endId).onSuccess { endId = AdminRepository.newClientId() } }
                else if (what == "block") run("block", if (ar) "حُظر $name وجهازه." else "$name and their device were blocked.", if (ar) "تعذر الحظر." else "Could not block.") {
                    AdminRepository.blockAccount(driverId, note, blockId).onSuccess { blockId = AdminRepository.newClientId() } }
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
    val gone = success(stringResource(R.string.ad_s_account_was_deleted_permanently, name))
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.ad_delete_s_account_permanently, name)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.ad_this_cannot_be_undone_the))
                if (check.activeSubscription) Text(stringResource(R.string.ad_they_have_an_active_paid), color = MaterialTheme.colorScheme.error)
                if (check.approvedTransfers > 0) Text(stringResource(R.string.ad_approved_transfer_s_are_deleted, check.approvedTransfers), color = MaterialTheme.colorScheme.error)
                if (check.pendingTransfers > 0) Text(stringResource(R.string.ad_transfer_s_waiting_for_review, check.pendingTransfers), color = MaterialTheme.colorScheme.error)
                if (check.supportMessages > 0) Text(stringResource(R.string.ad_support_message_s_are_deleted, check.supportMessages))
                if (check.referrals > 0) Text(stringResource(R.string.ad_driver_s_they_invited_stay, check.referrals))
                Text(stringResource(R.string.ad_they_can_register_again_with),
                    style = MaterialTheme.typography.bodySmall)
                AdminField(stringResource(R.string.ad_type_delete_to_confirm), word, { word = it; error = null }, error = error, enabled = !busy, maxLength = 10,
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
            }) { Text(if (busy) (stringResource(R.string.ad_deleting)) else (stringResource(app.sabbaq.R.string.sub_del_dlg_confirm)), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(app.sabbaq.R.string.ss_cancel)) } },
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
        title = { Text(stringResource(app.sabbaq.R.string.ref_code)) },
        text = {
            AdminField(stringResource(R.string.ad_code_4_20_letters_or), code,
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
            }) { Text(stringResource(R.string.ad_save)) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(app.sabbaq.R.string.ss_cancel)) } },
    )
}


/** The driver page's parts (audit 19 §7.2أ): every card in one of them, all of them under «all». */
internal enum class DriverPageTab(val label: Int) {
    ALL(R.string.ad_driver_tab_all), OVERVIEW(R.string.ad_driver_tab_overview), JOURNEY(R.string.ad_driver_tab_journey),
    ACTIVITY(R.string.ad_driver_tab_activity), ACCOUNT(R.string.ad_driver_tab_account);

    fun shows(part: DriverPageTab): Boolean = this == ALL || this == part
}
