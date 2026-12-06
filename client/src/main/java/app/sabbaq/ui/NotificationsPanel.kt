package app.sabbaq.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.SupportAgent
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.WorkspacePremium
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.R
import androidx.compose.ui.res.stringResource
import app.sabbaq.notifications.AppNotification
import app.sabbaq.notifications.InboxState
import app.sabbaq.notifications.NotificationAction
import app.sabbaq.notifications.NotificationCenter
import app.sabbaq.notifications.NotificationKind
import app.sabbaq.ui.theme.LocalSabbaqBrand
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

/** The top-bar support entry; the yellow count is unread replies from the administration. */
@Composable
internal fun SupportButton(unread: Int, onClick: () -> Unit) {
    val brand = LocalSabbaqBrand.current
    val description = if (unread > 0) stringResource(R.string.np_support_cd_unread, unread) else stringResource(R.string.np_support_cd)
    IconButton(onClick = onClick, modifier = Modifier.size(52.dp).semantics { contentDescription = description }) {
        BadgedBox(badge = {
            if (unread > 0) Badge(containerColor = brand.signature, contentColor = brand.onSignature) {
                Text(if (unread > 99) "99+" else "$unread", fontWeight = FontWeight.Bold)
            }
        }) {
            Icon(Icons.Outlined.SupportAgent, contentDescription = null)
        }
    }
}

/** The top-bar bell; the yellow count says how many notifications are unread. */
@Composable
internal fun NotificationBell(unread: Int, onClick: () -> Unit) {
    val brand = LocalSabbaqBrand.current
    val description = if (unread > 0) stringResource(R.string.np_bell_cd_unread, ArabicCount.unreadNotifications(unread)) else stringResource(R.string.np_bell_cd)
    IconButton(onClick = onClick, modifier = Modifier.size(52.dp).semantics { contentDescription = description }) {
        BadgedBox(badge = {
            if (unread > 0) Badge(containerColor = brand.signature, contentColor = brand.onSignature) {
                Text(if (unread > 99) "99+" else "$unread", fontWeight = FontWeight.Bold)
            }
        }) {
            Icon(if (unread > 0) Icons.Outlined.Notifications else Icons.Outlined.NotificationsNone, contentDescription = null)
        }
    }
}

/** The tabs of the notifications page (owner, 2026-11-09). */
internal enum class NotificationFilter { ALL, UNREAD, ADMIN, ACCOUNT, ALERTS }

internal fun NotificationFilter.keeps(n: AppNotification, unreadAtOpen: Set<String>): Boolean = when (this) {
    NotificationFilter.ALL -> true
    NotificationFilter.UNREAD -> n.id in unreadAtOpen || !n.read
    NotificationFilter.ADMIN -> n.fromServer
    NotificationFilter.ACCOUNT -> n.kind == NotificationKind.ACCOUNT || n.kind == NotificationKind.SUCCESS
    NotificationFilter.ALERTS -> n.kind == NotificationKind.WARNING || n.kind == NotificationKind.UPDATE
}

