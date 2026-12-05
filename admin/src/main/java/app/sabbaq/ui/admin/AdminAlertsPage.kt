package app.sabbaq.ui.admin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.sabbaq.admin.AdminAlert
import app.sabbaq.admin.AdminAlerts
import app.sabbaq.admin.AdminDeepLink
import app.sabbaq.admin.R
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import app.sabbaq.ui.SabbaqChip
import app.sabbaq.ui.SabbaqMessage
import app.sabbaq.ui.SabbaqTone
import kotlinx.coroutines.launch
import java.time.Instant

/** The tab of the notices page: all, unread, or one kind (AdminAlerts.CATEGORIES). */
private const val TAB_ALL = "all"
private const val TAB_UNREAD = "unread"

/**
 * «إشعارات الإدارة» (owner 2026-12-03): every notice the server sent this administrator, by kind, newest first, kept 90
 * days whatever happened to it on the phone. A tap marks it read and opens its place ([onOpen]); a notice of no place
 * is only marked read. Back closes the page.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdminAlertsPage(session: AdminSession, onOpen: (HomeTarget) -> Unit, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(TAB_ALL) }
    val items = remember { mutableStateListOf<AdminAlert>() }
    var unread by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var hasMore by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val loadFailed = stringResource(R.string.an_load_failed)

    suspend fun load(more: Boolean) {
        loading = true
        val before = if (more) items.lastOrNull()?.createdAt else null
        val category = tab.takeIf { it != TAB_ALL && it != TAB_UNREAD }
        session.call(loadFailed) { AdminAlerts.load(category, before, unreadOnly = tab == TAB_UNREAD) }.fold(
            onSuccess = { page ->
                if (!more) items.clear()
                items.addAll(page.items.filter { n -> items.none { it.id == n.id } })
                unread = page.unread
                AdminDeepLink.unread = page.unread["all"] ?: 0
                hasMore = page.hasMore
                failure = null
            },
            onFailure = { failure = session.failureOf(it, loadFailed).text },
        )
        loading = false
    }
    LaunchedEffect(tab, reload) { load(more = false) }

    fun markRead(ids: List<String>) {
        if (ids.isEmpty()) return
        // Read on the page at once; the server's count replaces it at the next load.
        ids.forEach { id -> items.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let { i -> items[i] = items[i].copy(read = true) } }
        AdminDeepLink.unread = (AdminDeepLink.unread - ids.size).coerceAtLeast(0)
        scope.launch { session.call(loadFailed) { AdminAlerts.markRead(ids) } }
    }

    LazyColumn(Modifier.fillMaxSize().testTag("admin-alerts"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item(key = "head") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.an_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.an_subtitle), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    (listOf(TAB_ALL, TAB_UNREAD) + AdminAlerts.CATEGORIES).forEach { key ->
                        val count = when (key) { TAB_ALL -> 0; TAB_UNREAD -> unread["all"] ?: 0; else -> unread[key] ?: 0 }
                        SabbaqChip(selected = tab == key, onClick = { tab = key }, modifier = Modifier.testTag("admin-alerts-tab-$key"), label = {
                            val label = stringResource(tabLabel(key))
                            if (count > 0) BadgedBox(badge = { Badge { Text(if (count > 99) "99+" else count.toString()) } }) { Text(label) } else Text(label)
                        })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val unreadHere = if (tab == TAB_ALL || tab == TAB_UNREAD) unread["all"] ?: 0 else unread[tab] ?: 0
                    if (unreadHere > 0) SabbaqButton(stringResource(R.string.an_mark_all), onClick = {
                        val category = tab.takeIf { it != TAB_ALL && it != TAB_UNREAD }
                        scope.launch {
                            session.call(loadFailed, toast = true) { AdminAlerts.markAllRead(category) }.onSuccess { reload++ }
                        }
                    }, style = SabbaqButtonStyle.Secondary, fillWidth = false, modifier = Modifier.testTag("admin-alerts-mark-all"))
                    SabbaqButton(stringResource(app.sabbaq.R.string.ss_retry), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary,
                        fillWidth = false, enabled = !loading)
                }
            }
        }
        failure?.let { item(key = "failure") { SabbaqMessage(it, tone = SabbaqTone.Error) } }
        if (items.isEmpty() && !loading && failure == null) item(key = "empty") {
            SabbaqMessage(stringResource(if (tab == TAB_UNREAD) R.string.an_empty_unread else R.string.an_empty), tone = SabbaqTone.Info)
        }
        items(items, key = { it.id }) { alert ->
            val destination = AdminAlerts.destination(alert)
            val target = AdminDeepLink.targetFor(destination)?.takeIf { AdminRoles.reaches(session.role, it) }
            SabbaqCard(
                modifier = Modifier.fillMaxWidth().testTag("admin-alert-${alert.id}"),
                onClick = {
                    markRead(listOf(alert.id))
                    target?.let { onOpen(it) }
                },
                onClickLabel = stringResource(if (target != null) R.string.an_open_place else R.string.an_mark_read),
            ) {
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.padding(top = 6.dp).size(8.dp).background(
                        if (alert.read) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.primary, CircleShape))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(alert.title, style = MaterialTheme.typography.titleSmall,
                            fontWeight = if (alert.read) FontWeight.Normal else FontWeight.Bold,
                            color = if (alert.kind == "warning") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        Text(alert.body, style = MaterialTheme.typography.bodySmall)
                        val ago = AdminAlerts.ago(alert.createdAt, Instant.now())
                        Text(listOfNotNull(
                            stringResource(tabLabel(alert.category)),
                            ago?.let { (unit, n) -> agoText(unit, n) },
                            if (target != null) stringResource(R.string.an_opens_place) else null,
                        ).joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (hasMore) item(key = "more") {
            SabbaqButton(stringResource(R.string.an_older), onClick = { scope.launch { load(more = true) } }, enabled = !loading,
                style = SabbaqButtonStyle.Secondary, modifier = Modifier.testTag("admin-alerts-more"))
        }
        if (loading) item(key = "loading") {
            Text(stringResource(app.sabbaq.R.string.ref_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun agoText(unit: Int, n: Long): String = when {
    unit == 0 && n < 1 -> stringResource(R.string.an_ago_now)
    unit == 0 -> stringResource(R.string.an_ago_min, n)
    unit == 1 -> stringResource(R.string.an_ago_hour, n)
    else -> stringResource(R.string.an_ago_day, n)
}

private fun tabLabel(key: String): Int = when (key) {
    TAB_ALL -> R.string.an_tab_all
    TAB_UNREAD -> R.string.an_tab_unread
    "autoheal" -> R.string.an_cat_autoheal
    "engine" -> R.string.an_cat_engine
    "payments" -> R.string.an_cat_payments
    "support" -> R.string.an_cat_support
    "drivers" -> R.string.an_cat_drivers
    "system" -> R.string.an_cat_system
    "agents" -> R.string.an_cat_agents
    else -> R.string.an_cat_other
}
