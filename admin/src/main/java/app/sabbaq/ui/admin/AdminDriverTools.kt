package app.sabbaq.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.size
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
import app.sabbaq.admin.R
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
internal fun DriverJourneyCard(session: AdminSession, driverId: String, name: String, phone: String, reload: Int,
                                prefetched: kotlinx.coroutines.Deferred<Result<DriverJourney?>>? = null) {
    val context = LocalContext.current
    var journey by remember(driverId) { mutableStateOf<DriverJourney?>(null) }
    var failed by remember(driverId) { mutableStateOf(false) }
    var again by remember { mutableIntStateOf(0) }
    val taken = remember(driverId) { mutableSetOf<Any>() }
    val journeyScope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(driverId, reload, again, prefetched) {
        // The page's read when it started one for this load (Gemini 279 #193), else its own.
        val read = takePrefetch(prefetched, taken)?.await() ?: AdminRepository.driverJourney(driverId)
        read.fold({ journey = it; failed = false }, {
            // A lost session locks the panel (audit 05 M-03); an older journey on screen stays and the failed refresh is
            // said (audit 19 M-06: it was swallowed).
            val notice = session.failureOf(it, if (LocaleManager.isArabic()) "تعذر تحديث «أين وصل السائق»." else "Could not refresh «where the driver got to».")
            failed = journey == null
            if (!failed) AdminToast.show(notice)
        })
    }
    SabbaqCard(title = stringResource(R.string.ad_journey_title), modifier = Modifier.testTag("admin-driver-journey")) {
        val j = journey
        when {
            j == null && failed -> {
                Text(stringResource(R.string.ad_journey_failed), color = MaterialTheme.colorScheme.error)
                SabbaqButton(stringResource(app.sabbaq.R.string.ss_retry), onClick = { again++ }, fillWidth = false)
            }
            j == null -> Text(stringResource(app.sabbaq.R.string.ref_loading))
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
                        // Recorded like the journeys page records it, so another administrator sees the contact (audit 19 M-06).
                        .onSuccess { journeyScope.launch {
                            session.call(app.sabbaq.admin.AdminText.get(R.string.ad_contact_not_recorded), toast = true) {
                                AdminRepository.journeyContact(driverId, known.step, "whatsapp")
                            }
                        } }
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
    // Kept while «diagnose the complaint» or another page is open, and per driver (review admin #14).
    var title by androidx.compose.runtime.saveable.rememberSaveable(driverId) { mutableStateOf("") }
    var body by androidx.compose.runtime.saveable.rememberSaveable(driverId) { mutableStateOf("") }
    var days by androidx.compose.runtime.saveable.rememberSaveable(driverId) { mutableStateOf<Int?>(7) }
    // The board's icons and a preview as the driver sees it (audit 19 N-05: «campaign» was fixed and nothing was shown).
    var icon by androidx.compose.runtime.saveable.rememberSaveable(driverId) { mutableStateOf("campaign") }
    // One id per draft: a send repeated after a lost answer is the same announcement (0141, audit 19 H-04).
    var sendId by androidx.compose.runtime.saveable.rememberSaveable(driverId) { mutableStateOf(AdminRepository.newClientId()) }
    var busy by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    AdminNoticeLine(notice)
    SabbaqCard(title = stringResource(R.string.ad_driver_announce_title), subtitle = stringResource(R.string.ad_driver_announce_sub, name),
        modifier = Modifier.testTag("admin-driver-announce")) {
        AdminField(stringResource(R.string.ad_title), title, { title = it; sendId = AdminRepository.newClientId() },
            maxLength = app.sabbaq.notifications.Announcements.MAX_TITLE, enabled = !busy)
        AdminField(stringResource(R.string.ad_text), body, { body = it; sendId = AdminRepository.newClientId() },
            maxLength = app.sabbaq.notifications.Announcements.MAX_BODY, singleLine = false, minLines = 3, enabled = !busy)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            app.sabbaq.notifications.Announcements.ICONS.forEach { name ->
                SabbaqChip(selected = icon == name, onClick = { icon = name; sendId = AdminRepository.newClientId() }, enabled = !busy,
                    label = { androidx.compose.material3.Icon(app.sabbaq.ui.announcementIcon(name), contentDescription = name, modifier = Modifier.size(20.dp)) })
            }
        }
        if (title.isNotBlank()) app.sabbaq.ui.AnnouncementCard(app.sabbaq.notifications.Announcement(0, title.trim(), body, icon, emptyList()),
            onButton = {}, onClose = {})
        // A title alone is allowed; said, so it is a choice.
        if (title.isNotBlank() && body.isBlank()) Text(stringResource(R.string.ad_driver_announce_no_body), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                AdminRepository.announceToDriver(driverId, title, body, icon, days, sendId).fold({ error ->
                    if (error == null) {
                        notice = success(if (ar) "أُرسل الإعلان إلى $name؛ يظهر له مرة واحدة عند فتحه سبّاق." else "Sent to $name; it shows once when they open Sabbaq.")
                        title = ""; body = ""; sendId = AdminRepository.newClientId()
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
    val n = app.sabbaq.admin.AdminInputs.normalizeDigits(days).trim().toIntOrNull()?.takeIf { it in 1..365 }
    LaunchedEffect(Unit) {
        AdminRepository.renewExpired(30, apply = false).fold({ count = it }, { error = session.failureOf(it, if (ar) "تعذر عدّ الاشتراكات المنتهية." else "Could not count the expired subscriptions.").text })
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.ad_renew_expired)) },
        text = {
            androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(count?.let { stringResource(R.string.ad_renew_expired_count, it) } ?: stringResource(app.sabbaq.R.string.ref_loading))
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("7", "30", "90").forEach { v -> SabbaqChip(selected = days == v, onClick = { days = v }, label = { Text(v) }, enabled = !busy) }
                }
                AdminField(stringResource(R.string.ad_renew_expired_days), days, { days = app.sabbaq.admin.AdminInputs.digits(it).take(3) },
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
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(app.sabbaq.R.string.ss_cancel)) } },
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

/**
 * «ملاحظات الإدارة» (0122): what an administrator learned or told this driver, with who wrote it and when, so the next
 * one does not ask again. Seen by administrators only; any administrator may remove a note, after asking.
 */
@Composable
internal fun DriverNotesCard(session: AdminSession, driverId: String, reload: Int,
                              prefetched: kotlinx.coroutines.Deferred<Result<List<AdminRepository.DriverNote>>>? = null) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var notes by remember(driverId) { mutableStateOf<List<AdminRepository.DriverNote>?>(null) }
    var failed by remember(driverId) { mutableStateOf(false) }
    var attempt by remember(driverId) { mutableIntStateOf(0) }
    var draft by androidx.compose.runtime.saveable.rememberSaveable(driverId) { mutableStateOf("") }
    var noteId by androidx.compose.runtime.saveable.rememberSaveable(driverId) { mutableStateOf(AdminRepository.newClientId()) }
    var busy by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<AdminRepository.DriverNote?>(null) }
    var message by remember { mutableStateOf<AdminNotice?>(null) }
    val taken = remember(driverId) { mutableSetOf<Any>() }
    LaunchedEffect(driverId, reload, attempt, prefetched) {
        failed = false
        // The page's read when it started one for this load (Gemini 279 #193), else its own.
        (takePrefetch(prefetched, taken)?.await() ?: AdminRepository.driverNotes(driverId)).fold({ notes = it }, { failed = true; message = session.failureOf(it, if (ar) "تعذر تحميل الملاحظات." else "Could not load the notes.") })
    }
    SabbaqCard(title = stringResource(R.string.ad_notes_title), modifier = Modifier.testTag("admin-driver-notes")) {
        Text(stringResource(R.string.ad_notes_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        androidx.compose.material3.OutlinedTextField(draft, { draft = it.take(AdminRepository.NOTE_MAX); noteId = AdminRepository.newClientId() }, minLines = 2,
            label = { Text(stringResource(R.string.ad_notes_field)) }, enabled = !busy,
            supportingText = { Text("${draft.length}/${AdminRepository.NOTE_MAX}") },
            modifier = Modifier.fillMaxWidth().testTag("admin-driver-note-field"))
        SabbaqButton(stringResource(R.string.ad_notes_add), enabled = draft.isNotBlank() && !busy, busy = busy,
            modifier = Modifier.testTag("admin-driver-note-add"), onClick = {
                scope.launch {
                    busy = true
                    AdminRepository.addDriverNote(driverId, draft, noteId).fold({ notes = it; draft = ""; noteId = AdminRepository.newClientId(); message = null },
                        { message = session.failureOf(it, if (ar) "لم تُحفظ الملاحظة." else "The note was not saved.") })
                    busy = false
                }
            })
        val list = notes
        when {
            list == null && failed -> TextButton(onClick = { attempt++ }) { Text(stringResource(app.sabbaq.R.string.ss_retry)) }
            list == null -> Text(stringResource(R.string.ad_notes_loading), style = MaterialTheme.typography.bodySmall)
            list.isEmpty() -> Text(stringResource(R.string.ad_notes_none), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> list.forEach { n ->
                Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    // A pinned note leads with its category (audit 19 §8.7).
                    if (n.pinned || n.category != null) Text(listOfNotNull(if (n.pinned) "📌" else null, n.category?.let { noteCategoryLabel(it) }).joinToString(" "),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text(n.body, style = MaterialTheme.typography.bodyMedium)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        SabbaqChip(selected = n.pinned, enabled = !busy, onClick = {
                            scope.launch { busy = true; AdminRepository.setNotePin(n.id, !n.pinned, n.category).fold({ notes = it }, { message = session.failureOf(it, if (ar) "لم يتغير التثبيت." else "The pin did not change.") }); busy = false }
                        }, label = { Text(stringResource(R.string.ad_note_pin)) })
                        AdminRepository.NOTE_CATEGORIES.forEach { c ->
                            SabbaqChip(selected = n.category == c, enabled = !busy, onClick = {
                                scope.launch { busy = true; AdminRepository.setNotePin(n.id, n.pinned, if (n.category == c) null else c).fold({ notes = it }, { message = session.failureOf(it, if (ar) "لم يتغير التصنيف." else "The category did not change.") }); busy = false }
                            }, label = { Text(noteCategoryLabel(c)) })
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(listOfNotNull(n.author ?: stringResource(R.string.ad_notes_removed_admin), n.at?.let { formatDateTime(it) }).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        TextButton(onClick = { removing = n }, enabled = !busy) {
                            Text(stringResource(app.sabbaq.R.string.sup_discard), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
        AdminNoticeLine(message)
    }
    removing?.let { n ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.ad_notes_remove_title)) },
            text = { Text(n.body) },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    scope.launch {
                        busy = true
                        AdminRepository.deleteDriverNote(n.id).fold({ notes = it }, {
                            message = session.failureOf(it, if (ar) "لم نتأكد من الحذف؛ أعد التحميل." else "We could not confirm the removal; reload.")
                        })
                        busy = false
                    }
                }) { Text(stringResource(app.sabbaq.R.string.sup_discard), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(app.sabbaq.R.string.ss_cancel)) } },
        )
    }
}

@Composable
internal fun noteCategoryLabel(c: String): String = stringResource(when (c) {
    "billing" -> R.string.ad_note_cat_billing
    "technical" -> R.string.ad_note_cat_technical
    "warning" -> R.string.ad_note_cat_warning
    else -> R.string.ad_note_cat_vip
})

/** «سجل السائق» (audit 19 §8.6): sign-up, the administration's actions, transfers, codes and contacts in time order. */
@Composable
internal fun DriverTimelineCard(session: AdminSession, driverId: String) {
    val scope = rememberCoroutineScope()
    var open by androidx.compose.runtime.saveable.rememberSaveable(driverId) { mutableStateOf(false) }
    var events by remember(driverId) { mutableStateOf<List<AdminRepository.TimelineEvent>?>(null) }
    var failed by remember(driverId) { mutableStateOf(false) }
    SabbaqCard(title = stringResource(R.string.ad_timeline_title), modifier = Modifier.testTag("admin-driver-timeline")) {
        if (!open) TextButton(onClick = {
            open = true
            scope.launch { AdminRepository.driverTimeline(driverId).fold({ events = it }, { failed = true; AdminToast.show(session.failureOf(it, "")) }) }
        }) { Text(stringResource(R.string.ad_timeline_show)) }
        else when {
            failed && events == null -> Text(stringResource(R.string.ad_load_failed_retry), color = MaterialTheme.colorScheme.error)
            events == null -> Text(stringResource(app.sabbaq.R.string.ref_loading))
            events!!.isEmpty() -> Text(stringResource(R.string.ad_timeline_empty))
            else -> {
                events!!.forEach { e ->
                    Text(listOfNotNull(e.at?.let(::formatDateTime), timelineLine(e), e.by).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                }
                // Older lines, a page of 100 at a time.
                if (events!!.size % 100 == 0) TextButton(onClick = {
                    val last = events!!.lastOrNull()?.at
                    scope.launch { AdminRepository.driverTimeline(driverId, last).onSuccess { more -> events = events.orEmpty() + more } }
                }) { Text(stringResource(R.string.ad_support_older)) }
            }
        }
    }
}

private fun timelineLine(e: AdminRepository.TimelineEvent): String {
    val ar = LocaleManager.isArabic()
    return when (e.kind) {
        "signup" -> if (ar) "سجّل في سبّاق" else "Signed up"
        "code" -> if (ar) "فعّل كودًا (${e.what} يومًا)" else "Redeemed a code (${e.what} days)"
        "payment" -> e.what.orEmpty().split(':').let { p ->
            val status = when (p.getOrNull(0)) { "approved" -> if (ar) "مقبول" else "approved"; "rejected" -> if (ar) "مرفوض" else "rejected"
                "refunded" -> if (ar) "مسترد" else "refunded"; "cancelled" -> if (ar) "ملغى" else "cancelled"; else -> if (ar) "قيد المراجعة" else "pending" }
            (if (ar) "طلب تحويل ${p.getOrNull(1)} شهر: " else "Transfer request, ${p.getOrNull(1)} months: ") + status
        }
        "contact" -> (if (ar) "تواصل: " else "Contact: ") + e.what.orEmpty().substringBefore(':')
        else -> app.sabbaq.admin.AdminControl.actionLabel(e.what.orEmpty())
    }
}

/** «سلامة الجوال» (0179; Gemini 279 #38): Google Play Integrity's verdict on the driver's phone, a signal only. */
@Composable
internal fun DeviceIntegrityCard(session: AdminSession, driverId: String, reload: Int) {
    val ar = LocaleManager.isArabic()
    var state by remember(driverId) { mutableStateOf<Result<app.sabbaq.admin.DeviceIntegrity?>?>(null) }
    var attempt by remember(driverId) { mutableIntStateOf(0) }
    LaunchedEffect(driverId, reload, attempt) { state = AdminRepository.driverIntegrity(driverId) }
    SabbaqCard(title = stringResource(R.string.ad_integrity_title), modifier = Modifier.testTag("admin-driver-integrity")) {
        Text(stringResource(R.string.ad_integrity_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val s = state
        when {
            s == null -> Text(stringResource(R.string.ad_integrity_loading), style = MaterialTheme.typography.bodySmall)
            s.isFailure -> {
                Text(session.failureOf(s.exceptionOrNull()!!, if (ar) "تعذر تحميل فحص الجوال." else "Could not load the phone check.").text,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                SabbaqButton(stringResource(R.string.ad_integrity_retry), onClick = { attempt++ })
            }
            else -> app.sabbaq.admin.DeviceIntegrity.lines(s.getOrNull()).forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}
