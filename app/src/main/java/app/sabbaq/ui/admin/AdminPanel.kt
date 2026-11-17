package app.sabbaq.ui.admin

import app.sabbaq.ui.SabbaqChip
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.horizontalScroll
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.sabbaq.LocaleManager
import app.sabbaq.R
import androidx.compose.ui.res.stringResource
import app.sabbaq.admin.AdminHome
import app.sabbaq.admin.AdminRepository
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import app.sabbaq.network.SupabaseClient
import app.sabbaq.network.SupabaseClient.FeatureFailure
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqCard
import app.sabbaq.ui.SabbaqMessage
import kotlinx.coroutines.delay

/**
 * Seven sections (owner, 2026-11-03; statistics 2026-11-08): what waits first, the app's statistics, then drivers,
 * money, messages, diagnosis and settings.
 */
enum class AdminSection(val labelRes: Int) {
    HOME(R.string.adm_sec_home),
    STATS(R.string.adm_sec_stats),
    DRIVERS(R.string.adm_sec_drivers),
    PAYMENTS(R.string.adm_sec_payments),
    COMMS(R.string.adm_sec_comms),
    DIAGNOSIS(R.string.adm_sec_telemetry),
    SETTINGS(R.string.adm_sec_settings),
}

/** The sub-pages of «المدفوعات». */
enum class PaymentsPart { REQUESTS, REVENUE, CODES, BANK }

/** The sub-pages of «التواصل». */
enum class CommsPart { SUPPORT, NOTIFICATIONS, ANNOUNCEMENTS, SOCIAL }

/** The sub-pages of «الإعدادات». */
enum class SettingsPart { OFFER, ENGINE, REFERRALS, RELEASES, PLACES, LEARNING, PROFILES, ADMINS, AUDIT }

/** What one section asks another to open: a driver's diagnosis, a notification to one driver, a chat. */
sealed interface AdminRequest {
    data class DiagnoseDriver(val driverId: String, val name: String) : AdminRequest
    data class DiagnoseSupportId(val supportId: String) : AdminRequest
    data class NotifyDriver(val driverId: String, val name: String) : AdminRequest
    data class MessageDriver(val driverId: String) : AdminRequest
    data class OpenDriver(val driverId: String) : AdminRequest
    data class OpenDrivers(val filter: app.sabbaq.admin.DriverFilter, val query: String) : AdminRequest
    data object NotifyGroup : AdminRequest
    data object LoginHealth : AdminRequest
}

private enum class Access { CHECKING, GRANTED, DENIED, FAILED }

private const val HOME_POLL_MILLIS = 30_000L

/**
 * The native administration. The account's admin role is confirmed once on entry; after that
 * every call carries the app's own session and the server's require_admin() checks it, so there
 * is no second sign-in and no web page in between. Each section loads only when opened.
 */
