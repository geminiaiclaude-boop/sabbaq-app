package app.sabbaq.ui.admin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.verticalScroll
import app.sabbaq.LocaleManager
import app.sabbaq.admin.R
import app.sabbaq.admin.AdminConsole
import app.sabbaq.admin.AdminInputs
import app.sabbaq.admin.AdminRepository
import app.sabbaq.admin.DriverJourneys
import app.sabbaq.admin.JourneyDriver
import app.sabbaq.admin.JourneyReport
import app.sabbaq.admin.StuckDrivers
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import app.sabbaq.ui.SabbaqChip
import app.sabbaq.ui.SabbaqMessage
import app.sabbaq.ui.SabbaqTone
import app.sabbaq.admin.contacted
import java.util.UUID
import kotlinx.coroutines.launch

/** Guidance being sent: to one driver (editable text), or to every guidable driver of a stage (each its step's text). */
private data class GuideDraft(val stage: String?, val drivers: List<JourneyDriver>, val single: JourneyDriver?)

/**
 * «رحلة السائق» (owner, 2026-11-22): the «new driver's journey» card as a full page, merged with «السائقون العالقون».
 * Ten stages from sign-up to accepting steadily, each proven by the phone's telemetry; every number opens the drivers
 * behind it; each driver shows the step in their way now and how to reach them: WhatsApp with that step's message, a
 * call, or in-app guidance, to one driver or to every driver of a stage. Every contact is kept (0118).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdminJourneyPage(session: AdminSession, initialScope: String, onOpen: (String) -> Unit) {
    val ar = LocaleManager.isArabic()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var audience by rememberSaveable(initialScope) { mutableStateOf(initialScope) }
    var days by rememberSaveable { mutableIntStateOf(30) }
    var stage by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    var report by remember { mutableStateOf<JourneyReport?>(null) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var loading by remember { mutableStateOf(false) }
    var guide by remember { mutableStateOf<GuideDraft?>(null) }
    LaunchedEffect(audience, days, reload) {
        loading = true
        AdminRepository.journey(audience, days).fold(
            onSuccess = { report = it; notice = null },
            onFailure = { notice = session.failureOf(it, if (ar) "تعذر تحميل رحلة السائق. تحقق من الاتصال." else "Could not load the driver's journey. Check the connection.") },
        )
        loading = false
    }
    // Only the answer for the chips on screen is drawn: never one scope's drivers under another scope's chips.
    val r = report?.takeIf { it.scope == audience && (audience == DriverJourneys.ACTIVE || it.days == days) }
    val noName = stringResource(R.string.ad_stuck_no_name)
    val openFailed = stringResource(R.string.ad_whatsapp_open_failed)

    fun reach(d: JourneyDriver, channel: String, uri: String) {
        runCatching {
            context.startActivity(android.content.Intent(
                if (channel == "call") android.content.Intent.ACTION_DIAL else android.content.Intent.ACTION_VIEW, android.net.Uri.parse(uri)))
        }.onSuccess {
            // Recorded once the chat or the dialer opened: the driver's card then shows the contact.
            // Recorded on the server, then this driver's line updated here: the page is not read again (audit 19 H-02).
            scope.launch {
                AdminRepository.journeyContact(d.id, d.step, channel).fold(
                    { report = report?.let { r -> r.copy(drivers = r.drivers.map { if (it.id == d.id) it.contacted(channel) else it }) } },
                    { AdminToast.show(session.failureOf(it, if (app.sabbaq.LocaleManager.isArabic()) "فُتح التواصل لكن لم يُسجَّل في صفحته." else "The contact opened but was not recorded on the page.")) })
            }
        }.onFailure { AdminToast.show(failure(openFailed)) }
    }

    // Picking a stage moves the list to its drivers (audit 19 M-07: the tap seemed to do nothing).
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(stage) {
        if (stage == null) return@LaunchedEffect
        // The stages card was just tapped, so it (or the filter below it) is on screen; the stage's card comes right after.
        val seen = listState.layoutInfo.visibleItemsInfo
        val anchor = seen.firstOrNull { it.key == "filter" }?.index ?: seen.firstOrNull { it.key == "stages" }?.let { it.index + 1 } ?: return@LaunchedEffect
        runCatching { listState.animateScrollToItem(anchor + 1) }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("admin-journey"), state = listState, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "head") {
            SabbaqCard(title = stringResource(R.string.jr_title), subtitle = stringResource(R.string.jr_sub)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    DriverJourneys.PERIODS.forEach { d ->
                        SabbaqChip(selected = audience == DriverJourneys.NEW && days == d, onClick = { audience = DriverJourneys.NEW; days = d; stage = null },
                            modifier = Modifier.testTag("admin-journey-days-$d"), label = { Text(stringResource(R.string.jr_scope_new, d)) })
                    }
                    SabbaqChip(selected = audience == DriverJourneys.ACTIVE, onClick = { audience = DriverJourneys.ACTIVE; stage = null },
                        modifier = Modifier.testTag("admin-journey-active"), label = { Text(stringResource(R.string.jr_scope_active)) })
                }
                Text(stringResource(if (audience == DriverJourneys.ACTIVE) R.string.jr_scope_active_note else R.string.jr_scope_new_note),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                // A scope larger than the server's list: the counts are the newest drivers', said in words (audit 19 H-02).
                r?.total?.takeIf { it > r.drivers.size }?.let { total ->
                    Text(stringResource(R.string.jr_capped, r.drivers.size, total), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                }
                AdminNoticeLine(notice)
                if (notice != null && r == null) SabbaqButton(stringResource(app.sabbaq.R.string.ss_retry), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary)
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        if (r == null) return@LazyColumn
        val drivers = r.drivers
        val stages = DriverJourneys.stages(drivers)
        item(key = "summary") {
            SabbaqCard(title = stringResource(R.string.jr_summary)) {
                AdminFact(stringResource(R.string.jr_total), drivers.size.toString())
                AdminFact(DriverJourneys.stageLabel("continuing"), stages.last().let { "${it.reached} (${it.reachedPct}%)" })
                AdminFact(stringResource(R.string.jr_median), r.medianHoursToAccept?.let { stringResource(R.string.jr_hours, it.toString()) }
                    ?: stringResource(R.string.jr_median_none))
                AdminFact(stringResource(R.string.jr_contacted), DriverJourneys.contacted(drivers).toString())
                DriverJourneys.biggestStop(drivers)?.let { s ->
                    SabbaqMessage(stringResource(R.string.jr_biggest, DriverJourneys.stageLabel(s.stage), s.stoppedBefore) + " " + DriverJourneys.stageHint(s.stage),
                        tone = SabbaqTone.Error)
                }
            }
        }
        item(key = "stages") {
            SabbaqCard(title = stringResource(R.string.jr_steps), subtitle = stringResource(R.string.jr_steps_sub)) {
                stages.forEachIndexed { i, s ->
                    if (i > 0) HorizontalDivider()
                    Column(Modifier.fillMaxWidth().clickable(enabled = s.stoppedBefore > 0) { stage = s.stage }.padding(vertical = 4.dp)
                        .testTag("admin-journey-stage-${s.stage}"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(DriverJourneys.stageLabel(s.stage), style = MaterialTheme.typography.titleSmall,
                            color = if (stage == s.stage) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                        LinearProgressIndicator(progress = { s.reachedPct / 100f }, modifier = Modifier.fillMaxWidth())
                        Text(if (i == 0) stringResource(R.string.jr_stage_first, s.reached)
                            else stringResource(R.string.jr_stage_value, s.reached, s.reachedPct, s.stoppedBefore),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (s.stoppedBefore > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(stringResource(R.string.jr_stages_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item(key = "filter") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SabbaqChip(selected = stage == null, onClick = { stage = null },
                        label = { Text(stringResource(R.string.jr_filter_all, drivers.count { DriverJourneys.stoppedBefore(it) != null })) })
                    stages.filter { it.stoppedBefore > 0 }.forEach { s ->
                        SabbaqChip(selected = stage == s.stage, onClick = { stage = s.stage },
                            label = { Text(stringResource(R.string.jr_filter_stage, DriverJourneys.stageLabel(s.stage), s.stoppedBefore), maxLines = 1) })
                    }
                }
                AdminField(stringResource(R.string.jr_search), query, { query = it }, maxLength = 40)
            }
        }
        val current = stage
        val shown = DriverJourneys.filter(drivers, current, query)
        if (current != null) item(key = "stage-card") {
            val stopped = DriverJourneys.filter(drivers, current, "")
            val guidable = stopped.count(DriverJourneys::guidable)
            SabbaqCard(title = stringResource(R.string.jr_stopped_before, DriverJourneys.stageLabel(current)), modifier = Modifier.testTag("admin-journey-stage-card")) {
                Text(DriverJourneys.stageHint(current), style = MaterialTheme.typography.bodyMedium)
                DriverJourneys.guideGroups(stopped).forEach { (step, group) ->
                    AdminFact(StuckDrivers.stepLabel(step), group.size.toString())
                }
                SabbaqButton(stringResource(R.string.jr_guide_all, guidable), enabled = guidable > 0, modifier = Modifier.testTag("admin-journey-guide-all"),
                    onClick = { guide = GuideDraft(current, stopped, null) })
            }
        }
        if (shown.isEmpty()) item(key = "empty") {
            Text(stringResource(R.string.jr_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(shown, key = { it.id }) { d ->
            val name = d.name.ifBlank { noName }
            SabbaqCard(title = name, modifier = Modifier.testTag("admin-journey-driver")) {
                DriverJourneys.stoppedBefore(d)?.let { s ->
                    Text(stringResource(R.string.jr_stopped_before, DriverJourneys.stageLabel(s)), style = MaterialTheme.typography.titleSmall)
                }
                if (d.step == DriverJourneys.OK) SabbaqMessage(stringResource(R.string.ad_journey_all_done), tone = SabbaqTone.Success)
                else {
                    SabbaqMessage(stringResource(R.string.jr_in_the_way, StuckDrivers.stepLabel(d.step)), tone = SabbaqTone.Error)
                    Text(StuckDrivers.advice(d.step), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                AdminFact(stringResource(R.string.ad_stuck_phone), d.phone?.let { "+" + app.sabbaq.admin.AdminInputs.digits(it) } ?: stringResource(R.string.ad_stuck_no_phone), ltr = true)
                AdminFact(stringResource(R.string.jr_plan), AdminConsole.planLabel(AdminConsole.plan(d.plan)) +
                    if (d.status == "banned" || d.status == "rejected") " · " + driverStatusLabel(d.status.orEmpty()) else "")
                AdminFact(stringResource(R.string.ad_stuck_joined), formatDateTime(d.createdAt) + " · " + DriverJourneys.ago(d.createdAt))
                AdminFact(stringResource(R.string.ad_stuck_last_seen), d.lastSeen?.let { DriverJourneys.ago(it) } ?: stringResource(R.string.jr_never_seen))
                d.firstAccept?.let { AdminFact(stringResource(R.string.jr_first_accept), formatDateTime(it)) }
                AdminFact(stringResource(R.string.jr_last_contact),
                    if (d.contactAt == null) stringResource(R.string.jr_never_contacted)
                    else stringResource(R.string.jr_contact_value, DriverJourneys.ago(d.contactAt), DriverJourneys.channelLabel(d.contactChannel),
                        StuckDrivers.stepLabel(d.contactStep.orEmpty()), d.contacts))
                val digits = (AdminInputs.whatsapp(d.phone.orEmpty()) as? AdminInputs.Whatsapp.Valid)?.digits
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (DriverJourneys.guidable(d)) {
                        if (digits != null) {
                            SabbaqButton(stringResource(R.string.jr_whatsapp), fillWidth = false, modifier = Modifier.testTag("admin-journey-whatsapp"),
                                onClick = { reach(d, "whatsapp", AdminInputs.whatsappLink(digits, StuckDrivers.driverMessage(d.step, name))) })
                            SabbaqButton(stringResource(R.string.ad_call_the_number), fillWidth = false, style = SabbaqButtonStyle.Secondary,
                                onClick = { reach(d, "call", "tel:+$digits") })
                        }
                        SabbaqButton(stringResource(R.string.jr_guide_one), fillWidth = false, style = SabbaqButtonStyle.Secondary,
                            modifier = Modifier.testTag("admin-journey-guide-one"), onClick = { guide = GuideDraft(null, listOf(d), d) })
                    }
                    SabbaqButton(stringResource(R.string.ad_stuck_driver_page), fillWidth = false, style = SabbaqButtonStyle.Text, onClick = { onOpen(d.id) })
                }
            }
        }
    }
    guide?.let { g -> GuideDialog(session, g, noName, onSent = { guide = null; reload++ }, onDismiss = { guide = null }) }
}

/**
 * The guidance before it is sent. To one driver: their step's guidance, editable, with the button that opens the place
 * of the step. To a stage: each step among its drivers gets that step's own guidance, as listed, in one send per step.
 */
