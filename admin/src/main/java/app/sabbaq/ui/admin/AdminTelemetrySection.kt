package app.sabbaq.ui.admin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.admin.R
import app.sabbaq.admin.AdminAction
import app.sabbaq.admin.AdminBuildResponse
import app.sabbaq.admin.AdminDiagnosis
import app.sabbaq.admin.AdminDiagnostics
import app.sabbaq.admin.AdminFunnelRow
import app.sabbaq.admin.AdminLoginHealth
import app.sabbaq.admin.AdminOverview
import app.sabbaq.admin.LoginHealth
import app.sabbaq.admin.AdminRepository
import app.sabbaq.admin.FleetOverview
import androidx.compose.foundation.layout.fillMaxWidth
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import app.sabbaq.ui.SabbaqMessage
import app.sabbaq.ui.SabbaqTone
import kotlinx.coroutines.launch

private sealed interface TelemetryView {
    data class Diagnosis(val result: AdminDiagnosis) : TelemetryView
    data class Fleet(val result: AdminOverview) : TelemetryView
    data class Login(val result: AdminLoginHealth) : TelemetryView
}

/**
 * «تشخيص الشكاوى»: one driver's verdict (from «السائقون», a support conversation or a support id),
 * or the whole fleet over 24 hours. Only the metadata the server allows an admin is shown, never
 * offer text or location.
 */