@Composable
fun AdminPanel() {
    val session = remember { AdminSession() }
    var attempt by remember { mutableIntStateOf(0) }
    var access by remember { mutableStateOf(Access.CHECKING) }
    var accessFailure by remember { mutableStateOf<FeatureFailure?>(null) }

    LaunchedEffect(attempt) {
        access = Access.CHECKING
        val result = SupabaseClient.adminAccess()
        accessFailure = result.exceptionOrNull()?.let(SupabaseClient::featureFailureOf)
        access = when (result.getOrNull()) {
            true -> Access.GRANTED.also { session.unlock() }
            false -> Access.DENIED
            null -> if (accessFailure == FeatureFailure.SESSION) Access.DENIED else Access.FAILED
        }
    }
    // Support files of purged conversations are deleted to save storage (0085), at most once a day, in the background.
    LaunchedEffect(access) {
        if (access != Access.GRANTED) return@LaunchedEffect
        val now = System.currentTimeMillis()
        if (now - app.sabbaq.Settings.supportCleanupAtMs < 24 * 3_600_000L) return@LaunchedEffect
        if (SupabaseClient.adminDeleteSupportOrphans().isSuccess) app.sabbaq.Settings.supportCleanupAtMs = now
    }
    // Inactivity locks the panel; the lock is checked again whenever the screen comes back.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, access) {
        if (access != Access.GRANTED) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                if (session.idleMillis() >= AdminSession.IDLE_LIMIT_MILLIS) session.lock(if (LocaleManager.isArabic()) "انتهت الجلسة بسبب عدم النشاط." else "The session ended due to inactivity.")
                delay(30_000)
            }
        }
    }

    Box(Modifier.fillMaxSize().pointerInput(Unit) {
        awaitPointerEventScope { while (true) { awaitPointerEvent(PointerEventPass.Initial); session.touch() } }
    }) {
        when {
            access == Access.CHECKING -> AdminCentered {
                CircularProgressIndicator()
                Text(stringResource(R.string.adm_checking), style = MaterialTheme.typography.bodyMedium)
            }
            access == Access.DENIED -> AdminGate(
                if (accessFailure == FeatureFailure.SESSION) stringResource(R.string.adm_denied_session)
                else stringResource(R.string.adm_denied),
                retry = { attempt++ },
            )
            access == Access.FAILED -> AdminGate(
                if (accessFailure == FeatureFailure.OFFLINE) stringResource(R.string.adm_failed_offline)
                else stringResource(R.string.adm_failed),
                retry = { attempt++ },
            )
            session.locked != null -> AdminGate(session.locked.orEmpty(), retry = { attempt++ }, retryText = stringResource(R.string.adm_continue))
            else -> AdminWorkspace(session)
        }
        AdminToastHost(Modifier.align(Alignment.TopCenter))
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { AdminToast.reset() } }
}

@Composable
private fun AdminCentered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) { content() }
    }
}

