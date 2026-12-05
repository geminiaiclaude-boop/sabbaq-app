package app.sabbaq.ui.admin

import androidx.compose.ui.semantics.clearAndSetSemantics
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
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.toMutableStateList
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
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
import app.sabbaq.admin.R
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
enum class PaymentsPart { REQUESTS, REVENUE, CODES, BANK, AGENTS }

/** The sub-pages of «التواصل». */
enum class CommsPart { SUPPORT, NOTIFICATIONS, ANNOUNCEMENTS, SOCIAL, ROAD_ALERTS }

/** The sub-pages of «الإعدادات». */
enum class SettingsPart { SWITCHES, SECURITY, OFFER, ENGINE, REFERRALS, RELEASES, PLACES, LEARNING, PROFILES, ADMINS, AUDIT }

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
    data class OpenJourney(val scope: String) : AdminRequest
}

private typealias Access = app.sabbaq.admin.AdminAccess.Access

private const val HOME_POLL_MILLIS = 30_000L

/**
 * The native administration. The account's admin role is confirmed once on entry; after that
 * every call carries the app's own session and the server's require_admin() checks it, so there
 * is no second sign-in and no web page in between. Each section loads only when opened.
 */
@Composable
fun AdminPanel(
    /**
     * The administration app signs a refused account out (review 2026-11-24): no longer an administrator, or its session
     * gone ([Boolean] true). Without it the panel shows the refusal with «retry», as it did inside the drivers' app.
     */
    onDenied: ((sessionLost: Boolean) -> Unit)? = null,
    /**
     * Whether the panel is open right now: confirmed and not locked (audit 05 H-01). The shell's bell and the inbox a
     * tapped notification asks for wait on it, since they draw outside this panel's cover.
     */
    onOpenChange: (Boolean) -> Unit = {},
    /**
     * Sign out from the lock or a failed check (audit 05 H-02): the drawer hides its own while the panel is closed, so a
     * phone whose lock cannot be confirmed left the administrator with no way out.
     */
    onSignOut: (() -> Unit)? = null,
) {
    val session = remember { AdminSession.current() }
    var attempt by remember { mutableIntStateOf(0) }
    var access by remember { mutableStateOf(Access.CHECKING) }
    var accessFailure by remember { mutableStateOf<FeatureFailure?>(null) }
    // Once the panel was open, the idle lock and the re-check draw over it instead of replacing it, so every unsaved
    // draft below survives the 15-minute lock (review admin #27). Only a refused role removes it.
    var everGranted by remember { mutableStateOf(false) }

    LaunchedEffect(attempt) {
        access = Access.CHECKING
        val result = app.sabbaq.admin.AdminNetwork.access()
        accessFailure = result.exceptionOrNull()?.let(SupabaseClient::featureFailureOf)
        // The role decides what the panel shows (0124). A server before 0124 answers without one (full); a role that
        // could not be read is a failed check to retry (audit 05 H-04: read as full, a support administrator saw every
        // section, and the first refusal then locked the panel as a lost session).
        val role = if (result.getOrNull() == true) app.sabbaq.admin.AdminRepository.myRole() else null
        if (role?.isFailure == true) accessFailure = SupabaseClient.featureFailureOf(role.exceptionOrNull())
        val resolved = app.sabbaq.admin.AdminAccess.resolve(result.getOrNull(), role?.isSuccess, accessFailure)
        // The role is set before the panel opens, never after (Gemini 279 #179).
        if (resolved == Access.GRANTED) session.role = AdminRoles.of(role?.getOrNull())
        access = resolved
        when (access) {
            // A grant never lifts the lock: only the phone's confirmation does (audit 18 C1: a check made again after a
            // rotation opened a locked panel).
            Access.GRANTED -> { session.lockIfIdle(); everGranted = true }
            Access.DENIED -> if (result.getOrNull() == false) everGranted = false
            else -> Unit
        }
        if (access == Access.DENIED) onDenied?.invoke(accessFailure == FeatureFailure.SESSION)
    }
    // Support files of purged conversations are deleted to save storage (0085), at most once a day, in the background.
    val cleanupContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    LaunchedEffect(access) {
        if (access != Access.GRANTED || !AdminRoles.can(session.role, AdminRoles.Ability.FILE_CLEANUP)) return@LaunchedEffect
        val now = System.currentTimeMillis()
        val prefs = cleanupContext.getSharedPreferences(app.sabbaq.admin.AdminPrefs.FILE, android.content.Context.MODE_PRIVATE)
        // Each sweep keeps its own day (audit 15 D-02): a receipt sweep that failed is tried at the next opening, not a
        // day later because the support sweep worked.
        if (now - prefs.getLong(app.sabbaq.admin.AdminPrefs.SUPPORT_CLEANUP_AT, 0L) >= 24 * 3_600_000L) {
            if (app.sabbaq.admin.AdminFiles.deleteSupportOrphans().isSuccess) prefs.edit().putLong(app.sabbaq.admin.AdminPrefs.SUPPORT_CLEANUP_AT, now).apply()
        }
        if (now - prefs.getLong(app.sabbaq.admin.AdminPrefs.RECEIPT_CLEANUP_AT, 0L) >= 24 * 3_600_000L) {
            if (app.sabbaq.admin.AdminFiles.deleteReceiptOrphans().isSuccess) prefs.edit().putLong(app.sabbaq.admin.AdminPrefs.RECEIPT_CLEANUP_AT, now).apply()
        }
    }
    // Inactivity locks the panel; the lock is checked again whenever the screen comes back.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, access) {
        if (access != Access.GRANTED) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                if (session.lockIfIdle()) break
                // Woken at the moment the limit is reached, not up to half a minute after (audit 18 F1).
                delay((AdminSession.idleLimitMillis - session.idleMillis()).coerceIn(1_000L, 30_000L))
            }
        }
    }

    Box(Modifier.fillMaxSize().pointerInput(Unit) {
        awaitPointerEventScope { while (true) { awaitPointerEvent(PointerEventPass.Initial); session.touch() } }
    }) {
        val covered = access != Access.GRANTED || session.locked != null
        LaunchedEffect(covered) { onOpenChange(!covered) }
        // Under the cover the panel is out of reach of TalkBack and the back key too, not only of touch (audit A6-03).
        if (access == Access.GRANTED || (everGranted && access != Access.DENIED)) Box(
            if (covered) Modifier.fillMaxSize().clearAndSetSemantics {} else Modifier.fillMaxSize()
        ) { AdminWorkspace(session) }
        BackHandler(enabled = covered && session.locked != null) {}
        if (covered) AdminCover(opaque = everGranted) {
            when {
                access == Access.CHECKING -> {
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
                    signOut = onSignOut,
                )
                // After the idle lock the phone's own lock confirms who is there before the role is asked again
                // (audit A6-03: the same tap reopened the panel for anyone holding an unlocked phone).
                else -> {
                    var unavailable by remember { mutableStateOf(false) }
                    val confirm = rememberDeviceConfirm(onUnavailable = { unavailable = true }) { session.unlock(); attempt++ }
                    val context = androidx.compose.ui.platform.LocalContext.current
                    AdminGate(
                        if (unavailable) stringResource(R.string.adm_lock_unavailable) else session.locked.orEmpty(),
                        retry = { unavailable = false; confirm() },
                        retryText = stringResource(R.string.adm_continue),
                        signOut = onSignOut,
                        // A phone with no screen lock is sent where one is set (Gemini 279 #178).
                        settings = if (!unavailable) null else ({
                            runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        }),
                    )
                }
            }
        }
        AdminToastHost(Modifier.align(Alignment.TopCenter))
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { AdminToast.reset(); onOpenChange(false) } }
}