@Composable
private fun GuideDialog(session: AdminSession, g: GuideDraft, noName: String, onSent: () -> Unit, onDismiss: () -> Unit) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    val groups = remember(g) { DriverJourneys.guideGroups(g.drivers) }
    // One id per step's send, kept with the dialog: a retry after a lost answer never sends twice.
    val clientIds = remember(g) { groups.associate { it.first to UUID.randomUUID().toString() } }
    // The groups already sent and how many each reached: a retry after a failure sends only the rest, and counts each
    // driver once (audit 05 N-07: the first group was counted again, and its title could not change any more).
    val sentGroups = remember(g) { androidx.compose.runtime.mutableStateMapOf<String, Int>() }
    val single = g.single
    var title by remember(g) { mutableStateOf(DriverJourneys.guideTitle()) }
    var body by remember(g) { mutableStateOf(single?.let { StuckDrivers.guidance(it.step) }.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val total = groups.sumOf { it.second.size }
    val textOk = title.trim().length in 2..80 && (single == null || body.trim().length in 2..500)
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.jr_guide_title)) },
        text = {
            // Scrolls: a stage of many steps and its error stay reachable on a small phone (audit 19 M-07).
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (single != null) {
                    Text(stringResource(R.string.jr_guide_to_one, single.name.ifBlank { noName }))
                    AdminField(stringResource(R.string.ad_title), title, { title = it }, maxLength = 80, enabled = !busy)
                    AdminField(stringResource(R.string.ad_text), body, { body = it }, maxLength = 500, singleLine = false, minLines = 3, enabled = !busy)
                } else {
                    Text(stringResource(R.string.jr_guide_to_all, total))
                    AdminField(stringResource(R.string.ad_title), title, { title = it }, maxLength = 80, enabled = !busy)
                    groups.forEach { (step, list) ->
                        Text(stringResource(R.string.jr_guide_group, StuckDrivers.stepLabel(step), list.size), style = MaterialTheme.typography.labelLarge)
                        Text(StuckDrivers.guidance(step), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && textOk && total > 0, modifier = Modifier.testTag("admin-journey-guide-send"), onClick = {
                scope.launch {
                    busy = true
                    var failedText: String? = null
                    for ((step, list) in groups) {
                        if (step in sentGroups) continue
                        val text = if (single != null) body else StuckDrivers.guidance(step)
                        AdminRepository.journeyGuide(list.map { it.id }, step, title, text, DriverJourneys.guideAction(step), clientIds.getValue(step)).fold(
                            { res -> if (res.error == null) sentGroups[step] = res.count else failedText = guideError(res.error, ar) },
                            { failedText = session.failureOf(it, if (ar) "تعذر إرسال الإرشاد." else "Could not send the guidance.").text },
                        )
                        if (failedText != null) break
                    }
                    busy = false
                    val sent = sentGroups.values.sum()
                    if (failedText == null) {
                        AdminToast.show(success(if (ar) "أُرسل الإرشاد إلى $sent؛ يصل إشعارًا على الجوال." else "Guidance sent to $sent; it arrives as a notification."))
                        onSent()
                    } else error = (if (sent > 0) (if (ar) "أُرسل إلى $sent ثم توقف: " else "Sent to $sent, then stopped: ") else "") + failedText
                }
            }) {
                Text(if (busy) stringResource(R.string.ad_working) else stringResource(R.string.jr_send, total))
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(app.sabbaq.R.string.ss_cancel)) } },
    )
}

private fun guideError(code: String, ar: Boolean): String = when (code) {
    "nobody" -> if (ar) "لا يوجد سائق يمكن إرشاده هنا (موقوف أو مرفوض)." else "No driver here can be guided (banned or rejected)."
    "bad_text" -> if (ar) "العنوان من 2 إلى 80 حرفًا والنص من 2 إلى 500." else "The title takes 2–80 characters and the text 2–500."
    else -> if (ar) "رفض الخادم الإرسال." else "The server refused the send."
}
