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
    // The server's reason, not only «could not load» (Gemini 279 #82: failureOf's notice was dropped).
    var listFailure by remember { mutableStateOf<String?>(null) }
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
            notice = session.failureOf(it, app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_1))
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
            notice = session.failureOf(it, app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_2))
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
                    notice = success(app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_3, (formatDateTime(at)).toString()))
                    title = ""; body = ""; kind = "info"; action = ""; expiry = 0; targetId = null; targetName = null; later = false
                    scheduledReload++
                },
                onFailure = { notice = session.failureOf(it, app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_4)) },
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
        listFailure = null
        AdminRepository.notifications().fold(
            onSuccess = { sent = it },
            onFailure = { listFailure = session.failureOf(it, app.sabbaq.admin.AdminText.get(R.string.adm_g_notif_12)).text },
        )
    }

    fun sendSegment(s: DriverSegment) {
        laterAt()?.let { schedule("segment", null, s, it); return }
        scope.launch {
            sending = true
            AdminRepository.notifySegment(s, title, body, kind, action, expiry, clientId).fold(
                onSuccess = { n ->
                    notice = success(app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_5, (app.sabbaq.ui.ArabicCount.drivers(n.toInt())).toString(), (AdminControl.segmentLabel(s)).toString()))
                    title = ""; body = ""; kind = "info"; action = ""; expiry = 0
                    reload++
                },
                onFailure = {
                    notice = if (SupabaseClient.featureFailureOf(it) == FeatureFailure.REJECTED) failure(app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_6))
                    else session.failureOf(it, app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_7))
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
                    notice = success(if (targetId != null) app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_8, (name).toString()) else app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_9))
                    title = ""; body = ""; kind = "info"; action = ""; expiry = 0; targetId = null; targetName = null
                    reload++
                },
                onFailure = {
                    notice = if (SupabaseClient.featureFailureOf(it) == FeatureFailure.REJECTED) failure(app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_10))
                    else session.failureOf(it, app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_11))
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
                    { notice = success(app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_12)) },
                    { notice = session.failureOf(it, app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_13)) })
                cancellingId = null
                scheduledReload++
            }
        }, onDismiss = { cancelling = null })
    }

    LazyColumn(Modifier.fillMaxSize().testTag("admin-notifications"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "form") {
            SabbaqCard(title = stringResource(R.string.adm_g_notif_1), subtitle = stringResource(R.string.adm_g_notif_2)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.adm_g_notif_3), style = MaterialTheme.typography.labelLarge)
                    Text(targetName ?: segment?.let { AdminControl.segmentLabel(it) + (segmentSize?.let { n -> " (" + app.sabbaq.ui.ArabicCount.drivers(n.toInt()) + ")" } ?: "") }
                        ?: app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_14), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    if (targetId != null) TextButton(onClick = { targetId = null; targetName = null }) { Text(app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_15)) }
                }
                if (targetId == null) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SabbaqChip(selected = segment == null, enabled = !sending, onClick = { segment = null }, label = { Text(app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_16)) })
                    DriverSegment.entries.forEach { s ->
                        SabbaqChip(selected = segment == s, enabled = !sending, onClick = { segment = s }, label = { Text(AdminControl.segmentLabel(s), maxLines = 1) },
                            modifier = Modifier.testTag("admin-segment-${s.wire}"))
                    }
                }
                Text(stringResource(R.string.adm_g_notif_4), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                AdminField(stringResource(R.string.adm_g_notif_5), title, { title = it; error = null }, maxLength = 80, enabled = !sending, modifier = Modifier.testTag("admin-notification-title").focusRequester(titleFocus))
                AdminField(stringResource(R.string.adm_g_notif_6), body, { body = it; error = null }, maxLength = 500, singleLine = false, minLines = 3, enabled = !sending,
                    hint = "${body.length} / 500", modifier = Modifier.testTag("admin-notification-body"))
                AdminChoice(stringResource(R.string.adm_g_notif_7), AdminRepository.notificationKinds().toList(), kind, onSelect = { kind = it }, enabled = !sending)
                AdminChoice(stringResource(R.string.adm_g_notif_8), AdminRepository.notificationActions().toList(), action, onSelect = { action = it }, enabled = !sending)
                AdminChoice(stringResource(R.string.adm_g_notif_9), AdminRepository.notificationExpiry().toList(), expiry, onSelect = { expiry = it }, enabled = !sending)
                SendTimePicker(later, { later = it }, day, { day = it }, time, { time = it }, enabled = !sending)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                // A scheduled send says so and when, on the button and in its confirmation (audit 19 M-03).
                val at = if (later) SendTime.at(day, time) else null
                val whenText = at?.let { app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_17) + formatFull(it) }.orEmpty()
                SabbaqButton(
                    (if (at != null) app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_18) else "") + when {
                        targetId != null -> app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_19, (targetName).toString())
                        segment != null -> app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_20, (AdminControl.segmentLabel(segment!!)).toString())
                        else -> app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_21)
                    } + whenText,
                    onClick = {
                        error = when {
                            title.trim().length !in 2..80 -> app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_22)
                            body.trim().length !in 2..500 -> app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_23)
                            later -> SendTime.problem(SendTime.at(day, time))
                            else -> null
                        }
                        if (error == null) when {
                            targetId != null -> confirmDriver = true
                            // An empty group now may not be empty when a scheduled one is sent: its drivers are counted then.
                            segment != null -> if (segmentSize == 0 && !later) notice = info(app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_24)) else confirmSegment = true
                            else -> confirmBroadcast = true
                        }
                    },
                    busy = sending, busyText = stringResource(R.string.adm_g_notif_10), modifier = Modifier.testTag("admin-notification-send"),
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
                Text(stringResource(R.string.adm_g_notif_11), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { reload++ }) { Text(app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_25)) }
            }
        }
        val list = sent
        if (list != null && listFailure == null) item(key = "capped") { AdminCapNote(list.size, app.sabbaq.admin.AdminRepository.NOTIFICATIONS_CAP) }
        when {
            listFailure != null -> item(key = "failed") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(listFailure.orEmpty(), color = MaterialTheme.colorScheme.error)
                    androidx.compose.material3.TextButton(onClick = { reload++ }) { Text(stringResource(app.sabbaq.R.string.ss_retry)) }
                }
            }
            list == null -> item(key = "loading") { Text(stringResource(R.string.adm_g_notif_13), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            list.isEmpty() -> item(key = "empty") { Text(stringResource(R.string.adm_g_notif_14), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            else -> items(list, key = { it.id }) { item ->
                SabbaqCard {
                    Text(item.title.ifEmpty { app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_26) }, style = MaterialTheme.typography.titleSmall)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        AdminFact(stringResource(R.string.adm_g_notif_15), formatDateTime(item.createdAt))
                        AdminFact(stringResource(R.string.adm_g_notif_16), if (item.toAll) app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_27) else item.driverName ?: app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_28))
                        AdminFact(stringResource(R.string.adm_g_notif_17), AdminRepository.notificationKinds()[item.kind] ?: AdminRepository.notificationKinds().values.first())
                        AdminFact(stringResource(R.string.adm_g_notif_18), item.readCount.toString())
                    }
                    SabbaqButton(stringResource(R.string.adm_g_notif_19), onClick = { confirmDelete = item }, style = SabbaqButtonStyle.Destructive, fillWidth = false,
                        busy = deleting == item.id, busyText = stringResource(R.string.adm_g_notif_20))
                }
            }
        }
    }

    val scheduledFor = laterAt()?.let { app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_29) + formatFull(it) + "." }.orEmpty()
    if (confirmDriver) AdminConfirm(
        title = stringResource(R.string.adm_g_notif_21, (targetName.orEmpty()).toString()),
        text = stringResource(R.string.adm_g_notif_22, (targetName.orEmpty()).toString()) + scheduledFor,
        confirm = stringResource(R.string.adm_g_notif_23),
        onConfirm = ::send,
        onDismiss = { confirmDriver = false },
    )
    if (confirmBroadcast) AdminConfirm(
        title = stringResource(R.string.adm_g_notif_24),
        text = stringResource(R.string.adm_g_notif_25) + scheduledFor,
        confirm = stringResource(R.string.adm_g_notif_26),
        onConfirm = ::send,
        onDismiss = { confirmBroadcast = false },
    )
    if (confirmSegment) segment?.let { s ->
        AdminConfirm(
            title = stringResource(R.string.adm_g_notif_27),
            text = (if (LocaleManager.isArabic()) "سيصل هذا الإشعار إلى ${segmentSize?.let { app.sabbaq.ui.ArabicCount.drivers(it.toInt()) } ?: "كل سائق"} في «${AdminControl.segmentLabel(s)}» (عدا الموقوفين). هل تريد الإرسال؟"
                else "This notification will reach ${segmentSize?.let { app.sabbaq.ui.ArabicCount.drivers(it.toInt()) } ?: "every driver"} in «${AdminControl.segmentLabel(s)}» (suspended accounts excluded). Send it?") + scheduledFor,
            confirm = stringResource(R.string.adm_g_notif_28),
            onConfirm = { sendSegment(s) },
            onDismiss = { confirmSegment = false },
        )
    }
    confirmDelete?.let { item ->
        AdminConfirm(
            title = stringResource(R.string.adm_g_notif_29),
            text = stringResource(R.string.adm_g_notif_30),
            confirm = stringResource(R.string.adm_g_notif_31),
            onConfirm = {
                scope.launch {
                    deleting = item.id
                    AdminRepository.deleteNotification(item.id).fold(
                        onSuccess = { notice = success(app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_30)); reload++ },
                        // A notification another administrator removed first says so, and the list reloads (review admin #2).
                        onFailure = { notice = session.failureOf(it, app.sabbaq.admin.AdminText.get(R.string.adm_t_notif_31)); reload++ },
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