/**
 * The lock, the access check or its failure drawn over the workspace: opaque so nothing of the panel shows while it is
 * locked, and it takes every touch so nothing below can be pressed.
 */
@Composable
private fun AdminCover(opaque: Boolean, content: @Composable () -> Unit) {
    Box(
        Modifier.fillMaxSize()
            .then(if (opaque) Modifier.background(MaterialTheme.colorScheme.background) else Modifier)
            .pointerInput(Unit) { awaitPointerEventScope { while (true) { awaitPointerEvent().changes.forEach { it.consume() } } } }
            .testTag("admin-cover"),
    ) { AdminCentered(content) }
}

/**
 * Asks for the phone's own unlock (fingerprint, face, PIN, pattern) and then runs [onConfirmed]; a phone with no screen
 * lock has nothing to ask, so it runs at once. A phone with a lock whose confirmation cannot be shown stays locked
 * ([onUnavailable], audit 05 H-02: any failure opened the panel without a check). BiometricPrompt is the supported
 * prompt (the keyguard intent is deprecated since Android 10); the intent stays only where the prompt cannot run.
 */
@Composable
internal fun rememberDeviceConfirm(onUnavailable: () -> Unit, onConfirmed: () -> Unit): () -> Unit {
    val context = androidx.compose.ui.platform.LocalContext.current
    val latest = androidx.compose.runtime.rememberUpdatedState(onConfirmed)
    val latestUnavailable = androidx.compose.runtime.rememberUpdatedState(onUnavailable)
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result -> if (result.resultCode == android.app.Activity.RESULT_OK) latest.value() }
    return remember(context) {
        {
            val keyguard = context.getSystemService(android.app.KeyguardManager::class.java)
            val activity = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
                .firstOrNull { it is androidx.fragment.app.FragmentActivity } as? androidx.fragment.app.FragmentActivity
            // A strong biometric or the phone's own lock (audit 18 C2); Android 9–10 take no strong-or-credential pair.
            val allowed = (if (android.os.Build.VERSION.SDK_INT >= 30) androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
                else androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK) or
                androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
            // A phone with no screen lock cannot confirm who holds it: the panel stays locked and says why (audit 18 C2).
            if (keyguard?.isDeviceSecure != true) latestUnavailable.value()
            else if (activity != null && app.sabbaq.admin.AdminLock.usePrompt(android.os.Build.VERSION.SDK_INT,
                    androidx.biometric.BiometricManager.from(context).canAuthenticate(allowed))) {
                val prompt = androidx.biometric.BiometricPrompt(activity, androidx.core.content.ContextCompat.getMainExecutor(context),
                    object : androidx.biometric.BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: androidx.biometric.BiometricPrompt.AuthenticationResult) { latest.value() }
                        // Cancelled or refused: the panel stays locked and «continue» asks again.
                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            if (app.sabbaq.admin.AdminLock.unavailable(errorCode)) latestUnavailable.value()
                        }
                    })
                val info = androidx.biometric.BiometricPrompt.PromptInfo.Builder()
                    .setTitle(if (LocaleManager.isArabic()) "لوحة إدارة سبّاق" else "Sabbaq administration")
                    .setSubtitle(if (LocaleManager.isArabic()) "تأكيد أنك صاحب الجوال" else "Confirm it is you")
                    .setAllowedAuthenticators(allowed)
                    .build()
                runCatching { prompt.authenticate(info) }.onFailure { latestUnavailable.value() }
            } else {
                @Suppress("DEPRECATION")
                val intent = keyguard.createConfirmDeviceCredentialIntent(
                    if (LocaleManager.isArabic()) "لوحة إدارة سبّاق" else "Sabbaq administration",
                    if (LocaleManager.isArabic()) "تأكيد أنك صاحب الجوال" else "Confirm it is you",
                )
                if (intent == null) latestUnavailable.value()
                else runCatching { launcher.launch(intent) }.onFailure { latestUnavailable.value() }
            }
        }
    }
}

