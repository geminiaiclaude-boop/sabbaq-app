package app.sabbaq.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.R
import app.sabbaq.admin.AdminInputs
import app.sabbaq.admin.AdminRepository
import app.sabbaq.admin.DriverJourney
import app.sabbaq.admin.StuckDrivers
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqCard
import app.sabbaq.ui.SabbaqChip
import app.sabbaq.ui.SabbaqMessage
import app.sabbaq.ui.SabbaqTone
import kotlinx.coroutines.launch

/**
 * Where the driver stands (owner, 2026-11-16): every step from opening Sabbaq to an accepted offer, done or missing,
 * the step they stopped at, what to tell them, and a WhatsApp message that tells them the way on. The same steps and
 * rules as «السائقون العالقون» (0086, 0092).
 */
@Composable
internal fun DriverJourneyCard(session: AdminSession, driverId: String, name: String, phone: String, reload: Int) {
    val context = LocalContext.current
    var journey by remember(driverId) { mutableStateOf<DriverJourney?>(null) }
    var failed by remember(driverId) { mutableStateOf(false) }
    var again by remember { mutableIntStateOf(0) }
    LaunchedEffect(driverId, reload, again) {
        AdminRepository.driverJourney(driverId).fold({ journey = it; failed = false }, { failed = journey == null })
    }
    SabbaqCard(title = stringResource(R.string.ad_journey_title), modifier = Modifier.testTag("admin-driver-journey")) {
        val j = journey
        when {
            j == null && failed -> {
                Text(stringResource(R.string.ad_journey_failed), color = MaterialTheme.colorScheme.error)
                SabbaqButton(stringResource(R.string.ss_retry), onClick = { again++ }, fillWidth = false)
            }
            j == null -> Text(stringResource(R.string.ref_loading))
            j.step == "ok" -> SabbaqMessage(stringResource(R.string.ad_journey_all_done), tone = SabbaqTone.Success)
            else -> {
                SabbaqMessage(stringResource(R.string.ad_journey_stopped_at, StuckDrivers.stepLabel(j.step)), tone = SabbaqTone.Error)
                Text(StuckDrivers.advice(j.step), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.ad_journey_left, j.remaining.size), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        j?.let { known ->
            StuckDrivers.STEPS.forEach { step ->
                val done = known.done[step] == true
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (done) "✓" else if (step == known.step) "●" else "○", modifier = Modifier.width(18.dp),
                        color = if (done) MaterialTheme.colorScheme.primary else if (step == known.step) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(StuckDrivers.doneLabel(step), style = MaterialTheme.typography.bodyMedium,
                        color = if (done) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            known.lastSeen?.let { AdminFact(stringResource(R.string.ad_last_seen), formatDateTime(it)) }
            // The way on, written for the driver, in a WhatsApp chat with their number.
            val digits = (AdminInputs.whatsapp(phone) as? AdminInputs.Whatsapp.Valid)?.digits
            if (known.step != "ok" && digits != null) {
                val message = StuckDrivers.driverMessage(known.step, name.ifBlank { stringResource(R.string.ad_stuck_no_name) })
                val failedText = stringResource(R.string.ad_whatsapp_open_failed)
                SabbaqButton(stringResource(R.string.ad_journey_whatsapp), modifier = Modifier.testTag("admin-journey-whatsapp"), onClick = {
                    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse(AdminInputs.whatsappLink(digits, message)))) }
                        .onFailure { AdminToast.show(failure(failedText)) }
                })
            }
        }
    }
}

/** An announcement only this driver receives (0092): the next time they open Sabbaq, as a popup in the middle. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun DriverAnnouncementCard(session: AdminSession, driverId: String, name: String) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var title by remember(driverId) { mutableStateOf("") }
    var body by remember(driverId) { mutableStateOf("") }
    var days by remember(driverId) { mutableStateOf<Int?>(7) }
    var busy by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    AdminNoticeLine(notice)
    SabbaqCard(title = stringResource(R.string.ad_driver_announce_title), subtitle = stringResource(R.string.ad_driver_announce_sub, name),
        modifier = Modifier.testTag("admin-driver-announce")) {
        AdminField(stringResource(R.string.ad_title), title, { title = it }, maxLength = app.sabbaq.notifications.Announcements.MAX_TITLE, enabled = !busy)
        AdminField(stringResource(R.string.ad_text), body, { body = it }, maxLength = app.sabbaq.notifications.Announcements.MAX_BODY,
            singleLine = false, minLines = 3, enabled = !busy)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf<Int?>(1, 3, 7, 30, null).forEach { d ->
                SabbaqChip(selected = days == d, onClick = { days = d }, enabled = !busy,
                    label = { Text(d?.let { stringResource(R.string.ad_days, it) } ?: stringResource(R.string.ad_until_stopped)) })
            }
        }
        SabbaqButton(stringResource(R.string.ad_driver_announce_send), enabled = !busy && title.isNotBlank(), busy = busy,
            busyText = stringResource(R.string.ad_broadcasting), modifier = Modifier.testTag("admin-driver-announce-send"), onClick = { asking = true })
    }
    if (asking) AdminConfirm(stringResource(R.string.ad_driver_announce_send), stringResource(R.string.ad_driver_announce_confirm, name),
        stringResource(R.string.ad_broadcast_3), onConfirm = {
            scope.launch {
                busy = true
                AdminRepository.announceToDriver(driverId, title, body, "campaign", days).fold({ error ->
                    if (error == null) {
                        notice = success(if (ar) "أُرسل الإعلان إلى $name؛ يظهر له مرة واحدة عند فتحه سبّاق." else "Sent to $name; it shows once when they open Sabbaq.")
                        title = ""; body = ""
                    } else notice = failure(AdminAnnouncements.errorText(error))
                }, { notice = session.failureOf(it, if (ar) "تعذر إرسال الإعلان." else "Could not send the announcement.") })
                busy = false
            }
        }, onDismiss = { asking = false })
}

/** Every expired subscription renewed at once: the days, how many accounts, then a yes (0092). */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun RenewExpiredDialog(session: AdminSession, onRenewed: (AdminNotice) -> Unit, onDismiss: () -> Unit) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var days by remember { mutableStateOf("30") }
    var count by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val n = days.toIntOrNull()?.takeIf { it in 1..365 }
    LaunchedEffect(Unit) {
        AdminRepository.renewExpired(30, apply = false).fold({ count = it }, { error = session.failureOf(it, if (ar) "تعذر عدّ الاشتراكات المنتهية." else "Could not count the expired subscriptions.").text })
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.ad_renew_expired)) },
        text = {
            androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(count?.let { stringResource(R.string.ad_renew_expired_count, it) } ?: stringResource(R.string.ref_loading))
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("7", "30", "90").forEach { v -> SabbaqChip(selected = days == v, onClick = { days = v }, label = { Text(v) }, enabled = !busy) }
                }
                AdminField(stringResource(R.string.ad_renew_expired_days), days, { days = it.filter(Char::isDigit).take(3) },
                    keyboard = KeyboardType.Number, enabled = !busy, error = if (n == null) stringResource(R.string.ad_renew_expired_days_bad) else null)
                Text(stringResource(R.string.ad_renew_expired_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && n != null && (count ?: 0) > 0, modifier = Modifier.testTag("admin-renew-expired-confirm"), onClick = {
                val d = n ?: return@TextButton
                scope.launch {
                    busy = true
                    AdminRepository.renewExpired(d, apply = true).fold({ done ->
                        onRenewed(success(if (ar) "جُدّد $done اشتراكًا $d يومًا، ووصل التجديد إلى جوالاتهم." else "Renewed $done subscriptions by $d days; their phones were told."))
                        onDismiss()
                    }, { error = session.failureOf(it, if (ar) "تعذر التجديد." else "Could not renew.").text })
                    busy = false
                }
            }) { Text(if (busy) stringResource(R.string.ad_working) else stringResource(R.string.ad_renew_expired_confirm, count ?: 0)) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.ss_cancel)) } },
    )
}