/**
 * The notifications page: a whole page of its own (owner, 2026-11-09), with tabs, links in the text that open, and
 * each notification's button. Opening it syncs with the server and, after a short moment so the driver can see what
 * was new, marks everything shown as read; «غير مقروءة» keeps what was unread when the page opened.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NotificationsSheet(onDismiss: () -> Unit, onAction: (NotificationAction) -> Unit) {
    var askClearAll by remember { mutableStateOf(false) }
    val stored by NotificationCenter.state.collectAsState()
    // Another account's inbox is never shown, not even for the moment before the sync replaces it.
    val inbox = if (NotificationCenter.belongsToCurrentAccount(stored)) stored else InboxState()
    var refreshing by remember { mutableStateOf(true) }
    var syncFailed by remember { mutableStateOf(false) }
    val failure by NotificationCenter.lastFailure.collectAsState()
    val unreadAtOpen = remember { mutableStateOf<Set<String>?>(null) }
    var filter by rememberSaveable { mutableStateOf(NotificationFilter.ALL) }
    LaunchedEffect(Unit) {
        syncFailed = !NotificationCenter.refresh()
        refreshing = false
        unreadAtOpen.value = NotificationCenter.state.value.items.filterNot { it.read }.map { it.id }.toSet()
        delay(1_500)
        NotificationCenter.markAllRead()
    }
    val unread = inbox.items.count { !it.read }
    // The system fits the page between its bars (owner, 2026-12-05: the page opened distorted and settled seconds later):
    // drawn edge to edge, its header waited for the dialog window's insets, which arrive after the first frame.
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = true)) {
        Surface(Modifier.fillMaxSize().testTag("notifications-page"), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize()) {
                // The title has its own line with the close button only; the two actions sit on the line under it. In one row
                // the actions were measured first and left the title a sliver, so «الإشعارات» broke letter by letter until
                // «تحديد الكل كمقروء» went away once read (owner, 2026-12-06, from the phone's screenshot).
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        SabbaqSectionTitle(stringResource(R.string.np_title))
                        Text(
                            if (unread > 0) ArabicCount.unreadNotifications(unread) else stringResource(R.string.np_all_read),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    // A visible way out of the full-screen sheet (Gemini 279 #17): the phone's back works too, but a
                    // driver using gesture navigation or a screen reader needs a control to find.
                    IconButton(onClick = onDismiss, modifier = Modifier.testTag("notifications-close")) {
                        Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.np_close_cd))
                    }
                }
                if (unread > 0 || inbox.items.isNotEmpty()) Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (unread > 0) TextButton(onClick = NotificationCenter::markAllRead) { Text(stringResource(R.string.np_mark_all_read)) }
                    // «مسح الإشعارات»: every one, read or not, after a confirmation.
                    if (inbox.items.isNotEmpty()) TextButton(onClick = { askClearAll = true }, modifier = Modifier.testTag("notifications-clear-all")) {
                        Text(stringResource(R.string.np_clear_all))
                    }
                }
                if (askClearAll) androidx.compose.material3.AlertDialog(
                    onDismissRequest = { askClearAll = false },
                    title = { Text(stringResource(R.string.np_clear_all_q)) },
                    text = { Text(stringResource(R.string.np_clear_all_body)) },
                    confirmButton = { TextButton(onClick = { askClearAll = false; NotificationCenter.clearAll() }) { Text(stringResource(R.string.np_clear_all)) } },
                    dismissButton = { TextButton(onClick = { askClearAll = false }) { Text(stringResource(R.string.ss_cancel)) } },
                )
                val seen = unreadAtOpen.value.orEmpty()
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    NotificationFilter.entries.forEach { f ->
                        val count = inbox.items.count { f.keeps(it, seen) }
                        SabbaqChip(selected = filter == f, onClick = { filter = f }, modifier = Modifier.testTag("notifications-tab-${f.name.lowercase()}"),
                            label = { Text(filterLabel(f) + if (f != NotificationFilter.ALL && count > 0) " ($count)" else "") })
                    }
                }
                // Its room is kept whether it shows or not, so the list does not move down and back up around the sync.
                Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp).height(4.dp)) {
                    if (refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if (syncFailed) {
                    SabbaqMessage(
                        featureFailureText(failure, stringResource(R.string.np_admin_messages)) + stringResource(R.string.np_shown_saved),
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                    )
                }
                val shown = inbox.items.filter { filter.keeps(it, seen) }
                if (shown.isEmpty() && !refreshing) {
                    if (inbox.items.isEmpty()) EmptyNotifications()
                    else Text(stringResource(R.string.ui_nothing_in_this_tab), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp))
                } else {
                    val today = LocalDate.now()
                    val groups = shown.groupBy { dayLabel(it.createdAtEpochMs, today) }
                    // Items animate themselves (animateItem); the size animation on the list made it jump when one was removed.
                    LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                        groups.forEach { (label, group) ->
                            item(key = "h:$label") {
                                Text(
                                    label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 6.dp).semantics { heading() },
                                )
                            }
                            items(group, key = { it.id }) { notification ->
                                // Placed without animation until the first sync lands: the server's list replacing the saved one
                                // slid every row into its new place, which read as a broken page.
                                Column(if (refreshing) Modifier else Modifier.animateItem()) {
                                    NotificationRow(notification, onAction = { action ->
                                        NotificationCenter.markRead(listOf(notification.id))
                                        onAction(action)
                                    })
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 72.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun filterLabel(f: NotificationFilter): String = (when (f) {
    NotificationFilter.ALL -> "الكل" to "All"
    NotificationFilter.UNREAD -> "غير مقروءة" to "Unread"
    NotificationFilter.ADMIN -> "من الإدارة" to "From the team"
    NotificationFilter.ACCOUNT -> "الحساب" to "Account"
    NotificationFilter.ALERTS -> "تنبيهات وتحديثات" to "Alerts and updates"
}).let { if (LocaleManager.isArabic()) it.first else it.second }

@Composable
private fun NotificationRow(notification: AppNotification, onAction: (NotificationAction) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val brand = LocalSabbaqBrand.current
    val (icon, container, ink) = kindStyle(notification.kind)
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (notification.read) Color.Transparent else colors.primaryContainer.copy(alpha = 0.35f))
            .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(container), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!notification.read) Box(Modifier.size(8.dp).clip(CircleShape).background(brand.signature))
                Text(
                    notification.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (notification.read) FontWeight.Medium else FontWeight.Bold,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text("· ${relativeTime(notification.createdAtEpochMs)}", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
            // Links in the text open in the browser (owner, 2026-11-09).
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides colors.onSurfaceVariant) {
                LinkifiedText(notification.body, MaterialTheme.typography.bodyMedium)
            }
            if (notification.fromServer) {
                Text(stringResource(R.string.np_from_admin), style = MaterialTheme.typography.labelSmall, color = colors.primary)
            }
            notification.action?.let { action ->
                SabbaqButton(actionLabel(action), onClick = { onAction(action) }, style = SabbaqButtonStyle.Secondary, fillWidth = false,
                    modifier = Modifier.padding(top = 4.dp))
            }
        }
        IconButton(onClick = { NotificationCenter.dismiss(notification.id) }, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.np_dismiss_cd, notification.title), tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun EmptyNotifications() {
    val brand = LocalSabbaqBrand.current
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(brand.signature), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.NotificationsNone, contentDescription = null, tint = brand.onSignature, modifier = Modifier.size(36.dp))
        }
        Text(stringResource(R.string.np_empty), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.np_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

@Composable
private fun kindStyle(kind: NotificationKind): Triple<ImageVector, Color, Color> {
    val colors = MaterialTheme.colorScheme
    val brand = LocalSabbaqBrand.current
    return when (kind) {
        NotificationKind.WARNING -> Triple(Icons.Outlined.WarningAmber, colors.errorContainer, colors.onErrorContainer)
        NotificationKind.SUCCESS -> Triple(Icons.Outlined.CheckCircle, brand.successContainer, brand.onSuccessContainer)
        NotificationKind.ACCOUNT -> Triple(Icons.Outlined.WorkspacePremium, brand.signature, brand.onSignature)
        NotificationKind.UPDATE -> Triple(Icons.Outlined.SystemUpdate, colors.primaryContainer, colors.onPrimaryContainer)
        NotificationKind.INFO -> Triple(Icons.Outlined.Info, colors.surfaceVariant, colors.onSurfaceVariant)
    }
}

/** What the driver should know when the notification or support service could not be reached. */
internal fun featureFailureText(failure: app.sabbaq.network.SupabaseClient.FeatureFailure?, what: String): String {
    val ar = LocaleManager.isArabic()
    return when (failure) {
        app.sabbaq.network.SupabaseClient.FeatureFailure.OFFLINE -> if (ar) "لا يوجد اتصال بالإنترنت؛ تعذر تحديث $what. ستُحدَّث تلقائيًا عند عودة الاتصال." else "There is no internet connection; $what could not be refreshed. It will update automatically when the connection returns."
        app.sabbaq.network.SupabaseClient.FeatureFailure.SESSION -> if (ar) "انتهت جلسة الدخول؛ تعذر تحديث $what. أغلق سبّاق وافتحه، أو سجّل الدخول من جديد." else "Your sign-in session ended; $what could not be refreshed. Close and reopen Sabbaq, or sign in again."
        else -> if (ar) "خدمة $what غير متاحة مؤقتًا من الخادم، والإنترنت لديك يعمل. نعيد المحاولة تلقائيًا." else "The $what service is temporarily unavailable from the server, while your internet works. We retry automatically."
    }
}

