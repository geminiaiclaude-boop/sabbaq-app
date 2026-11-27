package app.sabbaq.ui.admin

import app.sabbaq.ui.SabbaqChip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.admin.R
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.res.stringResource
import app.sabbaq.admin.AdminControl
import app.sabbaq.admin.AdminNotification
import app.sabbaq.admin.DriverSegment
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import app.sabbaq.admin.AdminRepository
import app.sabbaq.network.SupabaseClient
import app.sabbaq.network.SupabaseClient.FeatureFailure
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import kotlinx.coroutines.launch

/**
 * «إشعارات السائقين»: a message to every driver (after an explicit confirmation) or to one driver
 * chosen from «السائقون». It shows in the app's notification centre and as a phone alert while
 * monitoring runs. Sent notifications list how many drivers read each, and can be withdrawn.
 */
@Composable
internal fun AdminNotificationsSection(session: AdminSession, consume: () -> AdminRequest?) {
    val scope = rememberCoroutineScope()
    var targetId by rememberSaveable { mutableStateOf<String?>(null) }
    var targetName by rememberSaveable { mutableStateOf<String?>(null) }
    var title by rememberSaveable { mutableStateOf("") }
    var body by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf("info") }
    var action by rememberSaveable { mutableStateOf("") }
    var expiry by rememberSaveable { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var sending by remember { mutableStateOf(false) }
    var confirmBroadcast by remember { mutableStateOf(false) }
    // One driver is asked like a group or everyone (audit 19 M-03: one tap sent it).
    var confirmDriver by remember { mutableStateOf(false) }
    var scheduledFailed by remember { mutableStateOf(false) }
    var cancellingId by remember { mutableStateOf<Long?>(null) }
    var sent by remember { mutableStateOf<List<AdminNotification>?>(null) }
    var listFailed by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var confirmDelete by remember { mutableStateOf<AdminNotification?>(null) }
    var segment by rememberSaveable { mutableStateOf<DriverSegment?>(null) }
    var segmentSize by remember { mutableStateOf<Int?>(null) }
    var confirmSegment by remember { mutableStateOf(false) }
    // One id per message, kept with the draft: a retry of the same message is the same message (review admin #36).
    var clientId by rememberSaveable { mutableStateOf(AdminRepository.newClientId()) }
    var draftKey by rememberSaveable { mutableStateOf("") }
    val nowKey = listOf(title, body, kind, action, expiry, targetId, segment).joinToString("\u0001")
    // The id is frozen while a send is on its way: nothing in the draft changes then (audit 19 H-06), and a retry is the
    // same message.
    LaunchedEffect(nowKey) { if (nowKey != draftKey && !sending) { draftKey = nowKey; clientId = AdminRepository.newClientId() } }
    LaunchedEffect(segment) {
        segmentSize = null
        // A count that failed is said: the confirmation then says the group's size is unknown, not «every driver».
        segment?.let { s -> AdminRepository.segmentCount(s).onSuccess { segmentSize = it }.onFailure {
            notice = session.failureOf(it, if (LocaleManager.isArabic()) "تعذر عدّ سائقي هذه المجموعة؛ الإرسال يصل إلى كل من فيها." else "Could not count this group's drivers; sending reaches everyone in it.")
        } }
    }
    var deleting by remember { mutableStateOf<String?>(null) }
    // Sent now or later (0123), and what waits to be sent.
    var later by rememberSaveable { mutableStateOf(false) }
    var day by rememberSaveable { mutableIntStateOf(1) }
    var time by rememberSaveable { mutableStateOf("09:00") }
    var scheduled by remember { mutableStateOf<List<AdminRepository.ScheduledNotification>?>(null) }
    var scheduledReload by remember { mutableIntStateOf(0) }
    var cancelling by remember { mutableStateOf<AdminRepository.ScheduledNotification?>(null) }
    LaunchedEffect(scheduledReload) {
        scheduledFailed = false
        // A failure is said in its own card with a retry (audit 19 M-03), not only as a passing message.
        AdminRepository.scheduledNotifications().fold({ scheduled = it }, {
            scheduledFailed = true
            notice = session.failureOf(it, if (LocaleManager.isArabic()) "تعذر تحميل الإشعارات المجدولة." else "Could not load the scheduled notifications.")
        })
    }
    fun laterAt(): java.time.Instant? = if (later) SendTime.at(day, time) else null
    fun schedule(target: String, driver: String?, s: DriverSegment?, at: java.time.Instant) {
        scope.launch {
            sending = true
            // The draft's id, apart from sending now's (another server function): sent twice, scheduled once.
            AdminRepository.scheduleNotification(target, driver, s?.wire, title, body, kind, action, expiry, at,
                java.util.UUID.nameUUIDFromBytes(("schedule:" + clientId).toByteArray()).toString()).fold(
                onSuccess = {
                    notice = success(if (LocaleManager.isArabic()) "جُدول الإشعار: يُرسل ${formatDateTime(at)}." else "Scheduled: sent ${formatDateTime(at)}.")
                    title = ""; body = ""; kind = "info"; action = ""; expiry = 0; targetId = null; targetName = null; later = false
                    scheduledReload++
                },
                onFailure = { notice = session.failureOf(it, if (LocaleManager.isArabic()) "تعذرت جدولة الإشعار." else "Could not schedule the notification.") },
            )
            sending = false
        }
    }

    val titleFocus = remember { FocusRequester() }
    LaunchedEffect(AdminRequestTick.n) {
        when (val r = consume()) {
            is AdminRequest.NotifyDriver -> { targetId = r.driverId; targetName = r.name; segment = null; runCatching { titleFocus.requestFocus() } }
            AdminRequest.NotifyGroup -> { targetId = null; targetName = null; segment = DriverSegment.EXPIRING }
            else -> Unit
        }
    }
    LaunchedEffect(reload) {
        listFailed = false
        AdminRepository.notifications().fold(
            onSuccess = { sent = it },
            onFailure = { session.failureOf(it, ""); listFailed = true },
        )
    }

    fun sendSegment(s: DriverSegment) {
        laterAt()?.let { schedule("segment", null, s, it); return }
        scope.launch {
            sending = true
            AdminRepository.notifySegment(s, title, body, kind, action, expiry, clientId).fold(
                onSuccess = { n ->
                    notice = success(if (LocaleManager.isArabic()) "أُرسل الإشعار إلى ${app.sabbaq.ui.ArabicCount.drivers(n.toInt())} (${AdminControl.segmentLabel(s)})." else "Sent to ${app.sabbaq.ui.ArabicCount.drivers(n.toInt())} (${AdminControl.segmentLabel(s)}).")
                    title = ""; body = ""; kind = "info"; action = ""; expiry = 0
                    reload++
                },
                onFailure = {
                    notice = if (SupabaseClient.featureFailureOf(it) == FeatureFailure.REJECTED) failure(if (LocaleManager.isArabic()) "رفض الخادم الإشعار: تحقق من العنوان والنص." else "The server rejected the notification: check the title and text.")
                    else session.failureOf(it, if (LocaleManager.isArabic()) "تعذر إرسال الإشعار." else "Could not send the notification.")
                },
            )
            sending = false
        }
    }

    fun send() {
        laterAt()?.let { schedule(if (targetId != null) "driver" else "all", targetId, null, it); return }
        scope.launch {
            sending = true
            val name = targetName
            AdminRepository.sendNotification(targetId, title, body, kind, action, expiry, clientId).fold(
                onSuccess = {
                    notice = success(if (targetId != null) (if (LocaleManager.isArabic()) "أُرسل الإشعار إلى $name." else "The notification was sent to $name.") else (if (LocaleManager.isArabic()) "أُرسل الإشعار لكل السائقين." else "The notification was sent to all drivers."))
                    title = ""; body = ""; kind = "info"; action = ""; expiry = 0; targetId = null; targetName = null
                    reload++
                },
                onFailure = {
                    notice = if (SupabaseClient.featureFailureOf(it) == FeatureFailure.REJECTED) failure((if (LocaleManager.isArabic()) "رفض الخادم الإشعار: تحقق من العنوان والنص والمستلم." else "The server rejected the notification: check the title, text and recipient."))
                    else session.failureOf(it, (if (LocaleManager.isArabic()) "تعذر إرسال الإشعار. تحقق من الاتصال ثم أعد المحاولة." else "Could not send the notification. Check the connection, then try again."))
                },
            )
            sending = false
        }
    }

    cancelling?.let { c ->
        AdminConfirm(stringResource(R.string.ad_scheduled_cancel_title), c.title, stringResource(app.sabbaq.R.string.ss_cancel), onConfirm = {
            if (cancellingId == c.id) return@AdminConfirm
            cancellingId = c.id
            scope.launch {
                AdminRepository.cancelScheduledNotification(c.id).fold(
                    { notice = success(if (LocaleManager.isArabic()) "أُلغي الإشعار المجدول." else "The scheduled notification was cancelled.") },
                    { notice = session.failureOf(it, if (LocaleManager.isArabic()) "لم نتأكد من الإلغاء؛ أعد التحميل." else "We could not confirm the cancellation; reload.") })
                cancellingId = null
                scheduledReload++
            }
        }, onDismiss = { cancelling = null })
    }

    LazyColumn(Modifier.fillMaxSize().testTag("admin-notifications"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "form") {
            SabbaqCard(title = (if (LocaleManager.isArabic()) "إرسال إشعار" else "Send a notification"), subtitle = (if (LocaleManager.isArabic()) "أرسل رسالة تظهر في مركز إشعارات التطبيق لكل السائقين أو لسائق واحد، وتصل كتنبيه على الجوال أثناء المتابعة." else "Send a message that appears in the app's notification center to all drivers or one driver, and arrives as a phone alert while monitoring runs.")) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text((if (LocaleManager.isArabic()) "المستلم:" else "Recipient:"), style = MaterialTheme.typography.labelLarge)
                    Text(targetName ?: segment?.let { AdminControl.segmentLabel(it) + (segmentSize?.let { n -> " (" + app.sabbaq.ui.ArabicCount.drivers(n.toInt()) + ")" } ?: "") }
                        ?: (if (LocaleManager.isArabic()) "كل السائقين" else "All drivers"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    if (targetId != null) TextButton(onClick = { targetId = null; targetName = null }) { Text((if (LocaleManager.isArabic()) "إرسال للجميع بدلًا من ذلك" else "Send to everyone instead")) }
                }
                if (targetId == null) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SabbaqChip(selected = segment == null, enabled = !sending, onClick = { segment = null }, label = { Text(if (LocaleManager.isArabic()) "كل السائقين" else "All drivers") })
                    DriverSegment.entries.forEach { s ->
                        SabbaqChip(selected = segment == s, enabled = !sending, onClick = { segment = s }, label = { Text(AdminControl.segmentLabel(s), maxLines = 1) },
                            modifier = Modifier.testTag("admin-segment-${s.wire}"))
                    }
                }
                Text((if (LocaleManager.isArabic()) "لاختيار سائق واحد اضغط «إرسال إشعار» بجانبه في قسم السائقين." else "To choose one driver, press \u00ab Send notification \u00bb next to them in the drivers section."), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                AdminField((if (LocaleManager.isArabic()) "العنوان" else "Title"), title, { title = it; error = null }, maxLength = 80, enabled = !sending, modifier = Modifier.testTag("admin-notification-title").focusRequester(titleFocus))
                AdminField((if (LocaleManager.isArabic()) "النص" else "Text"), body, { body = it; error = null }, maxLength = 500, singleLine = false, minLines = 3, enabled = !sending,
                    hint = "${body.length} / 500", modifier = Modifier.testTag("admin-notification-body"))
                AdminChoice((if (LocaleManager.isArabic()) "النوع" else "Kind"), AdminRepository.notificationKinds().toList(), kind, onSelect = { kind = it }, enabled = !sending)
                AdminChoice((if (LocaleManager.isArabic()) "زر في الإشعار" else "Button in the notification"), AdminRepository.notificationActions().toList(), action, onSelect = { action = it }, enabled = !sending)
                AdminChoice((if (LocaleManager.isArabic()) "ينتهي بعد" else "Expires after"), AdminRepository.notificationExpiry().toList(), expiry, onSelect = { expiry = it }, enabled = !sending)
                SendTimePicker(later, { later = it }, day, { day = it }, time, { time = it }, enabled = !sending)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                // A scheduled send says so and when, on the button and in its confirmation (audit 19 M-03).
                val at = if (later) SendTime.at(day, time) else null
                val whenText = at?.let { (if (LocaleManager.isArabic()) " في " else " at ") + formatFull(it) }.orEmpty()
                SabbaqButton(
                    (if (at != null) (if (LocaleManager.isArabic()) "جدولة " else "Schedule ") else "") + when {
                        targetId != null -> if (LocaleManager.isArabic()) "إرسال إلى $targetName" else "Send to $targetName"
                        segment != null -> if (LocaleManager.isArabic()) "إرسال إلى ${AdminControl.segmentLabel(segment!!)}" else "Send to ${AdminControl.segmentLabel(segment!!)}"
                        else -> if (LocaleManager.isArabic()) "إرسال لكل السائقين" else "Send to all drivers"
                    } + whenText,
                    onClick = {
                        error = when {
                            title.trim().length !in 2..80 -> (if (LocaleManager.isArabic()) "العنوان بين حرفين و80 حرفًا." else "The title must be between 2 and 80 characters.")
                            body.trim().length !in 2..500 -> (if (LocaleManager.isArabic()) "النص بين حرفين و500 حرف." else "The text must be between 2 and 500 characters.")
                            later -> SendTime.problem(SendTime.at(day, time))
                            else -> null
                        }
                        if (error == null) when {
                            targetId != null -> confirmDriver = true
                            // An empty group now may not be empty when a scheduled one is sent: its drivers are counted then.
                            segment != null -> if (segmentSize == 0 && !later) notice = info(if (LocaleManager.isArabic()) "لا يوجد سائق في هذه المجموعة الآن." else "No driver is in this group now.") else confirmSegment = true
                            else -> confirmBroadcast = true
                        }
                    },
                    busy = sending, busyText = (if (LocaleManager.isArabic()) "جارٍ الإرسال…" else "Sending…"), modifier = Modifier.testTag("admin-notification-send"),
                )
                AdminNoticeLine(notice)
            }
        }
        val waiting = scheduled.orEmpty()
        if (waiting.isNotEmpty() || scheduledFailed) item(key = "scheduled") {
            SabbaqCard(title = stringResource(R.string.ad_scheduled_title)) {
                if (scheduledFailed) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.ad_load_failed_retry), color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                    TextButton(onClick = { scheduledReload++ }) { Text(stringResource(app.sabbaq.R.string.ss_retry)) }
                }
                waiting.forEach { s ->
                    val who = when (s.target) {
                        "driver" -> s.driverName ?: stringResource(R.string.ad_scheduled_one_driver)
                        "segment" -> s.segment?.let { w -> DriverSegment.entries.firstOrNull { it.wire == w }?.let(AdminControl::segmentLabel) } ?: s.segment.orEmpty()
                        else -> stringResource(R.string.ad_scheduled_all)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().testTag("admin-scheduled-${s.id}")) {
                        Column(Modifier.weight(1f)) {
                            Text(s.title, style = MaterialTheme.typography.titleSmall)
                            Text(listOfNotNull(who, formatDateTime(s.sendAt), scheduledStatus(s.status), s.error, s.by).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (s.status == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (s.status == "pending") TextButton(onClick = { cancelling = s }, enabled = cancellingId != s.id) {
                            Text(stringResource(app.sabbaq.R.string.ss_cancel), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
        item(key = "sent-head") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text((if (LocaleManager.isArabic()) "الإشعارات المرسلة" else "Sent notifications"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { reload++ }) { Text((if (LocaleManager.isArabic()) "تحديث" else "Refresh")) }
            }
        }
        val list = sent
        if (list != null && !listFailed) item(key = "capped") { AdminCapNote(list.size, app.sabbaq.admin.AdminRepository.NOTIFICATIONS_CAP) }
        when {
            listFailed -> item(key = "failed") { Text((if (LocaleManager.isArabic()) "تعذر تحميل الإشعارات المرسلة." else "Could not load the sent notifications."), color = MaterialTheme.colorScheme.error) }
            list == null -> item(key = "loading") { Text((if (LocaleManager.isArabic()) "جارٍ التحميل…" else "Loading…"), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            list.isEmpty() -> item(key = "empty") { Text((if (LocaleManager.isArabic()) "لم يُرسل أي إشعار بعد." else "No notification sent yet."), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            else -> items(list, key = { it.id }) { item ->
                SabbaqCard {
                    Text(item.title.ifEmpty { (if (LocaleManager.isArabic()) "غير محدد" else "Not set") }, style = MaterialTheme.typography.titleSmall)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        AdminFact((if (LocaleManager.isArabic()) "الوقت" else "Time"), formatDateTime(item.createdAt))
                        AdminFact((if (LocaleManager.isArabic()) "المستلم" else "Recipient"), if (item.toAll) (if (LocaleManager.isArabic()) "كل السائقين" else "All drivers") else item.driverName ?: (if (LocaleManager.isArabic()) "سائق" else "Driver"))
                        AdminFact((if (LocaleManager.isArabic()) "النوع" else "Kind"), AdminRepository.notificationKinds()[item.kind] ?: AdminRepository.notificationKinds().values.first())
                        AdminFact((if (LocaleManager.isArabic()) "قرأه" else "Read by"), item.readCount.toString())
                    }
                    SabbaqButton((if (LocaleManager.isArabic()) "حذف" else "Delete"), onClick = { confirmDelete = item }, style = SabbaqButtonStyle.Destructive, fillWidth = false,
                        busy = deleting == item.id, busyText = (if (LocaleManager.isArabic()) "جارٍ الحذف…" else "Deleting…"))
                }
            }
        }
    }

    val scheduledFor = laterAt()?.let { (if (LocaleManager.isArabic()) "\nيُرسل في " else "\nIt is sent at ") + formatFull(it) + "." }.orEmpty()
    if (confirmDriver) AdminConfirm(
        title = (if (LocaleManager.isArabic()) "إرسال إلى ${targetName.orEmpty()}" else "Send to ${targetName.orEmpty()}"),
        text = (if (LocaleManager.isArabic()) "سيصل هذا الإشعار إلى ${targetName.orEmpty()} وحده. هل تريد الإرسال؟" else "This notification reaches ${targetName.orEmpty()} only. Send it?") + scheduledFor,
        confirm = (if (LocaleManager.isArabic()) "إرسال" else "Send"),
        onConfirm = ::send,
        onDismiss = { confirmDriver = false },
    )
    if (confirmBroadcast) AdminConfirm(
        title = (if (LocaleManager.isArabic()) "إرسال لكل السائقين" else "Send to all drivers"),
        text = (if (LocaleManager.isArabic()) "سيصل هذا الإشعار إلى كل السائقين. هل تريد الإرسال؟" else "This notification will reach all drivers. Do you want to send it?") + scheduledFor,
        confirm = (if (LocaleManager.isArabic()) "إرسال" else "Send"),
        onConfirm = ::send,
        onDismiss = { confirmBroadcast = false },
    )
    if (confirmSegment) segment?.let { s ->
        AdminConfirm(
            title = if (LocaleManager.isArabic()) "إرسال إلى مجموعة" else "Send to a group",
            text = (if (LocaleManager.isArabic()) "سيصل هذا الإشعار إلى ${segmentSize?.let { app.sabbaq.ui.ArabicCount.drivers(it.toInt()) } ?: "كل سائق"} في «${AdminControl.segmentLabel(s)}» (عدا الموقوفين). هل تريد الإرسال؟"
                else "This notification will reach ${segmentSize?.let { app.sabbaq.ui.ArabicCount.drivers(it.toInt()) } ?: "every driver"} in «${AdminControl.segmentLabel(s)}» (suspended accounts excluded). Send it?") + scheduledFor,
            confirm = if (LocaleManager.isArabic()) "إرسال" else "Send",
            onConfirm = { sendSegment(s) },
            onDismiss = { confirmSegment = false },
        )
    }
    confirmDelete?.let { item ->
        AdminConfirm(
            title = (if (LocaleManager.isArabic()) "حذف الإشعار" else "Delete the notification"),
            text = (if (LocaleManager.isArabic()) "سيختفي هذا الإشعار من تطبيقات السائقين. هل تريد الحذف؟" else "This notification will disappear from the drivers' apps. Do you want to delete it?"),
            confirm = (if (LocaleManager.isArabic()) "حذف" else "Delete"),
            onConfirm = {
                scope.launch {
                    deleting = item.id
                    AdminRepository.deleteNotification(item.id).fold(
                        onSuccess = { notice = success((if (LocaleManager.isArabic()) "حُذف الإشعار." else "The notification was deleted.")); reload++ },
                        // A notification another administrator removed first says so, and the list reloads (review admin #2).
                        onFailure = { notice = session.failureOf(it, (if (LocaleManager.isArabic()) "تعذر حذف الإشعار." else "Could not delete the notification.")); reload++ },
                    )
                    deleting = null
                }
            },
            onDismiss = { confirmDelete = null },
        )
    }
}

@Composable
private fun scheduledStatus(status: String): String = stringResource(when (status) {
    "sent" -> R.string.ad_scheduled_sent
    "cancelled" -> R.string.ad_scheduled_cancelled
    "failed" -> R.string.ad_scheduled_failed
    else -> R.string.ad_scheduled_pending
})

