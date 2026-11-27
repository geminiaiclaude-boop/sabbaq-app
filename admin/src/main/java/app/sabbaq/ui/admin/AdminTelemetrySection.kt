package app.sabbaq.ui.admin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
        scope.launch {
            busy = true; notice = info((if (LocaleManager.isArabic()) "يجري تحميل خط سير العرض…" else "Loading the offer funnel…"))
            show(AdminRepository.diagnoseSupportId(id), (if (LocaleManager.isArabic()) "تعذر تحميل التشخيص. تحقق من الاتصال أو من صلاحية معرّف الدعم." else "Could not load the diagnosis. Check the connection or the support ID validity."))
            busy = false
        }
    }

    LaunchedEffect(AdminRequestTick.n) {
        when (val request = consume()) {
            is AdminRequest.DiagnoseDriver -> {
                busy = true; notice = info((if (LocaleManager.isArabic()) "يجري تحميل تشخيص ${request.name}…" else "Loading ${request.name}'s diagnosis…"))
                show(AdminRepository.diagnose(request.driverId), (if (LocaleManager.isArabic()) "تعذر تحميل تشخيص هذا السائق. تحقق من الاتصال." else "Could not load this driver's diagnosis. Check the connection."))
                busy = false
            }
            is AdminRequest.DiagnoseSupportId -> { supportId = request.supportId; search() }
            AdminRequest.LoginHealth -> {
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
            SabbaqCard(title = (if (LocaleManager.isArabic()) "تشخيص الشكوى" else "Diagnose complaint"),
                subtitle = (if (LocaleManager.isArabic()) "اضغط «تشخيص الشكوى» بجانب السائق في قسم السائقين، أو ابحث بمعرّف الدعم. لا تعرض هذه الصفحة نصوص العروض أو الموقع." else "Press \u00ab Diagnose complaint \u00bb next to the driver in the drivers section, or search by support ID. This page does not show offer text or location.")) {
                AdminField((if (LocaleManager.isArabic()) "معرّف الدعم" else "Support ID"), supportId, { supportId = it.trim() }, maxLength = 64, ltr = true, modifier = Modifier.testTag("admin-support-id"))
                SabbaqButton((if (LocaleManager.isArabic()) "بحث" else "Search"), onClick = ::search, busy = busy, busyText = (if (LocaleManager.isArabic()) "جارٍ التحميل…" else "Loading…"))
                SabbaqButton((if (LocaleManager.isArabic()) "نظرة الأسطول (24 ساعة)" else "Fleet overview (24 hours)"), style = SabbaqButtonStyle.Secondary, enabled = !busy, onClick = {
                    scope.launch {
                        busy = true
                        AdminRepository.overview().fold(
                            onSuccess = { view = TelemetryView.Fleet(it); failed = false; notice = success((if (LocaleManager.isArabic()) "تم تحميل نظرة الأسطول." else "Loaded the fleet overview.")) },
                            onFailure = { view = null; failed = true; notice = session.failureOf(it, (if (LocaleManager.isArabic()) "تعذر تحميل نظرة الأسطول." else "Could not load the fleet overview.")) },
                        )
                        busy = false
                    }
                })
                SabbaqButton((if (LocaleManager.isArabic()) "مشاكل الدخول (7 أيام)" else "Sign-in problems (7 days)"), style = SabbaqButtonStyle.Secondary, enabled = !busy,
                    modifier = Modifier.testTag("admin-login-health"), onClick = {
                    scope.launch {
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
            null -> if (failed) item(key = "none") { Text((if (LocaleManager.isArabic()) "لا تتوفر نتائج مؤكدة." else "No confirmed results available."), color = MaterialTheme.colorScheme.onSurfaceVariant) }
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
            AdminAction.REMOTE -> (if (LocaleManager.isArabic()) "يُصلح عن بعد بلا تحديث" else "Fixed remotely, no update")
            AdminAction.UPDATE -> (if (LocaleManager.isArabic()) "يحتاج تحديث التطبيق" else "Needs an app update")
            AdminAction.USER -> (if (LocaleManager.isArabic()) "وجّه المستخدم" else "Guide the user")
            AdminAction.NONE -> (if (LocaleManager.isArabic()) "الإجراء" else "Action")
        }
        SabbaqMessage((if (LocaleManager.isArabic()) "السبب: ${result.cause}\n$label: ${result.advice}" else "Cause: ${result.cause}\n$label: ${result.advice}"), tone = if (result.action == AdminAction.NONE) SabbaqTone.Success else SabbaqTone.Error)
    }
    if (result.events.isEmpty()) return
    item(key = "funnel") {
        SabbaqCard(title = (if (LocaleManager.isArabic()) "مراحل التوقف (المجموع خلال 7 أيام)" else "Stop stages (total over 7 days)")) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                result.funnel.forEach { Text("• ${funnelLine(it, withDevices = false)}", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
    item(key = "timeline-head") {
        Text((if (LocaleManager.isArabic()) "آخر الأحداث (${result.eventCount})" else "Latest events (${result.eventCount})"), style = MaterialTheme.typography.titleMedium)
        // The count is every event; the list is the newest of them (audit 05 M-08).
        if (result.eventCount > result.events.size) AdminCapNote(result.events.size, result.events.size)
    }
    itemsIndexed(result.events, key = { index, _ -> "e$index" }) { index, event ->
        Text(buildString {
            append("${index + 1}. "); append(formatDateTime(event.at)); append(" · "); append(AdminDiagnostics.stageLabel(event.stage))
            append(" · "); append(AdminDiagnostics.reasonLabel(event.stage, event.reason)); append(" ×"); append(event.count)
            append((if (LocaleManager.isArabic()) " · سبّاق " else " · Sabbaq ")); append(event.appVersion ?: (if (LocaleManager.isArabic()) "غير محدد" else "Not set")); append(" · " + app.sabbaq.admin.AdminFleet.appName(event.provider ?: "jeeny", LocaleManager.isArabic()) + " "); append(event.targetVersion ?: (if (LocaleManager.isArabic()) "غير معروف" else "Unknown"))
            event.latencyMs?.let { append(if (LocaleManager.isArabic()) " · زمن الاستجابة $it ملّي ثانية" else " · response time $it ms") }
        }, style = MaterialTheme.typography.bodySmall)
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
    itemsIndexed(result.groups, key = { index, _ -> "lg$index" }) { _, g ->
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
    itemsIndexed(result.recent, key = { index, _ -> "lr$index" }) { index, f ->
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
        (if (ar) " · ${b.devices} جهاز" else " · ${b.devices} devices")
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
        val (line, tone) = FleetOverview.headline(result)
        SabbaqMessage(line, tone = when (tone) {
            FleetOverview.Tone.GOOD -> SabbaqTone.Success
            FleetOverview.Tone.BAD -> SabbaqTone.Error
            else -> SabbaqTone.Info
        })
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
                FleetOverview.steps(p).forEachIndexed { i, step ->
                    if (i > 0) androidx.compose.material3.HorizontalDivider()
                    AdminFact(step.name, step.value)
                    Text(step.meaning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    if (result.reasons.isNotEmpty()) item(key = "fleet-reasons") {
        SabbaqCard(title = stringResource(R.string.ad_fo_reasons_title)) {
            result.reasons.groupBy { it.stage }.forEach { (stage, rows) ->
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
                    (if (LocaleManager.isArabic()) "زمن الاستجابة من ظهور الطلب إلى الضغط: الوسيط ${result.p50Ms} ملّي ثانية · 90% أسرع من ${result.p90Ms} ملّي ثانية (${result.samples} عينة)" else "Response time from order appearing to tap: median ${result.p50Ms} ms · 90% faster than ${result.p90Ms} ms (${result.samples} samples)")
                else (if (LocaleManager.isArabic()) "لا توجد عينات زمن استجابة بعد." else "No response-time samples yet."),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (result.byVersion.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(if (LocaleManager.isArabic()) "الرقم أعلاه من النسخ العاملة فقط؛ لكل نسخة:" else "The figure above counts the running builds only; per build:",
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
    itemsIndexed(result.devices, key = { index, _ -> "d$index" }) { _, device ->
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