/**
 * Who a complaint's diagnosis is about (owner, 2026-11-17: «الإدارة لا تعرف السايق»): the name, phone, plan and account,
 * where they stopped, the device's build and last report, the driver's page, and the next step on WhatsApp.
 */
@Composable
internal fun DiagnosedDriverCard(d: app.sabbaq.admin.DiagnosedDriver, result: app.sabbaq.admin.AdminDiagnosis, open: (AdminRequest) -> Unit) {
    val context = LocalContext.current
    val name = d.name.ifBlank { stringResource(R.string.ad_stuck_no_name) }
    SabbaqCard(title = name, subtitle = stringResource(R.string.ad_dg_driver_sub), modifier = Modifier.testTag("admin-diagnosed-driver")) {
        d.phone?.let { AdminFact(stringResource(R.string.ad_dg_phone), it, ltr = true) }
        val plan = app.sabbaq.admin.AdminConsole.planLabel(app.sabbaq.admin.AdminConsole.plan(d.plan))
        val until = (d.proUntil ?: d.trialUntil)?.let { " · " + formatDateTime(it) } ?: ""
        AdminFact(stringResource(R.string.ad_dg_plan), plan + until)
        if (d.status == "banned" || d.status == "rejected") AdminFact(stringResource(R.string.ad_dg_account), stringResource(R.string.ad_dg_blocked))
        d.journey?.let { j ->
            if (j.step == "ok") SabbaqMessage(stringResource(R.string.ad_journey_all_done), tone = SabbaqTone.Success)
            else SabbaqMessage(stringResource(R.string.ad_journey_stopped_at, StuckDrivers.stepLabel(j.step)), tone = SabbaqTone.Error)
        }
        AdminFact(stringResource(R.string.ad_dg_device), (result.deviceBuild?.let { stringResource(R.string.ad_dg_build, it) } ?: "—") +
            (result.deviceSeen?.let { " · " + app.sabbaq.admin.FleetOverview.ago(it) } ?: ""))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SabbaqButton(stringResource(R.string.ad_dg_open_page), onClick = { open(AdminRequest.OpenDriver(d.id)) },
                modifier = Modifier.weight(1f).testTag("admin-diagnosed-open"))
            val digits = (AdminInputs.whatsapp(d.phone.orEmpty()) as? AdminInputs.Whatsapp.Valid)?.digits
            val step = d.journey?.step
            if (digits != null) {
                val message = if (step != null && step != "ok") StuckDrivers.driverMessage(step, name)
                    else stringResource(R.string.ad_whatsapp_driver_greeting, name)
                val failedText = stringResource(R.string.ad_whatsapp_open_failed)
                SabbaqButton(stringResource(R.string.ad_dg_whatsapp), style = app.sabbaq.ui.SabbaqButtonStyle.Secondary, modifier = Modifier.weight(1f), onClick = {
                    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse(AdminInputs.whatsappLink(digits, message)))) }
                        .onFailure { AdminToast.show(failure(failedText)) }
                })
            }
        }
    }
}
