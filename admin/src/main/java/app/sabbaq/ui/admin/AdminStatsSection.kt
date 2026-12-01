package app.sabbaq.ui.admin

import androidx.compose.ui.res.stringResource
import app.sabbaq.admin.R
import app.sabbaq.ui.SabbaqChip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.admin.AdminAppStats
import app.sabbaq.admin.AdminRepository
import app.sabbaq.admin.AppStats
import app.sabbaq.admin.DriverFilter
import app.sabbaq.ui.SabbaqAnimatedMessage
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import app.sabbaq.ui.SabbaqMessage
import app.sabbaq.ui.SabbaqTone

/**
 * «الإحصائيات» (owner, 2026-11-08): the app's performance, efficiency and quality over the fleet, each measure
 * against the period before with whether it is good, what it means, and a button to where it is managed.
 * One tab per Sabbaq build and one for the fleet (owner, 2026-11-17: «لا تخلط بين إحصائيات النسخ»): a build's tab
 * counts that build alone (0093), and the fleet's tab shows what carries no build and each build on its own line.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdminStatsSection(session: AdminSession, go: (HomeTarget) -> Unit) {
    val ar = LocaleManager.isArabic()
    var days by rememberSaveable { mutableIntStateOf(7) }
    // "" until the period's builds are known, then a build's name or StatsTabs.FLEET.
    var tab by rememberSaveable { mutableStateOf("") }
    var builds by remember { mutableStateOf<List<app.sabbaq.admin.StatsBuild>>(emptyList()) }
    val asked = app.sabbaq.admin.StatsTabs.asked(tab)
    var reload by remember { mutableIntStateOf(0) }
    var stats by remember { mutableStateOf<AdminAppStats?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    // Each card's load is kept as its Result: a failure draws the card with the failure and a retry, never removes it
    // (review admin #28: a failed autoheal log hid the only place a waiting repair request shows).
    var autoheal by remember { mutableStateOf<Result<Pair<Boolean, List<app.sabbaq.admin.AutohealStep>>>?>(null) }
    var copied by remember { mutableStateOf(false) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    LaunchedEffect(reload) { autoheal = session.call(app.sabbaq.admin.AdminText.get(R.string.ad_load_failed_retry)) { AdminRepository.autohealLog() } }
    var rideApps by remember { mutableStateOf<Result<app.sabbaq.admin.AdminRideAppStats>?>(null) }
    var server by remember { mutableStateOf<Result<app.sabbaq.admin.AdminServerHealth>?>(null) }
    LaunchedEffect(reload) { server = session.call(app.sabbaq.admin.AdminText.get(R.string.ad_load_failed_retry)) { AdminRepository.serverHealth() } }
    var timing by remember { mutableStateOf<Result<app.sabbaq.admin.AdminTimingReport>?>(null) }
    LaunchedEffect(days, reload) { timing = null; timing = session.call(app.sabbaq.admin.AdminText.get(R.string.ad_load_failed_retry)) { AdminRepository.timingReport(days) } }
    var places by remember { mutableStateOf<Result<app.sabbaq.admin.PlaceLookupReportData>?>(null) }
    LaunchedEffect(days, reload) { places = null; places = session.call(app.sabbaq.admin.AdminText.get(R.string.ad_load_failed_retry)) { AdminRepository.placeLookups(days.coerceIn(1, 30)) } }
    // The notification path's way and the timing tuning's history (§8.5, §8.6).
    var notif by remember { mutableStateOf<Result<List<app.sabbaq.admin.NotifOutcome>>?>(null) }
    LaunchedEffect(days, reload) { notif = session.call(app.sabbaq.admin.AdminText.get(R.string.ad_load_failed_retry)) { AdminRepository.notificationFunnel(days.coerceIn(1, 30)) } }
    var tuneHistory by remember { mutableStateOf<List<AdminRepository.AutotuneStep>>(emptyList()) }
    LaunchedEffect(reload) { tuneHistory = session.call(app.sabbaq.admin.AdminText.get(R.string.ad_load_failed_retry)) { AdminRepository.timingAutotuneHistory() }.getOrDefault(emptyList()) }
    var radarAsk by remember { mutableStateOf<app.sabbaq.admin.RideAppRadar.Alert?>(null) }
    // One ride app at a time on the waits card (§7.2 drill-down); null = all.
    var timingApp by rememberSaveable { mutableStateOf<String?>(null) }
    var tuneAsk by remember { mutableStateOf<Boolean?>(null) }
    var funnel by remember { mutableStateOf<Result<app.sabbaq.admin.JourneyReport>?>(null) }
    LaunchedEffect(reload) { funnel = session.call(app.sabbaq.admin.AdminText.get(R.string.ad_load_failed_retry)) { AdminRepository.journey(app.sabbaq.admin.DriverJourneys.NEW, 30) } }
    LaunchedEffect(days, reload, tab) {
        rideApps = null
        if (tab.isNotEmpty()) rideApps = session.call(app.sabbaq.admin.AdminText.get(R.string.ad_load_failed_retry)) { AdminRepository.rideAppStats(days, asked) }
    }
    // Keyed by the build asked, not the tab: choosing the fleet's tab first asks the same as before a tab is known.
    LaunchedEffect(days, reload, asked) {
        busy = true
        // The builds first, cheaply (audit 21 MED-01): the first opening asked the whole fleet, then the first build at
        // once, loading twice. A server before 0146 has no list: the fleet is asked as before.
        if (tab.isEmpty()) AdminRepository.statsBuilds(days).getOrNull()?.let { b ->
            builds = b
            val next = app.sabbaq.admin.StatsTabs.next(tab, b)
            tab = next
            if (app.sabbaq.admin.StatsTabs.asked(next) != asked) { busy = false; return@LaunchedEffect }
        }
        AdminRepository.appStats(days, asked).fold(
            onSuccess = { st ->
                builds = st.builds
                val next = app.sabbaq.admin.StatsTabs.next(tab, st.builds)
                if (app.sabbaq.admin.StatsTabs.asked(next) == asked) { stats = st; failure = null }
                else stats = null
                tab = next
            },
            onFailure = { failure = session.failureOf(it, if (ar) "تعذر تحميل الإحصائيات. تحقق من الاتصال." else "Could not load the statistics. Check the connection.").text },
        )
        busy = false
    }
    // The measures once per answer, not on every redraw (MED-02).
    val shown = stats?.takeIf { it.version == asked }
    val measures = remember(shown) { shown?.let { AppStats.measures(it) }.orEmpty() }
    LazyColumn(Modifier.fillMaxSize().testTag("admin-stats"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "period") {
            androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(1, 7, 30).forEach { d ->
                    SabbaqChip(selected = days == d, onClick = { days = d }, label = {
                        Text(when (d) { 1 -> stringResource(app.sabbaq.R.string.osc_today); 7 -> stringResource(R.string.ad_7_days); else -> stringResource(R.string.ad_30_days) })
                    })
                }
            }
        }
        if (builds.isNotEmpty()) item(key = "builds") {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("admin-stats-builds"),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                builds.forEach { b ->
                    SabbaqChip(selected = tab == b.version, onClick = { tab = b.version }, modifier = Modifier.testTag("admin-stats-build-${b.version}"),
                        label = { Text(if (b.running) b.version else stringResource(R.string.ad_stats_stopped_build, b.version), maxLines = 1) })
                }
                SabbaqChip(selected = tab == app.sabbaq.admin.StatsTabs.FLEET, onClick = { tab = app.sabbaq.admin.StatsTabs.FLEET },
                    modifier = Modifier.testTag("admin-stats-fleet"), label = { Text(stringResource(R.string.ad_stats_fleet), maxLines = 1) })
            }
        }
        failure?.let { item(key = "failure") { SabbaqAnimatedMessage(it, SabbaqTone.Error) } }
        // The answer on screen is always the tab's own: never a build's numbers under another tab.
        val s = shown
        // A failed or pending load hides only what needs it: the server, self-repair, timing and places cards and the
        // refresh button stay (MED-01: they were all removed with it).
        if (s == null) item(key = "loading") {
            if (busy) Text(stringResource(app.sabbaq.R.string.ref_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else if (failure != null) SabbaqButton(stringResource(app.sabbaq.R.string.ss_retry), onClick = { reload++ }, fillWidth = false,
                modifier = Modifier.testTag("admin-stats-retry"))
        }
        val fleetTab = s != null && s.version == null && s.builds.isNotEmpty()
        val build = s?.builds?.firstOrNull { it.version == s.version }
        if (s != null) item(key = "scope") {
            Text(when {
                build != null -> stringResource(R.string.ad_stats_build_note, build.version, build.devices)
                fleetTab -> stringResource(R.string.ad_stats_fleet_note)
                else -> ""
            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (build != null && !build.running) SabbaqMessage(stringResource(R.string.ad_stats_stopped_note), tone = SabbaqTone.Info)
        }
        // A ride-app version that needs a hand now, at the top with its three ways out (§8.3).
        val alerts = s?.let { app.sabbaq.admin.RideAppRadar.alerts(it.rideVersions) }.orEmpty()
        if (alerts.isNotEmpty()) item(key = "radar") {
            SabbaqCard(title = stringResource(R.string.ad_radar_title), destructive = true, modifier = Modifier.testTag("admin-stats-radar")) {
                alerts.forEach { a ->
                    val name = app.sabbaq.admin.AdminFleet.appName(a.provider, ar) + " " + ltr(a.version) + if (a.fresh) stringResource(R.string.ad_radar_new) else ""
                    Text(name, style = MaterialTheme.typography.titleSmall)
                    Text(if (a.notRead) stringResource(R.string.ad_radar_not_read, a.drivers) else stringResource(R.string.ad_radar_weak, a.confirmPct ?: 0, a.drivers),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (session.role == app.sabbaq.ui.admin.AdminRoles.FULL) TextButton(onClick = { radarAsk = a }) { Text(stringResource(R.string.ad_radar_block)) }
                        TextButton(onClick = { go(HomeTarget.Learning) }) { Text(stringResource(R.string.ad_radar_samples)) }
                        TextButton(onClick = {
                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(app.sabbaq.admin.AdminDiagnostics.repairRequest(a.provider, a.version)))
                            AdminToast.show(info(if (ar) "نُسخ طلب الإصلاح؛ أرسله إلى Claude Code." else "The repair request was copied; send it to Claude Code."))
                        }) { Text(stringResource(R.string.ad_radar_copy)) }
                    }
                }
            }
        }
        if (s != null) item(key = "headline") {
            val bad = measures.any { it.health == AppStats.Health.BAD }
            SabbaqMessage(AppStats.headline(measures), tone = if (bad) SabbaqTone.Error else SabbaqTone.Success)
            Text(stringResource(if (s.days == 1) R.string.ad_compared_one_day
                else R.string.ad_compared_days, s.days),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AppStats.Area.entries.forEach { area ->
            val inArea = measures.filter { it.area == area }
            if (inArea.isEmpty()) return@forEach
            item(key = "area-${area.name}") {
                SabbaqCard(title = AppStats.areaLabel(area)) {
                    inArea.forEachIndexed { i, m ->
                        if (i > 0) HorizontalDivider()
                        MeasureRow(m) { target -> go(target) }
                    }
                }
            }
        }
        val fleetCards = (s?.version ?: asked) == null
        if (fleetCards) failedCard(funnel, "onboarding", { stringResource(R.string.ad_the_new_driver_s_journey, 30) }) { reload++ }
        // The card is now a page (0118): here only where most new drivers stop and the way into the page.
        if (fleetCards) funnel?.getOrNull()?.let { fu ->
            item(key = "onboarding") {
                val drivers = fu.drivers
                SabbaqCard(title = stringResource(R.string.ad_the_new_driver_s_journey, fu.days)) {
                    app.sabbaq.admin.DriverJourneys.biggestStop(drivers)?.let { st ->
                        SabbaqMessage(stringResource(R.string.jr_biggest, app.sabbaq.admin.DriverJourneys.stageLabel(st.stage), st.stoppedBefore) + " " +
                            app.sabbaq.admin.DriverJourneys.stageHint(st.stage), tone = SabbaqTone.Error)
                    }
                    val stages = app.sabbaq.admin.DriverJourneys.stages(drivers)
                    AdminFact(stringResource(R.string.jr_signed_up), drivers.size.toString())
                    AdminFact(app.sabbaq.admin.DriverJourneys.stageLabel("first_accept"), stages.first { it.stage == "first_accept" }.let { "${it.reached} (${it.reachedPct}%)" })
                    SabbaqButton(stringResource(R.string.jr_open), onClick = { go(HomeTarget.Journey) }, modifier = Modifier.testTag("admin-stats-journey-open"))
                }
            }
        }
        // The waits before a tap, measured and tuned remotely (0110): a server before it answers no report, said so.
        // A failed load has its retry like every card (MED-01).
        if (fleetCards) failedCard(timing, "timing", { stringResource(R.string.ad_timing_title) }) { reload++ }
        if (fleetCards) timing?.getOrNull()?.let { r ->
            item(key = "timing") {
                SabbaqCard(title = stringResource(R.string.ad_timing_title)) {
                    SabbaqMessage(app.sabbaq.admin.TimingReport.note(r), tone = SabbaqTone.Info)
                    // On or off by a full administrator, with its last policies (§8.6).
                    if (session.role == app.sabbaq.ui.admin.AdminRoles.FULL) TextButton(onClick = { tuneAsk = !r.autotune }) {
                        Text(stringResource(if (r.autotune) R.string.ad_tune_turn_off else R.string.ad_tune_turn_on))
                    }
                    tuneHistory.take(5).forEach { h ->
                        Text("${h.version} · ${formatDateTime(h.at)} · ${h.note.removePrefix("autotune:")} · ${app.sabbaq.admin.AdminEngine.statusLabel(h.status)}" + (h.endReason?.let { " · $it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (r.apps.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (listOf<String?>(null) + r.apps.map { it.provider }).forEach { p ->
                            SabbaqChip(selected = timingApp == p, onClick = { timingApp = p },
                                label = { Text(p?.let { app.sabbaq.admin.TimingReport.appName(it) } ?: stringResource(app.sabbaq.R.string.afe_target_all)) })
                        }
                    }
                    r.apps.filter { timingApp == null || it.provider == timingApp }.forEachIndexed { i, a ->
                        if (i > 0) HorizontalDivider()
                        Text(app.sabbaq.admin.TimingReport.appName(a.provider), style = MaterialTheme.typography.titleSmall)
                        app.sabbaq.admin.TimingReport.rows(a).forEach { (label, value) -> AdminFact(label, value) }
                    }
                }
            }
        }
        // The notification path apart from the window engine (§8.5).
        if (fleetCards) failedCard(notif, "notif", { stringResource(R.string.ad_notif_funnel) }) { reload++ }
        if (fleetCards) notif?.getOrNull()?.takeIf { it.isNotEmpty() }?.let { rows ->
            item(key = "notif") {
                SabbaqCard(title = stringResource(R.string.ad_notif_funnel), subtitle = stringResource(R.string.ad_notif_funnel_sub)) {
                    app.sabbaq.admin.NotificationFunnel.lines(rows).forEach { (v, line) -> AdminFact(stringResource(app.sabbaq.R.string.afe_target_jeeny) + " " + ltr(v), line) }
                }
            }
        }
        // Where the fleet works, per country and city (0139, audit 16 §8.7).
        if (fleetCards) item(key = "regions") { AdminRegionCard(session) }
        // Where the phones place new destinations and how fast (0119): the first-time share and the lookup time, per city.
        if (fleetCards) failedCard(places, "places", { stringResource(R.string.pl_title) }) { reload++ }
        if (fleetCards) places?.getOrNull()?.let { p ->
            item(key = "places") {
                SabbaqCard(title = stringResource(R.string.pl_title), subtitle = stringResource(R.string.pl_sub, p.days),
                    modifier = Modifier.testTag("admin-stats-places")) {
                    val t = p.total
                    if (t.addresses == 0 && t.lookups == 0) {
                        Text(stringResource(R.string.pl_none), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        AdminFact(stringResource(R.string.pl_addresses), stringResource(R.string.pl_addresses_value, t.addresses, p.drivers))
                        AdminFact(stringResource(R.string.pl_firm), stringResource(R.string.pl_pct_of, t.firmPct, t.firm))
                        // The district outlines' share on its own (audit 29 M-03): «firm» counts it with names and codes.
                        AdminFact(stringResource(R.string.pl_district), stringResource(R.string.pl_pct_of,
                            if (t.addresses == 0) 0 else t.district * 100 / t.addresses, t.district))
                        AdminFact(stringResource(R.string.pl_fuzzy), stringResource(R.string.pl_pct_of, t.fuzzyPct, t.fuzzy))
                        AdminFact(stringResource(R.string.pl_unplaced), stringResource(R.string.pl_pct_of, t.nonePct, t.none))
                        HorizontalDivider()
                        AdminFact(stringResource(R.string.pl_fast), stringResource(R.string.pl_pct_of, t.fastPct, t.lookups))
                        Text(stringResource(R.string.pl_bands, t.under1, t.under5, t.under20, t.over20), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (p.cities.size > 1 || p.cities.firstOrNull()?.city == "unknown") {
                            HorizontalDivider()
                            Text(stringResource(R.string.pl_by_city), style = MaterialTheme.typography.titleSmall)
                            val context = androidx.compose.ui.platform.LocalContext.current
                            p.cities.forEach { c ->
                                AdminFact(app.sabbaq.admin.PlaceLookupReport.cityLabel(c.city) { id -> app.sabbaq.service.maps.MapPackStore.cityName(context, id) },
                                    stringResource(R.string.pl_city_value, c.firmPct, c.nonePct, c.addresses, c.drivers))
                            }
                        }
                    }
                    Text(stringResource(R.string.pl_waits_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (fleetCards) failedCard(server, "server", { stringResource(R.string.ad_server_and_database) }) { reload++ }
        if (fleetCards) server?.getOrNull()?.let { sv ->
            item(key = "server") {
                SabbaqCard(title = stringResource(R.string.ad_server_and_database)) {
                    remember(sv) { app.sabbaq.admin.ServerHealth.measures(sv) }.forEachIndexed { i, m ->
                        if (i > 0) HorizontalDivider()
                        MeasureRow(m) { target -> go(target) }
                    }
                    HorizontalDivider()
                    Text(stringResource(R.string.ad_largest_tables), style = MaterialTheme.typography.titleSmall)
                    sv.tables.take(5).forEach { (name, bytes, rows) ->
                        AdminFact(name, "${app.sabbaq.admin.ServerHealth.mb(bytes)} · " + (stringResource(R.string.ad_rows, rows)), ltr = true)
                    }
                    if (sv.storage.isNotEmpty()) Text(stringResource(R.string.ad_files), style = MaterialTheme.typography.titleSmall)
                    sv.storage.forEach { (bucket, files, bytes) ->
                        AdminFact(bucket, "${app.sabbaq.admin.ServerHealth.mb(bytes)} · " + (stringResource(R.string.ad_files_2, files)), ltr = true)
                    }
                    Text(stringResource(if (app.sabbaq.admin.ServerHealth.freePlan(sv)) R.string.ad_accounts_sessions_supabase_free_plan else R.string.ad_accounts_sessions_plan, sv.accounts, sv.sessions),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    RotateInternalSecrets(session)
                }
            }
        }
        if (!fleetTab) failedCard(rideApps, "ride-apps", { stringResource(R.string.ad_ride_apps_the_drivers_use) }) { reload++ }
        if (s != null && !fleetTab) rideApps?.getOrNull()?.takeIf { it.version == s.version }?.let { ra ->
            item(key = "ride-apps") {
                SabbaqCard(title = stringResource(R.string.ad_ride_apps_the_drivers_use)) {
                    SabbaqMessage(app.sabbaq.admin.RideAppStats.focus(ra), tone = SabbaqTone.Info)
                    ra.apps.forEachIndexed { i, a ->
                        if (i > 0) HorizontalDivider()
                        Text(app.sabbaq.admin.RideAppStats.name(a.provider), style = MaterialTheme.typography.titleSmall)
                        AdminFact(stringResource(R.string.ad_installed_on), stringResource(R.string.ad_drivers_paying, a.installed, a.installedPaying))
                        if (a.unreadable > 0) AdminFact(stringResource(R.string.ad_where_sabbaq_cannot_read_it),
                            stringResource(R.string.ad_drivers_work_profile_or_dual, a.unreadable))
                        AdminFact(stringResource(R.string.ad_saw_offers), stringResource(R.string.ad_drivers_offers, a.seeingOffers, a.offers))
                        AdminFact(app.sabbaq.admin.RideAppStats.confirmedLabel(a), app.sabbaq.admin.RideAppStats.confirmedValue(a))
                        a.builds.forEach { b ->
                            AdminFact(app.sabbaq.admin.RideAppStats.buildLabel(b), app.sabbaq.admin.RideAppStats.buildValue(b))
                        }
                        if (a.versions.isNotEmpty()) AdminFact(stringResource(R.string.ad_versions),
                            a.versions.joinToString(" · ") { (v, n) -> "$v ($n)" }, ltr = true)
                    }
                    Text(stringResource(R.string.ad_of_active_drivers_reported_their, ra.reporting, ra.active, ra.multi),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (fleetCards) failedCard(autoheal, "autoheal", { stringResource(R.string.ad_the_engine_s_self_repair) }) { reload++ }
        if (fleetCards) autoheal?.getOrNull()?.let { (enabled, steps) ->
            item(key = "autoheal") {
                SabbaqCard(title = stringResource(R.string.ad_the_engine_s_self_repair)) {
                    Text(if (enabled) (stringResource(R.string.ad_on_when_a_ride_app))
                         else (stringResource(R.string.ad_off_2)), style = MaterialTheme.typography.bodySmall)
                    app.sabbaq.admin.EngineRepairRequest.waiting(steps).forEach { w ->
                        SabbaqMessage(stringResource(R.string.ad_needs_a_repair_copy_the, w.provider, w.version), tone = SabbaqTone.Error)
                        SabbaqButton(stringResource(R.string.ad_copy_the_request_for_claude), style = SabbaqButtonStyle.Secondary,
                            modifier = Modifier.testTag("admin-autoheal-copy"),
                            onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(app.sabbaq.admin.EngineRepairRequest.text(w))); copied = true })
                    }
                    if (copied) Text(stringResource(R.string.ad_request_copied), style = MaterialTheme.typography.bodySmall)
                    if (steps.isEmpty()) Text(stringResource(R.string.ad_the_engine_has_not_needed),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    steps.take(10).forEach { st ->
                        Text("${formatDateTime(st.at)} · ${st.provider} ${st.version} · ${st.label}" + (st.detail?.let { " · $it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (s != null && fleetCards && s.versions.isNotEmpty()) item(key = "versions") {
            SabbaqCard(title = stringResource(R.string.ad_versions_in_use_today)) {
                s.versions.forEach { (v, n) -> AdminFact(v, stringResource(R.string.ad_devices, n), ltr = true) }
                TextButton(onClick = { go(HomeTarget.Releases) }) { Text(stringResource(R.string.ad_manage_releases)) }
            }
        }
        if (s != null && !fleetTab && s.daily.size > 1) item(key = "daily") {
            SabbaqCard(title = stringResource(R.string.ad_day_by_day)) {
                s.daily.reversed().forEach { d ->
                    val p = d.period
                    Text(stringResource(R.string.ad_devices_offers_confirmed_crashes_kills, d.day, p.devices, p.offers, p.confirmed, p.taps, p.crashes, p.kills),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item(key = "refresh") {
            SabbaqButton(stringResource(app.sabbaq.R.string.sub_refresh), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, busy = busy,
                busyText = stringResource(R.string.ad_refreshing))
        }
    }
    StatsAsks(session, radarAsk, { radarAsk = null }, tuneAsk, { tuneAsk = null }) { reload++ }
}

/** The stats page's two confirmations (§8.3 block, §8.6 tuning), drawn by [AdminStatsSection]. */
@Composable
internal fun StatsAsks(session: AdminSession, radar: app.sabbaq.admin.RideAppRadar.Alert?, onRadarDone: () -> Unit, tune: Boolean?, onTuneDone: () -> Unit, reload: () -> Unit) {
    val ar = LocaleManager.isArabic()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    radar?.let { a ->
        AdminConfirm(stringResource(R.string.ad_engine_block_title), stringResource(R.string.ad_engine_block_q, app.sabbaq.admin.AdminFleet.appName(a.provider, ar), a.version),
            stringResource(R.string.ad_engine_block_btn), onConfirm = {
                onRadarDone()
                scope.launch {
                    // The active policy with a block profile for this version, saved and sent to every phone (as in the engine page).
                    val active = app.sabbaq.admin.AdminEngine.policies().getOrNull()?.firstOrNull { it.status == "active" }
                    val d = app.sabbaq.admin.AdminEngine.emergencyBlock(active, a.provider, a.version, ar) ?: return@launch
                    app.sabbaq.admin.AdminEngine.saveWithDrops(d).fold({ s ->
                        val v = s.version
                        if (v == null) AdminToast.show(failure(s.errors.joinToString("، ") { app.sabbaq.admin.AdminEngine.errorLabel(it) }))
                        else app.sabbaq.admin.AdminEngine.rollout(v, emptyList(), 100, null).fold({ r ->
                            AdminToast.show(if (r == null) success(if (ar) "أُرسل الحظر لكل الهواتف (السياسة $v)." else "The block went to every phone (policy $v).") else failure(app.sabbaq.admin.AdminEngine.rolloutErrorLabel(r.error)))
                            reload()
                        }, { AdminToast.show(session.failureOf(it, if (ar) "حُفظ الحظر ولم يُطرح." else "Saved but not sent.")) })
                    }, { AdminToast.show(session.failureOf(it, if (ar) "تعذر الحظر." else "Could not block.")) })
                }
            }, onDismiss = onRadarDone, destructive = true)
    }
    tune?.let { on ->
        AdminConfirm(stringResource(if (on) R.string.ad_tune_turn_on else R.string.ad_tune_turn_off), stringResource(if (on) R.string.ad_tune_on_q else R.string.ad_tune_off_q),
            stringResource(if (on) R.string.ad_tune_turn_on else R.string.ad_tune_turn_off), onConfirm = {
                onTuneDone()
                scope.launch {
                    AdminRepository.setTimingAutotune(on).fold({ AdminToast.show(success(if (ar) "حُفظ." else "Saved.")); reload() },
                        { AdminToast.show(session.failureOf(it, if (ar) "تعذر الحفظ." else "Could not save.")) })
                }
            }, onDismiss = onTuneDone)
    }
}

