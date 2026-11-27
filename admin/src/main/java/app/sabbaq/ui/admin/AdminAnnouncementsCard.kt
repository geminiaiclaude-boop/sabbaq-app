package app.sabbaq.ui.admin

import androidx.compose.ui.res.stringResource
import app.sabbaq.admin.R
import app.sabbaq.ui.SabbaqChip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.toMutableStateList
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import app.sabbaq.LocaleManager
import app.sabbaq.network.SupabaseClient
import app.sabbaq.notifications.Announcement
import app.sabbaq.notifications.AnnouncementButton
import app.sabbaq.notifications.Announcements
import app.sabbaq.ui.AnnouncementCard
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import app.sabbaq.ui.announcementIcon
import app.sabbaq.ui.openAnnouncementLink
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Instant

/** A sent announcement as the administration lists it, with how many accounts saw it and tapped a button. */
internal data class SentAnnouncement(val item: Announcement, val audience: String, val live: Boolean, val endsAt: Instant?, val shown: Long, val clicked: Long,
    val driverName: String? = null,
    /** Published for a later start (0123): drivers see it from [startsAt]. */
    val scheduled: Boolean = false, val startsAt: Instant? = null)

internal object AdminAnnouncements {
    fun parse(body: String): List<SentAnnouncement> = runCatching { Json.parseToJsonElement(body) as JsonArray }.getOrNull().orEmpty().mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
        fun n(k: String) = (o[k] as? JsonPrimitive)?.longOrNull ?: s(k)?.toLongOrNull() ?: 0L
        val item = Announcements.parse(JsonArray(listOf(o)).toString()).firstOrNull() ?: return@mapNotNull null
        SentAnnouncement(item, s("audience") ?: "all", (o["live"] as? JsonPrimitive)?.booleanOrNull == true,
            s("ends_at")?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant() }.getOrNull() }, n("shown"), n("clicked"),
            s("driver_name"), (o["scheduled"] as? JsonPrimitive)?.booleanOrNull == true,
            s("starts_at")?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant() }.getOrNull() })
    }

    fun audienceLabel(code: String): String {
        val ar = LocaleManager.isArabic()
        return when (code) {
            "trial" -> if (ar) "في التجربة" else "On trial"
            "subscribed" -> if (ar) "المشتركون" else "Subscribers"
            "expired" -> if (ar) "انتهى اشتراكهم" else "Expired"
            "none" -> if (ar) "بلا اشتراك" else "No plan"
            "driver" -> if (ar) "سائق واحد" else "One driver"
            else -> if (ar) "كل السائقين" else "All drivers"
        }
    }

    fun pageLabel(url: String): String {
        val ar = LocaleManager.isArabic()
        return when (url) {
            "app:account" -> if (ar) "صفحة الاشتراك" else "Subscription page"
            "app:support" -> if (ar) "الدعم" else "Support"
            "app:referrals" -> if (ar) "دعوة الأصدقاء" else "Referrals"
            "app:zones" -> if (ar) "المناطق" else "Zones"
            "app:settings" -> if (ar) "الإعدادات" else "Settings"
            else -> url
        }
    }

    fun errorText(code: String): String {
        val ar = LocaleManager.isArabic()
        return when (code) {
            "bad_title" -> if (ar) "اكتب عنوانًا من 1 إلى ${Announcements.MAX_TITLE} حرفًا." else "Write a title of 1 to ${Announcements.MAX_TITLE} characters."
            "bad_body" -> if (ar) "النص أطول من ${Announcements.MAX_BODY} حرف." else "The text is longer than ${Announcements.MAX_BODY} characters."
            "bad_button_label" -> if (ar) "لكل زر كلمات من 1 إلى ${Announcements.MAX_LABEL} حرفًا." else "Each button needs 1 to ${Announcements.MAX_LABEL} characters."
            "bad_button_url" -> if (ar) "رابط الزر يجب أن يبدأ بـ https:// أو يكون صفحة من صفحات سبّاق." else "A button link must start with https:// or be one of Sabbaq's pages."
            "bad_buttons" -> if (ar) "ثلاثة أزرار على الأكثر." else "Three buttons at most."
            "bad_send_at" -> if (ar) "اختر وقتًا بعد دقيقة على الأقل وخلال 90 يومًا." else "Choose a time at least a minute ahead and within 90 days."
            "bad_audience" -> if (ar) "الجمهور غير معروف." else "The audience is not known."
            "bad_icon" -> if (ar) "الأيقونة غير معروفة." else "The icon is not known."
            else -> if (ar) "رفض الخادم الإعلان ($code)." else "The server refused the announcement ($code)."
        }
    }
}