@Composable
internal fun AdminTelemetrySection(session: AdminSession, consume: () -> AdminRequest?, open: (AdminRequest) -> Unit = {}) {
    val scope = rememberCoroutineScope()
    var supportId by rememberSaveable { mutableStateOf("") }
    var view by remember { mutableStateOf<TelemetryView?>(null) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    // One load at a time: the newest view asked wins (NAIVE-04).
    val latest = remember { app.sabbaq.admin.LatestJob() }

    fun show(result: Result<AdminDiagnosis>, fallback: String) {
        result.fold(
            onSuccess = { diagnosis ->
                diagnosis.correlationId?.let { supportId = it }
                view = TelemetryView.Diagnosis(diagnosis); failed = false
                notice = if (diagnosis.events.isEmpty()) info((if (LocaleManager.isArabic()) "اكتمل البحث." else "The search is complete.")) else success((if (LocaleManager.isArabic()) "تم تحميل بيانات metadata المسموح بها للمشرف." else "Loaded the metadata the admin is allowed to see."))
            },
            onFailure = { view = null; failed = true; notice = session.failureOf(it, fallback) },
        )
    }

    fun search() {
        val id = supportId.trim().lowercase()
        if (!AdminDiagnostics.SUPPORT_ID.matches(id)) {
            notice = failure((if (LocaleManager.isArabic()) "أدخل معرّف دعم سداسي عشري صحيحًا. لم تُرسل أي عملية." else "Enter a valid hexadecimal support ID. No operation was sent."))
            return
        }
        latest.launch(scope) {
            busy = true; notice = info((if (LocaleManager.isArabic()) "يجري تحميل خط سير العرض…" else "Loading the offer funnel…"))
            show(AdminRepository.diagnoseSupportId(id), (if (LocaleManager.isArabic()) "تعذر تحميل التشخيص. تحقق من الاتصال أو من صلاحية معرّف الدعم." else "Could not load the diagnosis. Check the connection or the support ID validity."))
            busy = false
        }
    }

    LaunchedEffect(AdminRequestTick.n) {
        when (val request = consume()) {
            is AdminRequest.DiagnoseDriver -> latest.launch(scope) {
                busy = true; notice = info((if (LocaleManager.isArabic()) "يجري تحميل تشخيص ${request.name}…" else "Loading ${request.name}'s diagnosis…"))
                show(AdminRepository.diagnose(request.driverId), (if (LocaleManager.isArabic()) "تعذر تحميل تشخيص هذا السائق. تحقق من الاتصال." else "Could not load this driver's diagnosis. Check the connection."))
                busy = false
            }
            is AdminRequest.DiagnoseSupportId -> { supportId = request.supportId; search() }
            AdminRequest.LoginHealth -> latest.launch(scope) {
                busy = true
                AdminRepository.loginHealth().fold(
                    onSuccess = { view = TelemetryView.Login(it); failed = false },
                    onFailure = { view = null; failed = true; notice = session.failureOf(it, (if (LocaleManager.isArabic()) "تعذر تحميل مشاكل الدخول." else "Could not load the sign-in problems.")) },
                )
                busy = false
            }
            else -> Unit
        }
    }

    LazyColumn(Modifier.fillMaxSize().testTag("admin-telemetry"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "form") {
            SabbaqCard(title = (stringResource(R.string.ad_tl_1)),
                subtitle = (stringResource(R.string.ad_tl_2))) {
                AdminField((stringResource(R.string.ad_tl_3)), supportId, { supportId = it.trim() }, maxLength = 64, ltr = true, modifier = Modifier.testTag("admin-support-id"))
                SabbaqButton((stringResource(R.string.ad_tl_4)), onClick = ::search, busy = busy, busyText = (stringResource(R.string.ad_tl_5)))
                SabbaqButton((stringResource(R.string.ad_tl_6)), style = SabbaqButtonStyle.Secondary, enabled = !busy, onClick = {
                    latest.launch(scope) {
                        busy = true
                        AdminRepository.overview().fold(
                            onSuccess = { view = TelemetryView.Fleet(it); failed = false; notice = success((if (LocaleManager.isArabic()) "تم تحميل نظرة الأسطول." else "Loaded the fleet overview.")) },
                            onFailure = { view = null; failed = true; notice = session.failureOf(it, (if (LocaleManager.isArabic()) "تعذر تحميل نظرة الأسطول." else "Could not load the fleet overview.")) },
                        )
                        busy = false
                    }
                })
                SabbaqButton((stringResource(R.string.ad_tl_7)), style = SabbaqButtonStyle.Secondary, enabled = !busy,
                    modifier = Modifier.testTag("admin-login-health"), onClick = {
                    latest.launch(scope) {
                        busy = true
                        AdminRepository.loginHealth().fold(
                            onSuccess = { view = TelemetryView.Login(it); failed = false; notice = null },
                            onFailure = { view = null; failed = true; notice = session.failureOf(it, (if (LocaleManager.isArabic()) "تعذر تحميل مشاكل الدخول." else "Could not load the sign-in problems.")) },
                        )
                        busy = false
                    }
                })
                AdminNoticeLine(notice)
            }
        }
        if (session.role == AdminRoles.FULL) item(key = "blocklist") { BlocklistInspectCard(session) }
        when (val current = view) {
            is TelemetryView.Diagnosis -> diagnosisItems(current.result, open)
            is TelemetryView.Fleet -> fleetItems(current.result, onDiagnose = { id -> supportId = id; search() })
            // A failed sign-in with a support id opens that phone's diagnosis (audit 19 §8.10).
            is TelemetryView.Login -> loginItems(current.result) { id -> supportId = id; search() }
            null -> if (failed) item(key = "none") { Text((stringResource(R.string.ad_tl_8)), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

private fun funnelLine(row: AdminFunnelRow, withDevices: Boolean): String = buildString {
    append(AdminDiagnostics.stageLabel(row.stage)); append(" · "); append(AdminDiagnostics.reasonLabel(row.stage, row.reason)); append(" · "); append(row.count)
    if (withDevices) { append((if (LocaleManager.isArabic()) " حدث · " else " events · ")); append(row.devices ?: 0); append((if (LocaleManager.isArabic()) " جهاز" else " devices")) }
    row.detail?.let { append(" · "); append(it) }
}

private fun androidx.compose.foundation.lazy.LazyListScope.diagnosisItems(result: AdminDiagnosis, open: (AdminRequest) -> Unit) {
    // Who the complaint is about, first (owner, 2026-11-17: the search showed a general line and not the driver).
    result.driver?.let { d -> item(key = "driver") { DiagnosedDriverCard(d, result, open) } }
    item(key = "verdict") {
        val label = when (result.action) {
            // Reading failures are repaired remotely (review admin #33, #40); an update only for a crash or a build fault.
            AdminAction.REMOTE -> (stringResource(R.string.ad_tl_9))
            AdminAction.UPDATE -> (stringResource(R.string.ad_tl_10))
            AdminAction.USER -> (stringResource(R.string.ad_tl_11))
            AdminAction.NONE -> (stringResource(R.string.ad_tl_12))
        }
        SabbaqMessage((stringResource(R.string.ad_tl_13, (result.cause).toString(), (label).toString(), (result.advice).toString())), tone = if (result.action == AdminAction.NONE) SabbaqTone.Success else SabbaqTone.Error)
    }
    // The whole diagnosis as text to copy or share with Claude Code (§8.8).
    item(key = "snapshot") {
        val context = androidx.compose.ui.platform.LocalContext.current
        val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            androidx.compose.material3.TextButton(onClick = {
                clipboard.setText(androidx.compose.ui.text.AnnotatedString(AdminDiagnostics.snapshot(result)))
                AdminToast.show(info(if (LocaleManager.isArabic()) "نُسخت لقطة التشخيص." else "The diagnosis snapshot was copied."))
            }) { Text(stringResource(R.string.ad_snapshot_copy)) }
            androidx.compose.material3.TextButton(onClick = {
                runCatching { context.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/markdown"; putExtra(android.content.Intent.EXTRA_TEXT, AdminDiagnostics.snapshot(result)) }, null)) }
            }) { Text(stringResource(R.string.ad_snapshot_share)) }
        }
    }
    // Each ride app on its own line for a driver on several (audit 21 NAIVE-01).
    val apps = AdminDiagnostics.appLines(result.events)
    if (apps.isNotEmpty()) item(key = "per-app") {
        SabbaqCard(title = stringResource(R.string.ad_diag_per_app)) {
            apps.forEach { (name, line) -> AdminFact(name, line) }
        }
    }
    // The week's stages show even when the newest events are none (audit 21 MED-02).
    if (result.funnel.isNotEmpty()) item(key = "funnel") {
        SabbaqCard(title = (stringResource(R.string.ad_tl_14))) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                result.funnel.forEach { Text("• ${funnelLine(it, withDevices = false)}", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
    if (result.events.isEmpty()) return
    item(key = "timeline-head") {
        Text((stringResource(R.string.ad_tl_15, (result.eventCount).toString())), style = MaterialTheme.typography.titleMedium)
        // The count is every event; the list is the newest of them (audit 05 M-08).
        if (result.eventCount > result.events.size) AdminCapNote(result.events.size, result.events.size)
    }
    itemsIndexed(stableKeys(result.events, "e") { "${it.atRaw}|${it.stage}|${it.reason}" }, key = { _, k -> k.first }) { index, (_, event) ->
        Text(buildString {
            append("${index + 1}. "); append(formatDateTime(event.at)); append(" · "); append(AdminDiagnostics.stageLabel(event.stage))
            append(" · "); append(AdminDiagnostics.reasonLabel(event.stage, event.reason)); append(" ×"); append(event.count)
            append((stringResource(R.string.ad_tl_16))); append(event.appVersion?.let(::ltr) ?: (stringResource(R.string.ad_tl_17))); 
            // A ride app only on the events of one: Sabbaq's own (heartbeat, crash, pause) were labelled «Jeeny unknown».
            event.provider?.takeIf { it.isNotBlank() && it != "sabbaq" }?.let { p ->
                append(" · " + app.sabbaq.admin.AdminFleet.appName(p, LocaleManager.isArabic()) + " "); append(event.targetVersion?.let(::ltr) ?: (stringResource(R.string.ad_tl_18)))
            }
            event.latencyMs?.let { append(stringResource(R.string.ad_tl_19, (it).toString())) }
        }, style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * Keys that stay with their row when a list is filtered or refreshed (audit 21 MED-02: the row number moved every key),
 * unique for repeated rows by their count.
 */
internal fun <T> stableKeys(list: List<T>, prefix: String, id: (T) -> String): List<Pair<String, T>> {
    val seen = HashMap<String, Int>()
    return list.map { item ->
        val base = prefix + ":" + id(item)
        val n = (seen[base] ?: 0) + 1
        seen[base] = n
        (if (n == 1) base else "$base#$n") to item
    }
}

/** «مشاكل الدخول»: the state of sign-in in one line, who must act for each cause, and the latest failures. */
private fun androidx.compose.foundation.lazy.LazyListScope.loginItems(result: AdminLoginHealth, onDiagnose: (String) -> Unit = {}) {
    item(key = "login-head") {
        val headline = LoginHealth.headline(result)
        when {
            headline != null -> SabbaqMessage(headline, tone = SabbaqTone.Error)
            result.groups.isEmpty() -> SabbaqMessage(stringResource(R.string.ad_no_phone_reported_a_failed), tone = SabbaqTone.Success)
            else -> SabbaqMessage(stringResource(R.string.ad_the_failures_below_are_individual), tone = SabbaqTone.Info)
        }
    }
    item(key = "login-signins") {
        val s = result.signins
        SabbaqCard(title = stringResource(R.string.ad_successful_sign_ins)) {
            Text(stringResource(R.string.ad_google_accounts_phone_accounts, s.googleUsers, s.phoneUsers), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.ad_last_google_sign_in, formatDateTime(s.lastGoogle)), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.ad_phone_sign_in_last_at,
                s.lastPhone?.let(::formatDateTime) ?: stringResource(R.string.ad_sign_in_never)), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.ad_last_24_hours_sign_ins, s.signins24h, s.new24h), style = MaterialTheme.typography.bodySmall)
        }
    }
    result.phoneAccess?.let { p ->
        item(key = "login-phone-access") {
            SabbaqCard(title = stringResource(R.string.ad_phone_access_day)) {
                Text(stringResource(R.string.ad_phone_access_counts, p.byOutcome["login"] ?: 0, p.byOutcome["register"] ?: 0, p.failures, p.senders),
                    style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.ad_phone_access_wrong, p.byOutcome["wrong_password"] ?: 0, p.byOutcome["wrong_reset"] ?: 0,
                    p.byOutcome["check_unknown"] ?: 0), style = MaterialTheme.typography.bodySmall)
                if (p.resetsUsed > 0) Text(stringResource(R.string.ad_phone_access_resets, p.resetsUsed), style = MaterialTheme.typography.bodySmall)
                if (p.limitedSenders > 0) app.sabbaq.ui.SabbaqMessage(stringResource(R.string.ad_phone_access_limited, p.limitedSenders),
                    tone = app.sabbaq.ui.SabbaqTone.Error)
            }
        }
    }
    itemsIndexed(stableKeys(result.groups, "lg") { "${it.stage}|${it.code}|${it.http}|${it.providerCode}" }, key = { _, k -> k.first }) { _, (_, g) ->
        val e = LoginHealth.explain(g.stage, g.code, g.http, g.providerCode, g.detail)
        SabbaqCard(title = stringResource(R.string.ad_times_devices, LoginHealth.stageLabel(g.stage), g.count, g.devices),
            destructive = e.who == LoginHealth.Who.SERVER || e.who == LoginHealth.Who.PROVIDER || e.who == LoginHealth.Who.SETTINGS) {
            Text(e.cause, style = MaterialTheme.typography.bodyMedium)
            Text((stringResource(R.string.ad_who_2)) + LoginHealth.whoLabel(e.who), style = MaterialTheme.typography.bodySmall)
            Text((stringResource(R.string.ad_what_to_do)) + e.action, style = MaterialTheme.typography.bodySmall)
            Text((stringResource(R.string.ad_last)) + formatDateTime(g.lastAt) + (g.appVersion?.let { stringResource(R.string.ad_sabbaq, it) } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // The text comes from an anonymous phone: shown as its report, never as Sabbaq's advice.
            Text("${g.code} · HTTP ${g.http}" + (g.providerCode?.let { " · $it" } ?: "") +
                (g.detail?.let { (stringResource(R.string.ad_text_the_phone_sent_unverified)) + it + "»" } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (result.recent.isNotEmpty()) item(key = "login-recent-head") {
        Text(stringResource(R.string.ad_latest_failed_attempts_search_by), style = MaterialTheme.typography.titleMedium)
    }
    itemsIndexed(stableKeys(result.recent, "lr") { "${it.at}|${it.stage}|${it.supportId}" }, key = { _, k -> k.first }) { index, (_, f) ->
        val id = f.supportId?.takeIf(app.sabbaq.admin.AdminDiagnostics.SUPPORT_ID::matches)
        Text(modifier = if (id != null) Modifier.clickable { onDiagnose(id) } else Modifier, text = buildString {
            append("${index + 1}. "); append(formatDateTime(f.at)); append(" · "); append(LoginHealth.stageLabel(f.stage)); append(" · "); append(f.code)
            f.supportId?.let { append(stringResource(R.string.ad_support_id)); append(it) }
            f.maker?.let { append(" · "); append(it) }
            f.sdk?.let { append(" · Android SDK "); append(it) }
            f.appVersion?.let { append(stringResource(R.string.ad_sabbaq_2)); append(it) }
        }, style = MaterialTheme.typography.bodySmall)
    }
}

internal fun buildResponseLine(b: AdminBuildResponse): String {
    val ar = LocaleManager.isArabic()
    val head = (if (ar) "سبّاق ${b.appVersion}" else "Sabbaq ${b.appVersion}") +
        (if (b.running) "" else if (ar) " (أوقفها التحديث الإجباري)" else " (stopped by the forced update)") +
        " · " + app.sabbaq.ui.ArabicCount.devices(b.devices.toLong())
    val time = if (b.samples > 0 && b.p50Ms != null && b.p90Ms != null)
        (if (ar) " · الوسيط ${b.p50Ms} م.ث · 90% أسرع من ${b.p90Ms} م.ث (${b.samples} عينة)" else " · median ${b.p50Ms} ms · 90% under ${b.p90Ms} ms (${b.samples} samples)")
    else if (ar) " · بلا نقرات" else " · no taps"
    return head + time
}

/**
 * «نظرة الأسطول (24 ساعة)» (owner, 2026-11-17: «حسن عرضها بكل مفهوم وانتاجي»): the verdict, where the devices stand, the
 * offers' way and why offers stop, the tap time, then each device in words (a tap diagnoses it); the raw stage counts
 * of every build stay folded at the end.
 */
private fun androidx.compose.foundation.lazy.LazyListScope.fleetItems(result: AdminOverview, onDiagnose: (String) -> Unit) {
    item(key = "fleet-head") {
        val (line, tone) = androidx.compose.runtime.remember(result) { FleetOverview.headline(result) }
        SabbaqMessage(line, tone = when (tone) {
            FleetOverview.Tone.GOOD -> SabbaqTone.Success
            FleetOverview.Tone.BAD -> SabbaqTone.Error
            else -> SabbaqTone.Info
        })
    }
    // Each ride app on its own line (audit 21 HIGH-05.5): Bolt or Petra failing is not hidden behind Jeeny's numbers.
    if (result.byApp.isNotEmpty()) item(key = "fleet-apps") {
        SabbaqCard(title = stringResource(R.string.ad_fo_by_app)) {
            result.byApp.forEach { a ->
                Text(app.sabbaq.admin.AdminFleet.appName(a.provider, app.sabbaq.LocaleManager.isArabic()) + ": " + FleetOverview.appLine(a),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (FleetOverview.appTone(a) == FleetOverview.Tone.BAD) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
    result.states?.let { s ->
        item(key = "fleet-states") {
            SabbaqCard(title = stringResource(R.string.ad_fo_devices_title, s.devices)) {
                AdminFact(stringResource(R.string.ad_fo_monitoring), s.monitoring.toString())
                AdminFact(stringResource(R.string.ad_fo_online), s.online.toString())
                AdminFact(stringResource(R.string.ad_fo_offline), s.offline.toString())
                AdminFact(stringResource(R.string.ad_fo_a11y_off), s.a11yOff.toString())
                Text(stringResource(R.string.ad_fo_states_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    result.pipeline?.let { p ->
        item(key = "fleet-pipeline") {
            SabbaqCard(title = stringResource(R.string.ad_fo_pipeline_title)) {
                androidx.compose.runtime.remember(p) { FleetOverview.steps(p) }.forEachIndexed { i, step ->
                    if (i > 0) androidx.compose.material3.HorizontalDivider()
                    AdminFact(step.name, step.value)
                    Text(step.meaning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    if (result.reasons.isNotEmpty()) item(key = "fleet-reasons") {
        SabbaqCard(title = stringResource(R.string.ad_fo_reasons_title)) {
            androidx.compose.runtime.remember(result.reasons) { result.reasons.groupBy { it.stage } }.forEach { (stage, rows) ->
                Text(FleetOverview.reasonGroup(stage), style = MaterialTheme.typography.titleSmall)
                rows.forEach { r ->
                    Text("• " + AdminDiagnostics.reasonLabel(r.stage, r.reason) + " · " + stringResource(R.string.ad_fo_times_devices, r.count, r.devices ?: 0),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    item(key = "fleet") {
        SabbaqCard(title = stringResource(R.string.ad_fo_speed_title)) {
            Text(
                if (result.samples > 0 && result.p50Ms != null && result.p90Ms != null)
                    (stringResource(R.string.ad_tl_20, (result.p50Ms).toString(), (result.p90Ms).toString(), (result.samples).toString()))
                else (stringResource(R.string.ad_tl_21)),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (result.byVersion.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.ad_tl_22),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                result.byVersion.forEach { Text("• ${buildResponseLine(it)}", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
    if (result.devices.isNotEmpty()) item(key = "devices-head") {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.ad_fo_devices_list, result.devices.size), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.ad_fo_devices_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    itemsIndexed(stableKeys(result.devices, "d") { it.correlationId ?: "-" }, key = { _, k -> k.first }) { _, (_, device) ->
        val id = device.correlationId
        androidx.compose.material3.TextButton(onClick = { id?.let(onDiagnose) }, enabled = id != null,
            modifier = Modifier.fillMaxWidth().testTag("admin-fleet-device")) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(FleetOverview.deviceState(device), style = MaterialTheme.typography.bodyMedium)
                Text((id?.take(8) ?: "—") + stringResource(R.string.ad_sabbaq, device.appVersion ?: "—") + " · " + FleetOverview.ago(device.lastSeen),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (result.funnel.isNotEmpty()) item(key = "fleet-raw") {
        var open by rememberSaveable { mutableStateOf(false) }
        SabbaqCard(title = stringResource(R.string.ad_fo_raw_title)) {
            androidx.compose.material3.TextButton(onClick = { open = !open }) {
                Text(stringResource(if (open) R.string.ad_fo_raw_hide else R.string.ad_fo_raw_show))
            }
            if (open) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                result.funnel.forEach { Text("• ${funnelLine(it, withDevices = true)}", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}