@Composable
private fun AdminCentered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) { content() }
    }
}

@Composable
internal fun AdminGate(message: String, retry: () -> Unit, retryText: String = "", signOut: (() -> Unit)? = null,
                       settings: (() -> Unit)? = null) {
    Column(Modifier.widthIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SabbaqCard(title = stringResource(R.string.adm_panel_title)) {
            SabbaqMessage(message, isError = true)
            SabbaqButton(retryText.ifEmpty { stringResource(app.sabbaq.R.string.ss_retry) }, onClick = retry, modifier = Modifier.testTag("admin-retry"))
            if (settings != null) androidx.compose.material3.OutlinedButton(onClick = settings, modifier = Modifier.testTag("admin-gate-security")) {
                Text(stringResource(R.string.adm_security_settings))
            }
            if (signOut != null) androidx.compose.material3.TextButton(onClick = signOut, modifier = Modifier.testTag("admin-gate-sign-out")) {
                Text(stringResource(R.string.ad_shell_logout_btn))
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
    // The statistics card a notice opened (AdminDeepLink.STATS_*), scrolled to once its section shows it.
    var statsFocus by rememberSaveable { mutableStateOf<String?>(null) }
    val open: (AdminRequest) -> Unit = { next ->
        request = next
        AdminRequestTick.n++
        when (next) {
            is AdminRequest.DiagnoseDriver, is AdminRequest.DiagnoseSupportId, AdminRequest.LoginHealth -> section = AdminSection.DIAGNOSIS
            is AdminRequest.NotifyDriver, AdminRequest.NotifyGroup -> { section = AdminSection.COMMS; commsPart = CommsPart.NOTIFICATIONS }
            is AdminRequest.MessageDriver -> { section = AdminSection.COMMS; commsPart = CommsPart.SUPPORT }
            is AdminRequest.OpenDriver, is AdminRequest.OpenDrivers, is AdminRequest.OpenJourney -> section = AdminSection.DRIVERS
        }
    }
    val go: (HomeTarget) -> Unit = { target ->
        when (target) {
            is HomeTarget.Drivers -> open(AdminRequest.OpenDrivers(target.filter, target.query))
            HomeTarget.PaymentRequests -> { section = AdminSection.PAYMENTS; paymentsPart = PaymentsPart.REQUESTS }
            HomeTarget.Codes -> { section = AdminSection.PAYMENTS; paymentsPart = PaymentsPart.CODES }
            HomeTarget.Revenue -> { section = AdminSection.PAYMENTS; paymentsPart = PaymentsPart.REVENUE }
            HomeTarget.Agents -> { section = AdminSection.PAYMENTS; paymentsPart = PaymentsPart.AGENTS }
            HomeTarget.Support -> { section = AdminSection.COMMS; commsPart = CommsPart.SUPPORT }
            HomeTarget.Learning -> { section = AdminSection.SETTINGS; settingsPart = SettingsPart.LEARNING }
            HomeTarget.GroupMessage -> open(AdminRequest.NotifyGroup)
            HomeTarget.Engine -> { section = AdminSection.SETTINGS; settingsPart = SettingsPart.ENGINE }
            HomeTarget.Releases -> { section = AdminSection.SETTINGS; settingsPart = SettingsPart.RELEASES }
            HomeTarget.LoginProblems -> open(AdminRequest.LoginHealth)
            HomeTarget.Journey -> open(AdminRequest.OpenJourney(app.sabbaq.admin.DriverJourneys.NEW))
            is HomeTarget.SupportId -> open(AdminRequest.DiagnoseSupportId(target.id))
            is HomeTarget.StatsCard -> { section = AdminSection.STATS; statsFocus = target.key }
            HomeTarget.StuckDrivers -> open(AdminRequest.OpenJourney(app.sabbaq.admin.DriverJourneys.ACTIVE))
            HomeTarget.Security -> { section = AdminSection.SETTINGS; settingsPart = SettingsPart.SECURITY }
        }
    }
    // Only what the role can use (0124); a section asked for outside it shows the home page.
    val allowed = AdminRoles.sections(session.role)
    val shownSection = section.takeIf { it in allowed } ?: AdminSection.HOME
    // Back returns to the section opened before, then home (audit 18 M4: it went home at once).
    val visited = rememberSaveable(saver = androidx.compose.runtime.saveable.listSaver<androidx.compose.runtime.snapshots.SnapshotStateList<String>, String>(
        save = { it.toList() }, restore = { it.toMutableStateList() })) { androidx.compose.runtime.mutableStateListOf<String>() }
    var lastSection by rememberSaveable { mutableStateOf(shownSection.name) }
    LaunchedEffect(shownSection) {
        if (shownSection.name != lastSection) {
            if (visited.lastOrNull() == shownSection.name) visited.removeAt(visited.lastIndex) else visited.add(lastSection)
            while (visited.size > 10) visited.removeAt(0)
            lastSection = shownSection.name
        }
    }
    BackHandler(enabled = shownSection != AdminSection.HOME) {
        section = visited.removeLastOrNull()?.let { name -> AdminSection.entries.firstOrNull { it.name == name } }?.takeIf { it in allowed } ?: AdminSection.HOME
    }
    // A tapped notice that names a place opens it once the panel is open (audit 18 M4, §8.5).
    val deepLink = app.sabbaq.admin.AdminDeepLink.pending
    LaunchedEffect(deepLink, session.locked) {
        if (deepLink != null && session.locked == null) {
            app.sabbaq.admin.AdminDeepLink.pending = null
            app.sabbaq.admin.AdminDeepLink.alertsOpen = false
            // A place this role cannot open shows the notices page instead, never nothing.
            if (AdminRoles.reaches(session.role, deepLink)) go(deepLink) else app.sabbaq.admin.AdminDeepLink.alertsOpen = true
        }
    }
    // A tapped phone notice is read on the server once the panel is open (0208).
    val pendingRead = app.sabbaq.admin.AdminDeepLink.pendingRead
    LaunchedEffect(pendingRead, session.locked) {
        if (pendingRead != null && session.locked == null) {
            app.sabbaq.admin.AdminDeepLink.pendingRead = null
            app.sabbaq.admin.AdminAlerts.markRead(listOf(pendingRead))
        }
    }

    // One poll feeds the home page and every badge, in every section.
    val lifecycleOwner = LocalLifecycleOwner.current
    // Nothing is fetched while the panel is locked (audit A6-03: the drivers' data kept coming under the lock), nor with
    // no network; its return starts the poll again at once, not after a backoff of up to five minutes (Gemini 279 #186).
    val online = app.sabbaq.ui.rememberIsOnline()
    LaunchedEffect(lifecycleOwner, homeReload, session.locked, online) {
        if (session.locked != null || !online) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var failures = 0
            while (true) {
                // The spinner only for a first load: a refresh in the background does not flicker the page (audit 18 F2).
                homeLoading = home == null
                AdminRepository.home().fold(
                    onSuccess = { home = it; homeFailure = null; supportUnread = null; failures = 0 },
                    onFailure = { failures++; homeFailure = session.failureOf(it, if (ar) "تعذر تحميل الرئيسية. تحقق من الاتصال." else "Could not load the home page. Check the connection.").text },
                )
                homeLoading = false
                // A role changed by a full administrator reaches this panel within the poll (audit 20 §8.15): its sections
                // follow it without signing out; a removed administrator is refused by the next call and leaves.
                if (failures == 0) AdminRepository.myRole().getOrNull()?.let { AdminRoles.of(it) }?.takeIf { it != session.role }?.let { session.role = it }
                // The bell's count from the same poll (0208): the server's unread, whatever was dismissed on the phone.
                if (failures == 0) app.sabbaq.admin.AdminAlerts.load(limit = 1, unreadOnly = true).getOrNull()?.let {
                    app.sabbaq.admin.AdminDeepLink.unread = it.unread["all"] ?: 0
                }
                // Failing (offline, a server down): asked again less often, up to five minutes; back to every 30 s once it answers.
                delay((HOME_POLL_MILLIS shl failures.coerceAtMost(4)).coerceAtMost(300_000L))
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
                        // A limited role says so under the title (audit 18 §7.1): what the panel hides is its role, not a fault.
                        Text(if (session.role == AdminRoles.FULL) stringResource(R.string.adm_panel_sub)
                            else stringResource(R.string.ad_role_line, AdminRoles.label(session.role), AdminRoles.describe(session.role)),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    // Lock now, from every section: one tap, where a lock is looked for (owner, 2026-12-05).
                    androidx.compose.material3.IconButton(onClick = { session.lock(if (ar) "أُقفلت اللوحة." else "The panel is locked.") },
                        modifier = Modifier.testTag("admin-lock-top")) {
                        Icon(Icons.Outlined.Lock, contentDescription = stringResource(R.string.ad_lock_now))
                    }
                }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup()
                        .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    allowed.forEach { entry ->
                        val count = badges[entry] ?: 0
                        val label = stringResource(entry.labelRes)
                        val described = stringResource(R.string.adm_section_waiting_cd, label, count)
                        SabbaqChip(
                            selected = entry == shownSection,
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
            // The notices page over the section (the shell's bell or a tapped notice of no place); back closes it.
            if (app.sabbaq.admin.AdminDeepLink.alertsOpen) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    AdminAlertsPage(session, onOpen = { target ->
                        app.sabbaq.admin.AdminDeepLink.alertsOpen = false
                        go(target)
                    }, onClose = { app.sabbaq.admin.AdminDeepLink.alertsOpen = false })
                }
                return@Box
            }
            val consume: () -> AdminRequest? = { request.also { request = null } }
            // Each section and part keeps its saved drafts while another one is open (review admin #14, #19).
            val pages = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
            pages.SaveableStateProvider(shownSection.name) { when (shownSection) {
                AdminSection.HOME -> AdminHomeSection(h, homeFailure, homeLoading, onRefresh = { homeReload++ }, go = go, role = session.role)
                AdminSection.STATS -> AdminStatsSection(session, go, focus = statsFocus, onFocused = { statsFocus = null })
                AdminSection.DRIVERS -> AdminDriversSection(session, consume, open)
                AdminSection.PAYMENTS -> Column(Modifier.fillMaxSize()) {
                    val payParts = AdminRoles.paymentsParts(session.role)
                    // A part outside the role shows the first allowed one; nothing is written while composing (audit 18 F4).
                    val shownPay = paymentsPart.takeIf { it in payParts } ?: payParts.first()
                    AdminSubTabs(listOf(PaymentsPart.REQUESTS to (stringResource(R.string.ad_transfer_requests)),
                        PaymentsPart.REVENUE to (stringResource(R.string.ad_revenue)), PaymentsPart.CODES to stringResource(R.string.adm_sec_codes),
                        PaymentsPart.BANK to (stringResource(R.string.ad_bank_transfer)),
                        PaymentsPart.AGENTS to stringResource(R.string.an_cat_agents)).filter { it.first in payParts },
                        shownPay, { paymentsPart = it }, tag = { "admin-payments-${it.name.lowercase()}" },
                        badge = { if (it == PaymentsPart.REQUESTS) h?.pendingPayments ?: 0 else 0 })
                    Box(Modifier.weight(1f)) {
                        when (shownPay) {
                            PaymentsPart.REQUESTS -> pages.SaveableStateProvider("payments-requests") { AdminScrollPage { AdminPaymentRequestsCard(session) } }
                            PaymentsPart.REVENUE -> pages.SaveableStateProvider("payments-revenue") { AdminScrollPage { AdminRevenueCard(session) } }
                            PaymentsPart.CODES -> pages.SaveableStateProvider("payments-codes") { AdminCodesSection(session) { open(AdminRequest.OpenDriver(it)) } }
                            PaymentsPart.BANK -> pages.SaveableStateProvider("payments-bank") { AdminScrollPage { AdminPaymentSettingsCard(session) } }
                            PaymentsPart.AGENTS -> pages.SaveableStateProvider("payments-agents") { AdminAgentsSection(session) { open(AdminRequest.OpenDriver(it)) } }
                        }
                    }
                }
                AdminSection.COMMS -> Column(Modifier.fillMaxSize()) {
                    val commParts = AdminRoles.commsParts(session.role)
                    val shownComms = commsPart.takeIf { it in commParts } ?: commParts.first()
                    if (!typing && commParts.size > 1) AdminSubTabs(listOf(CommsPart.SUPPORT to stringResource(R.string.adm_sec_support), CommsPart.NOTIFICATIONS to stringResource(R.string.adm_sec_notifications),
                        CommsPart.ANNOUNCEMENTS to (stringResource(R.string.ad_announcements)), CommsPart.SOCIAL to (stringResource(R.string.ad_sabbaq_accounts)), CommsPart.ROAD_ALERTS to stringResource(R.string.ad_road_alerts)).filter { it.first in commParts },
                        shownComms, { commsPart = it }, tag = { "admin-comms-${it.name.lowercase()}" },
                        badge = { if (it == CommsPart.SUPPORT) badges[AdminSection.COMMS] ?: 0 else 0 })
                    Box(Modifier.weight(1f)) {
                        pages.SaveableStateProvider("comms-" + shownComms.name) { when (shownComms) {
                            CommsPart.SUPPORT -> AdminSupportSection(session, consume, open, onUnread = { supportUnread = it })
                            CommsPart.NOTIFICATIONS -> AdminNotificationsSection(session, consume)
                            CommsPart.ANNOUNCEMENTS -> AdminAnnouncementsSection(session)
                            CommsPart.SOCIAL -> AdminSocialLinksSection(session)
                            CommsPart.ROAD_ALERTS -> AdminRoadAlertsSection(session)
                        } }
                    }
                }
                AdminSection.DIAGNOSIS -> AdminTelemetrySection(session, consume, open)
                AdminSection.SETTINGS -> Column(Modifier.fillMaxSize()) {
                    AdminSubTabs(listOf(SettingsPart.SWITCHES to stringResource(R.string.ad_switches_tab), SettingsPart.SECURITY to stringResource(R.string.ad_security_tab), SettingsPart.OFFER to stringResource(R.string.adm_sec_policy), SettingsPart.ENGINE to (stringResource(R.string.ad_remote_engine)), SettingsPart.REFERRALS to (stringResource(R.string.ad_referrals_2)),
                        SettingsPart.RELEASES to (stringResource(R.string.ad_releases)), SettingsPart.PLACES to (stringResource(R.string.ad_places)),
                        SettingsPart.LEARNING to (stringResource(R.string.ad_learning)), SettingsPart.PROFILES to stringResource(R.string.adm_sec_profiles),
                        SettingsPart.ADMINS to (stringResource(R.string.ad_administrators)), SettingsPart.AUDIT to (stringResource(R.string.ad_audit_log))),
                        settingsPart, { settingsPart = it }, tag = { "admin-settings-${it.name.lowercase()}" },
                        badge = { if (it == SettingsPart.LEARNING) h?.learningWaiting ?: 0 else 0 })
                    Box(Modifier.weight(1f)) {
                        pages.SaveableStateProvider("settings-" + settingsPart.name) { when (settingsPart) {
                            SettingsPart.SWITCHES -> AdminSwitchesSection(session)
                            SettingsPart.SECURITY -> AdminSecuritySection(onLockNow = { session.lock(if (ar) "أُقفلت اللوحة." else "The panel is locked.") })
                            SettingsPart.OFFER -> AdminPolicySection(session, PolicyPart.OFFER)
                            SettingsPart.ENGINE -> AdminEngineSection(session)
                            SettingsPart.REFERRALS -> AdminPolicySection(session, PolicyPart.REFERRALS) { open(AdminRequest.OpenDriver(it)) }
                            SettingsPart.RELEASES -> AdminPolicySection(session, PolicyPart.RELEASES)
                            SettingsPart.PLACES -> AdminPolicySection(session, PolicyPart.PLACES)
                            SettingsPart.LEARNING -> AdminPolicySection(session, PolicyPart.LEARNING)
                            SettingsPart.PROFILES -> AdminProfilesSection(session)
                            SettingsPart.ADMINS -> AdminAdminsCard(session)
                            SettingsPart.AUDIT -> AdminAuditSection(session)
                        } }
                    }
                }
            } }
        }
    }
}

/** One card or more on a page that scrolls. */
@Composable
internal fun AdminScrollPage(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
}

/** Moves with every request the panel hands a section, so a section already open reads the new one too (audit 19 M-10). */
internal object AdminRequestTick {
    var n by androidx.compose.runtime.mutableIntStateOf(0)
}