/**
 * «الإعلانات» (0068): the administration writes an announcement (icon, title, text with links, up to three
 * buttons), previews it as drivers will see it, and broadcasts it. Each phone shows it once, in the middle of
 * the app, the next time Sabbaq is opened; the list shows how many accounts saw it and tapped, and stops one.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdminAnnouncementsSection(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var title by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var body by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var icon by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("campaign") }
    var audience by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("all") }
    var days by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Int?>(7) }
    val labels = androidx.compose.runtime.saveable.rememberSaveable(saver = stringListSaver()) { mutableStateListOf<String>() }
    val urls = androidx.compose.runtime.saveable.rememberSaveable(saver = stringListSaver()) { mutableStateListOf<String>() }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var stopping by remember { mutableStateOf<SentAnnouncement?>(null) }
    var sent by remember { mutableStateOf<List<SentAnnouncement>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    // A failed load shows its failure and «إعادة المحاولة», not «جارٍ التحميل» for ever.
    var loadFailed by remember { mutableStateOf(false) }
    var later by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    // One id per announcement written: a retry after a lost answer publishes it once (0138, audit 15 §8.2).
    var publishId by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(java.util.UUID.randomUUID().toString()) }
    var day by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(1) }
    var time by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("09:00") }

    LaunchedEffect(reload) {
        loadFailed = false
        SupabaseClient.adminRpc("admin_announcements").fold({ sent = AdminAnnouncements.parse(it) },
            { loadFailed = true; notice = session.failureOf(it, if (ar) "تعذر تحميل الإعلانات." else "Could not load the announcements.") })
    }

    fun buttons() = labels.indices.map { AnnouncementButton(labels[it].trim(), urls[it].trim()) }
    val draft = Announcement(0, title.trim(), body, icon, buttons())
    val draftError = Announcements.error(title, body, icon, draft.buttons)

    fun publish() = scope.launch {
        busy = true
        val startsAt = if (later) SendTime.at(day, time) else null
        SupabaseClient.adminRpc("admin_publish_announcement", buildJsonObject {
            put("p_title", title.trim()); put("p_body", body); put("p_icon", icon); put("p_audience", audience)
            put("p_days", days)
            put("p_starts_at", startsAt?.toString()); put("p_client_id", publishId)
            put("p_buttons", buildJsonArray { draft.buttons.forEach { b -> add(buildJsonObject { put("label", b.label); put("url", b.url) }) } })
        }).fold({ res ->
            val o = runCatching { Json.parseToJsonElement(res) as JsonObject }.getOrNull()
            if ((o?.get("ok") as? JsonPrimitive)?.booleanOrNull == true) {
                notice = success(when {
                    startsAt != null && ar -> "جُدول الإعلان: يظهر لكل سائق مرة واحدة عند فتحه سبّاق بعد ${formatDateTime(startsAt)}."
                    startsAt != null -> "Scheduled: each driver sees it once when opening Sabbaq after ${formatDateTime(startsAt)}."
                    ar -> "بُثّ الإعلان. يظهر لكل سائق مرة واحدة عند فتحه سبّاق."
                    else -> "Broadcast. Each driver sees it once when opening Sabbaq."
                })
                title = ""; body = ""; labels.clear(); urls.clear(); later = false; reload++
                publishId = java.util.UUID.randomUUID().toString()
            } else notice = failure(AdminAnnouncements.errorText((o?.get("error") as? JsonPrimitive)?.contentOrNull ?: "unknown"))
        }, { notice = session.failureOf(it, if (ar) "تعذر البث." else "Could not broadcast.") })
        busy = false
    }

    LazyColumn(Modifier.fillMaxSize().testTag("admin-announcements"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "editor") {
            SabbaqCard(title = stringResource(R.string.ad_new_announcement),
                subtitle = stringResource(R.string.ad_shown_as_a_popup_in)) {
                AdminNoticeLine(notice)
                Text(stringResource(R.string.ad_icon), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Announcements.ICONS.forEach { name ->
                        SabbaqChip(selected = icon == name, onClick = { icon = name }, enabled = !busy,
                            label = { Icon(announcementIcon(name), contentDescription = name, modifier = Modifier.size(20.dp)) })
                    }
                }
                AdminField(stringResource(R.string.ad_title), title, { title = it }, maxLength = Announcements.MAX_TITLE, enabled = !busy,
                    modifier = Modifier.testTag("announcement-title"))
                AdminField(stringResource(R.string.ad_text), body, { body = it }, maxLength = Announcements.MAX_BODY, singleLine = false, minLines = 3,
                    enabled = !busy, hint = stringResource(R.string.ad_https_links_in_the_text),
                    modifier = Modifier.testTag("announcement-body"))
                labels.indices.forEach { i ->
                    Text(stringResource(R.string.ad_button, i + 1), style = MaterialTheme.typography.labelLarge)
                    AdminField(stringResource(R.string.ad_button_words), labels[i], { labels[i] = it }, maxLength = Announcements.MAX_LABEL, enabled = !busy)
                    AdminField(stringResource(R.string.ad_link), urls[i], { urls[i] = it.trim() }, maxLength = 300, ltr = true, keyboard = KeyboardType.Uri,
                        hint = "https://…", enabled = !busy,
                        error = urls[i].takeIf { it.isNotBlank() && !Announcements.validUrl(it.trim()) }?.let { AdminAnnouncements.errorText("bad_button_url") })
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Announcements.APP_PAGES.forEach { page ->
                            SabbaqChip(selected = urls[i] == page, onClick = { urls[i] = page }, label = { Text(AdminAnnouncements.pageLabel(page)) }, enabled = !busy)
                        }
                    }
                    TextButton(onClick = { labels.removeAt(i); urls.removeAt(i) }, enabled = !busy) { Text(stringResource(R.string.ad_remove_button)) }
                }
                if (labels.size < Announcements.MAX_BUTTONS) TextButton(onClick = { labels.add(""); urls.add("") }, enabled = !busy) {
                    Text(stringResource(R.string.ad_add_a_button))
                }
                AdminChoice(stringResource(R.string.ad_who), listOf("all", "subscribed", "trial", "expired", "none").map { it to AdminAnnouncements.audienceLabel(it) },
                    audience, { audience = it }, enabled = !busy)
                AdminChoice(stringResource(R.string.ad_stays_available), listOf<Int?>(1, 3, 7, 30, null).map {
                    it to (it?.let { d -> stringResource(R.string.ad_days, d) } ?: (stringResource(R.string.ad_until_stopped)))
                }, days, { days = it }, enabled = !busy)
                Text(stringResource(R.string.ad_as_drivers_see_it), style = MaterialTheme.typography.labelLarge)
                Box(Modifier.fillMaxWidth()) {
                    AnnouncementCard(draft.copy(title = draft.title.ifEmpty { stringResource(R.string.ad_title) }),
                        onButton = { url -> openAnnouncementLink(context, url) }, onClose = {})
                }
                // Why «broadcast» is off, always: an empty title kept it greyed with nothing said (a hint, not an error, until typed).
                draftError?.let { Text(AdminAnnouncements.errorText(it), modifier = Modifier.testTag("announcement-blocked"),
                    color = if (title.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error) }
                SendTimePicker(later, { later = it }, day, { day = it }, time, { time = it }, enabled = !busy)
                val timeProblem = if (later) SendTime.problem(SendTime.at(day, time)) else null
                SabbaqButton(stringResource(R.string.ad_broadcast), onClick = { confirm = true }, enabled = !busy && draftError == null && timeProblem == null,
                    busy = busy, busyText = stringResource(R.string.ad_broadcasting), modifier = Modifier.testTag("announcement-publish"))
            }
        }
        item(key = "sent-head") {
            Text(stringResource(R.string.ad_sent_announcements), style = MaterialTheme.typography.titleMedium)
            if (sent == null && loadFailed) {
                Text(stringResource(R.string.ad_load_failed), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("announcements-load-failed"))
                SabbaqButton(stringResource(app.sabbaq.R.string.ss_retry), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
            } else if (sent == null) Text(stringResource(app.sabbaq.R.string.ref_loading))
            else if (sent!!.isEmpty()) Text(stringResource(R.string.ad_no_announcement_yet), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(sent.orEmpty(), key = { it.item.id }) { s ->
            SabbaqCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(announcementIcon(s.item.icon), contentDescription = null)
                    Text(s.item.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Text(when {
                            s.live -> stringResource(R.string.ad_live)
                            s.scheduled -> stringResource(R.string.ad_announcement_scheduled, formatDateTime(s.startsAt))
                            else -> stringResource(R.string.ad_ended)
                        }, color = if (s.live || s.scheduled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(stringResource(R.string.ad_announcement_reach,
                        AdminAnnouncements.audienceLabel(s.audience) + (s.driverName?.let { ": $it" } ?: ""), s.shown, s.clicked) +
                        (s.endsAt?.let { stringResource(R.string.ad_announcement_until, formatDateTime(it)) } ?: ""),
                    style = MaterialTheme.typography.bodySmall)
                if (s.live || s.scheduled) SabbaqButton(stringResource(app.sabbaq.R.string.ss_stop), onClick = { stopping = s }, style = SabbaqButtonStyle.Destructive, fillWidth = false)
            }
        }
    }

    if (confirm) AdminConfirm(stringResource(R.string.ad_broadcast_2),
        stringResource(R.string.ad_it_reaches_and_shows_once, AdminAnnouncements.audienceLabel(audience)),
        stringResource(R.string.ad_broadcast_3), onConfirm = { publish() }, onDismiss = { confirm = false })
    stopping?.let { s ->
        AdminConfirm(stringResource(R.string.ad_stop_it),
            stringResource(R.string.ad_drivers_who_have_not_seen),
            stringResource(app.sabbaq.R.string.ss_stop), onConfirm = {
                scope.launch {
                    SupabaseClient.adminRpc("admin_stop_announcement", buildJsonObject { put("p_id", s.item.id) }).fold(
                        { res ->
                            // The server answers {"ok": false, "error": "not_found"} for one that ended or is gone: said, not «stopped».
                            val o = runCatching { Json.parseToJsonElement(res) as JsonObject }.getOrNull()
                            val ok = (o?.get("ok") as? JsonPrimitive)?.booleanOrNull
                            notice = when {
                                ok == false && (o["error"] as? JsonPrimitive)?.contentOrNull == "not_found" ->
                                    failure(if (ar) "هذا الإعلان انتهى أو لم يعد موجودًا." else "This announcement has ended or no longer exists.")
                                ok == false -> failure(AdminAnnouncements.errorText((o["error"] as? JsonPrimitive)?.contentOrNull ?: "unknown"))
                                else -> success(if (ar) "أُوقف الإعلان." else "Stopped.")
                            }
                            reload++
                        },
                        { notice = session.failureOf(it, if (ar) "تعذر الإيقاف." else "Could not stop it.") })
                }
            }, onDismiss = { stopping = null })
    }
}

/** A list of texts kept across a rotation. */
private fun stringListSaver() = androidx.compose.runtime.saveable.listSaver<androidx.compose.runtime.snapshots.SnapshotStateList<String>, String>(
    save = { it.toList() }, restore = { it.toMutableStateList() })