@Composable
private fun AdminGate(message: String, retry: () -> Unit, retryText: String = "") {
    AdminCentered {
        Column(Modifier.widthIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SabbaqCard(title = stringResource(R.string.adm_panel_title)) {
                SabbaqMessage(message, isError = true)
                SabbaqButton(retryText.ifEmpty { stringResource(R.string.ss_retry) }, onClick = retry, modifier = Modifier.testTag("admin-retry"))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun AdminWorkspace(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    var section by rememberSaveable { mutableStateOf(AdminSection.HOME) }
    var paymentsPart by rememberSaveable { mutableStateOf(PaymentsPart.REQUESTS) }
    var commsPart by rememberSaveable { mutableStateOf(CommsPart.SUPPORT) }
    var settingsPart by rememberSaveable { mutableStateOf(SettingsPart.OFFER) }
    var request by remember { mutableStateOf<AdminRequest?>(null) }
    var home by remember { mutableStateOf<AdminHome?>(null) }
    var homeFailure by remember { mutableStateOf<String?>(null) }
    var homeLoading by remember { mutableStateOf(false) }
    var homeReload by remember { mutableIntStateOf(0) }
    var supportUnread by remember { mutableStateOf<Int?>(null) }
    val open: (AdminRequest) -> Unit = { next ->
        request = next
        when (next) {
            is AdminRequest.DiagnoseDriver, is AdminRequest.DiagnoseSupportId, AdminRequest.LoginHealth -> section = AdminSection.DIAGNOSIS
            is AdminRequest.NotifyDriver, AdminRequest.NotifyGroup -> { section = AdminSection.COMMS; commsPart = CommsPart.NOTIFICATIONS }
            is AdminRequest.MessageDriver -> { section = AdminSection.COMMS; commsPart = CommsPart.SUPPORT }
            is AdminRequest.OpenDriver, is AdminRequest.OpenDrivers -> section = AdminSection.DRIVERS
        }
    }
    val go: (HomeTarget) -> Unit = { target ->
        when (target) {
            is HomeTarget.Drivers -> open(AdminRequest.OpenDrivers(target.filter, target.query))
            HomeTarget.PaymentRequests -> { section = AdminSection.PAYMENTS; paymentsPart = PaymentsPart.REQUESTS }
            HomeTarget.Revenue -> { section = AdminSection.PAYMENTS; paymentsPart = PaymentsPart.REVENUE }
            HomeTarget.Support -> { section = AdminSection.COMMS; commsPart = CommsPart.SUPPORT }
            HomeTarget.Learning -> { section = AdminSection.SETTINGS; settingsPart = SettingsPart.LEARNING }
            HomeTarget.GroupMessage -> open(AdminRequest.NotifyGroup)
            HomeTarget.Engine -> { section = AdminSection.SETTINGS; settingsPart = SettingsPart.ENGINE }
            HomeTarget.Releases -> { section = AdminSection.SETTINGS; settingsPart = SettingsPart.RELEASES }
            HomeTarget.LoginProblems -> open(AdminRequest.LoginHealth)
        }
    }
    BackHandler(enabled = section != AdminSection.HOME) { section = AdminSection.HOME }

    // One poll feeds the home page and every badge, in every section.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, homeReload) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                homeLoading = true
                AdminRepository.home().fold(
                    onSuccess = { home = it; homeFailure = null; supportUnread = null },
                    onFailure = { homeFailure = session.failureOf(it, if (ar) "تعذر تحميل الرئيسية. تحقق من الاتصال." else "Could not load the home page. Check the connection.").text },
                )
                homeLoading = false
                delay(HOME_POLL_MILLIS)
            }
        }
    }
    val h = home
    // The support inbox reports its own count as soon as it reads it; the next poll takes over.
    val badges = mapOf(
        AdminSection.PAYMENTS to (h?.pendingPayments ?: 0),
        AdminSection.COMMS to (supportUnread ?: h?.supportUnread ?: 0),
        AdminSection.SETTINGS to (h?.learningWaiting ?: 0),
    )

    // Typing (a reply, a field): the panel's title and tabs give their room to what is typed.
    val typing = WindowInsets.isImeVisible
    Column(Modifier.fillMaxSize()) {
        if (!typing) Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 2.dp) {
            Column {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Outlined.AdminPanelSettings, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.adm_panel_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.adm_panel_sub),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup()
                        .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AdminSection.entries.forEach { entry ->
                        val count = badges[entry] ?: 0
                        val label = stringResource(entry.labelRes)
                        val described = stringResource(R.string.adm_section_waiting_cd, label, count)
                        SabbaqChip(
                            selected = entry == section,
                            onClick = { section = entry },
                            modifier = Modifier.testTag("admin-tab-${entry.name.lowercase()}").semantics {
                                if (count > 0) contentDescription = described
                            },
                            label = {
                                if (count > 0) {
                                    BadgedBox(badge = { Badge { Text(if (count > 99) "99+" else count.toString()) } }) { Text(label) }
                                } else Text(label)
                            },
                        )
                    }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val consume: () -> AdminRequest? = { request.also { request = null } }
            when (section) {
                AdminSection.HOME -> AdminHomeSection(h, homeFailure, homeLoading, onRefresh = { homeReload++ }, go = go)
                AdminSection.STATS -> AdminStatsSection(session, go)
                AdminSection.DRIVERS -> AdminDriversSection(session, consume, open)
                AdminSection.PAYMENTS -> Column(Modifier.fillMaxSize()) {
                    AdminSubTabs(listOf(PaymentsPart.REQUESTS to (stringResource(R.string.ad_transfer_requests)),
                        PaymentsPart.REVENUE to (stringResource(R.string.ad_revenue)), PaymentsPart.CODES to stringResource(R.string.adm_sec_codes),
                        PaymentsPart.BANK to (stringResource(R.string.ad_bank_transfer))),
                        paymentsPart, { paymentsPart = it }, tag = { "admin-payments-${it.name.lowercase()}" },
                        badge = { if (it == PaymentsPart.REQUESTS) h?.pendingPayments ?: 0 else 0 })
                    Box(Modifier.weight(1f)) {
                        when (paymentsPart) {
                            PaymentsPart.REQUESTS -> AdminScrollPage { AdminPaymentRequestsCard(session) }
                            PaymentsPart.REVENUE -> AdminScrollPage { AdminRevenueCard(session) }
                            PaymentsPart.CODES -> AdminCodesSection(session)
                            PaymentsPart.BANK -> AdminScrollPage { AdminPaymentSettingsCard(session) }
                        }
                    }
                }
                AdminSection.COMMS -> Column(Modifier.fillMaxSize()) {
                    if (!typing) AdminSubTabs(listOf(CommsPart.SUPPORT to stringResource(R.string.adm_sec_support), CommsPart.NOTIFICATIONS to stringResource(R.string.adm_sec_notifications),
                        CommsPart.ANNOUNCEMENTS to (stringResource(R.string.ad_announcements)), CommsPart.SOCIAL to (stringResource(R.string.ad_sabbaq_accounts))),
                        commsPart, { commsPart = it }, tag = { "admin-comms-${it.name.lowercase()}" },
                        badge = { if (it == CommsPart.SUPPORT) badges[AdminSection.COMMS] ?: 0 else 0 })
                    Box(Modifier.weight(1f)) {
                        when (commsPart) {
                            CommsPart.SUPPORT -> AdminSupportSection(session, consume, open, onUnread = { supportUnread = it })
                            CommsPart.NOTIFICATIONS -> AdminNotificationsSection(session, consume)
                            CommsPart.ANNOUNCEMENTS -> AdminAnnouncementsSection(session)
                            CommsPart.SOCIAL -> AdminSocialLinksSection(session)
                        }
                    }
                }
                AdminSection.DIAGNOSIS -> AdminTelemetrySection(session, consume, open)
                AdminSection.SETTINGS -> Column(Modifier.fillMaxSize()) {
                    AdminSubTabs(listOf(SettingsPart.OFFER to stringResource(R.string.adm_sec_policy), SettingsPart.ENGINE to (stringResource(R.string.ad_remote_engine)), SettingsPart.REFERRALS to (stringResource(R.string.ad_referrals_2)),
                        SettingsPart.RELEASES to (stringResource(R.string.ad_releases)), SettingsPart.PLACES to (stringResource(R.string.ad_places)),
                        SettingsPart.LEARNING to (stringResource(R.string.ad_learning)), SettingsPart.PROFILES to stringResource(R.string.adm_sec_profiles),
                        SettingsPart.ADMINS to (stringResource(R.string.ad_administrators)), SettingsPart.AUDIT to (stringResource(R.string.ad_audit_log))),
                        settingsPart, { settingsPart = it }, tag = { "admin-settings-${it.name.lowercase()}" },
                        badge = { if (it == SettingsPart.LEARNING) h?.learningWaiting ?: 0 else 0 })
                    Box(Modifier.weight(1f)) {
                        when (settingsPart) {
                            SettingsPart.OFFER -> AdminPolicySection(session, PolicyPart.OFFER)
                            SettingsPart.ENGINE -> AdminEngineSection(session)
                            SettingsPart.REFERRALS -> AdminPolicySection(session, PolicyPart.REFERRALS)
                            SettingsPart.RELEASES -> AdminPolicySection(session, PolicyPart.RELEASES)
                            SettingsPart.PLACES -> AdminPolicySection(session, PolicyPart.PLACES)
                            SettingsPart.LEARNING -> AdminPolicySection(session, PolicyPart.LEARNING)
                            SettingsPart.PROFILES -> AdminProfilesSection(session)
                            SettingsPart.ADMINS -> AdminAdminsCard(session)
                            SettingsPart.AUDIT -> AdminAuditSection(session)
                        }
                    }
                }
            }
        }
    }
}

/** One card or more on a page that scrolls. */
@Composable
private fun AdminScrollPage(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
}