internal fun actionLabel(action: NotificationAction): String = (when (action) {
    NotificationAction.OPEN_ACCOUNT -> "فتح حسابي" to "Open My Account"
    NotificationAction.OPEN_SETUP -> "إكمال الإعداد" to "Complete setup"
    NotificationAction.OPEN_FILTERS -> "مراجعة الشروط" to "Review conditions"
    NotificationAction.UPDATE_APP -> "تحديث التطبيق" to "Update the app"
    NotificationAction.OPEN_SUPPORT -> "فتح المحادثة" to "Open the conversation"
    NotificationAction.OPEN_LIVE_TEST -> "اختبار القبول الحي" to "Live accept test"
    NotificationAction.OPEN_HISTORY -> "النشاط والتشخيص" to "Activity and diagnosis"
    NotificationAction.OPEN_ZONES -> "المناطق" to "Zones"
}).let { if (LocaleManager.isArabic()) it.first else it.second }

private fun dayFormat() = DateTimeFormatter.ofPattern("d MMMM", sabbaqDateLocale())

private fun dayLabel(epochMs: Long, today: LocalDate): String {
    val day = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).toLocalDate()
    return when (day) {
        today -> if (LocaleManager.isArabic()) "اليوم" else "Today"
        today.minusDays(1) -> if (LocaleManager.isArabic()) "أمس" else "Yesterday"
        else -> day.format(dayFormat())
    }
}

internal fun relativeTime(epochMs: Long, now: Long = System.currentTimeMillis()): String {
    val minutes = ((now - epochMs).coerceAtLeast(0)) / 60_000
    val ar = LocaleManager.isArabic()
    return when {
        minutes < 1 -> if (ar) "الآن" else "Now"
        minutes < 60 -> if (ar) "قبل $minutes د" else "$minutes min ago"
        minutes < 24 * 60 -> if (ar) "قبل ${minutes / 60} س" else "${minutes / 60} h ago"
        else -> Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).toLocalDate().format(dayFormat())
    }
}