/** A card whose load failed: its title, that it could not load, and a retry; nothing while it loads or loaded. */
private fun <T> androidx.compose.foundation.lazy.LazyListScope.failedCard(
    result: Result<T>?, key: String, title: @Composable () -> String, retry: () -> Unit,
) {
    if (result?.isFailure != true) return
    item(key = key) {
        SabbaqCard(title = title(), modifier = Modifier.testTag("admin-stats-failed-$key")) {
            Text(stringResource(R.string.ad_load_failed_retry), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            SabbaqButton(stringResource(app.sabbaq.R.string.ss_retry), onClick = retry, style = SabbaqButtonStyle.Secondary)
        }
    }
}

// The drivers page's «monitoring» green: the same colour means «good» across the administration.
private val GoodGreen = androidx.compose.ui.graphics.Color(0xFF1E9E5A)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MeasureRow(m: AppStats.Measure, go: (HomeTarget) -> Unit) {
    val color = when (m.health) {
        AppStats.Health.GOOD -> GoodGreen
        AppStats.Health.WATCH -> MaterialTheme.colorScheme.tertiary
        AppStats.Health.BAD -> MaterialTheme.colorScheme.error
        AppStats.Health.NO_DATA -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val healthText = when (m.health) {
        AppStats.Health.GOOD -> stringResource(R.string.ad_good)
        AppStats.Health.WATCH -> stringResource(R.string.ad_watch)
        AppStats.Health.BAD -> stringResource(R.string.ad_needs_action)
        AppStats.Health.NO_DATA -> stringResource(R.string.ad_no_data)
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        // The value moves under a long name instead of being squeezed into a one-letter column beside it.
        androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(m.name, style = MaterialTheme.typography.titleSmall)
            Text("${m.value} · $healthText", style = MaterialTheme.typography.titleSmall, color = color)
        }
        m.before?.let { Text((stringResource(R.string.ad_before)) + it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Text(m.meaning, style = MaterialTheme.typography.bodySmall)
        if (m.health == AppStats.Health.BAD || m.health == AppStats.Health.WATCH) m.action?.let {
            Text((stringResource(R.string.ad_what_to_do)) + it, style = MaterialTheme.typography.bodySmall, color = color)
        }
        target(m.manage)?.let { (label, t) -> TextButton(onClick = { go(t) }) { Text(label) } }
    }
}

private fun target(m: AppStats.Manage): Pair<String, HomeTarget>? {
    val ar = LocaleManager.isArabic()
    return when (m) {
        AppStats.Manage.ENGINE -> (if (ar) "المحرك عن بعد" else "Remote engine") to HomeTarget.Engine
        AppStats.Manage.RELEASES -> (if (ar) "الإصدارات" else "Releases") to HomeTarget.Releases
        AppStats.Manage.LEARNING -> (if (ar) "التعلم وعيّنات الشاشات" else "Learning and screen samples") to HomeTarget.Learning
        AppStats.Manage.DEVICE_READINESS -> (if (ar) "إشعار للسائقين بخطوات البطارية" else "Notify drivers of the battery steps") to HomeTarget.GroupMessage
        AppStats.Manage.LOGIN -> (if (ar) "مشاكل الدخول" else "Sign-in problems") to HomeTarget.LoginProblems
        AppStats.Manage.DRIVERS -> (if (ar) "السائقون" else "Drivers") to HomeTarget.Drivers(DriverFilter.ALL)
        AppStats.Manage.NONE -> null
    }
}

/**
 * The database's internal secrets renewed (audit 13 §8.4): the new ones at once, the previous ones still accepted 10
 * minutes for a call already sent; asked first, a full administrator only.
 */
@Composable
private fun RotateInternalSecrets(session: AdminSession) {
    var asking by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var busy by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val done = stringResource(R.string.ad_rotate_secrets_done)
    val failed = stringResource(R.string.ad_rotate_secrets_failed)
    app.sabbaq.ui.SabbaqButton(stringResource(R.string.ad_rotate_secrets), busy = busy, onClick = { asking = true },
        modifier = Modifier.testTag("admin-rotate-secrets"))
    if (asking) androidx.compose.material3.AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text(stringResource(R.string.ad_rotate_secrets)) },
        text = { Text(stringResource(R.string.ad_rotate_secrets_q)) },
        confirmButton = { androidx.compose.material3.TextButton(onClick = {
            asking = false; busy = true
            scope.launch {
                session.call(failed, toast = true) { app.sabbaq.admin.AdminRepository.rotateInternalSecrets() }
                    .onSuccess { AdminToast.show(success(done)) }
                busy = false
            }
        }) { Text(stringResource(R.string.ad_rotate_secrets_confirm)) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { asking = false }) { Text(stringResource(app.sabbaq.R.string.ss_cancel)) } },
    )
}
