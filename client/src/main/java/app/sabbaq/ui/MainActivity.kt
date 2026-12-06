package app.sabbaq.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.lifecycle.lifecycleScope
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.CardGiftcard
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.SettingsBrightness
import androidx.compose.material.icons.outlined.Settings as SettingsIcon
import androidx.compose.material.icons.outlined.SupportAgent
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.sabbaq.BuildConfig
import app.sabbaq.Settings
import app.sabbaq.R
import app.sabbaq.LocaleManager
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.res.stringResource
import app.sabbaq.ThemeMode
import app.sabbaq.network.LicenseState
import app.sabbaq.network.SupabaseClient
import app.sabbaq.notifications.NotificationAction
import app.sabbaq.notifications.NotificationCenter
import app.sabbaq.notifications.NotificationInbox
import app.sabbaq.support.SupportRepository
import app.sabbaq.service.KeeperService
import app.sabbaq.stats.OfferDecisionLogStore
import app.sabbaq.stats.OfferStatsStore
import app.sabbaq.telemetry.TelemetryRepository
import app.sabbaq.ui.theme.SabbaqDepthContent
import app.sabbaq.ui.theme.SabbaqTheme
import app.sabbaq.ui.theme.LocalSabbaqBrand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// The administration has its own app (owner, 2026-11-23): an administrator signed in here is a driver like any other.
enum class AppState { WELCOME, LOGIN, DRIVER_PANEL }
enum class SessionRestoreStatus { NONE, RESTORING, RETRYABLE_ERROR }

/** How long a failed session resume waits before it tries again by itself: 5 s, 15 s, 30 s, then every minute. */
object SessionRetry {
    fun delayMs(failures: Int): Long = when (failures) { 0 -> 5_000L; 1 -> 15_000L; 2 -> 30_000L; else -> 60_000L }
}

/**
 * What a failed session resume means. The server's explicit answer about the account (moved to another phone, blocked,
 * refused, incomplete) or a required update is final: retrying it every minute only repeated «تعذّر تحديث الجلسة».
 */
object RestoreFailure {
    enum class Kind { RETRY, DEVICE_MOVED, NO_ACCESS }

    fun kind(error: Throwable?, updateRequired: Boolean, signedIn: Boolean): Kind = when {
        !signedIn -> Kind.RETRY
        error is app.sabbaq.network.LicenseStateException && error.state == LicenseState.DEVICE_MISMATCH -> Kind.DEVICE_MOVED
        error is app.sabbaq.network.LicenseStateException -> Kind.NO_ACCESS
        updateRequired -> Kind.NO_ACCESS
        else -> Kind.RETRY
    }
}

/**
 * The announcements are asked once per process (Announcements.checkOnOpen: «once per cold start»). Seeding a saved flag
 * from savedInstanceState skipped the check after a process death, whose restored bundle is not null although the
 * shown announcement went with the process.
 */
object AnnouncementCheck {
    @Volatile private var asked = false

    /** True the first time in this process only. */
    @Synchronized fun take(): Boolean = if (asked) false else { asked = true; true }
}

/** Keeps presentation/navigation state only; a known-session route never grants authorization. */
class SessionNavigationViewModel : ViewModel() {
    var route by mutableStateOf(AppState.LOGIN)
        private set
    var sessionRestoreStatus by mutableStateOf(SessionRestoreStatus.NONE)
        private set
    private var initialized = false
    private var restoreJob: Job? = null
    /** A message for the sign-in page after a resume the server refused (the account moved to another phone). */
    var restoreNotice by mutableStateOf<Int?>(null)
        private set
    fun initialize(showWelcome: Boolean, hasSavedSession: Boolean = false) {
        if (!initialized) {
            route = when { showWelcome -> AppState.WELCOME; hasSavedSession -> AppState.DRIVER_PANEL; else -> AppState.LOGIN }
            sessionRestoreStatus = if (!showWelcome && hasSavedSession) SessionRestoreStatus.RESTORING
                else SessionRestoreStatus.NONE
            initialized = true
        }
    }
    fun welcomeFinished(hasSavedSession: Boolean = false) {
        route = if (hasSavedSession) AppState.DRIVER_PANEL else AppState.LOGIN
        sessionRestoreStatus = if (hasSavedSession) SessionRestoreStatus.RESTORING else SessionRestoreStatus.NONE
    }
    fun sessionRestoreFinished(restored: Boolean) {
        if (sessionRestoreStatus != SessionRestoreStatus.RESTORING) return
        sessionRestoreStatus = SessionRestoreStatus.NONE
        if (!restored) route = AppState.LOGIN
    }
    fun sessionRestoreUnavailable() {
        if (sessionRestoreStatus == SessionRestoreStatus.RESTORING) {
            sessionRestoreStatus = SessionRestoreStatus.RETRYABLE_ERROR
        }
    }
    /** Failed resumes in a row: the next try waits [SessionRetry.delayMs] of it. */
    private var restoreFailures = 0
    private var retryJob: Job? = null
    /**
     * A resume that failed for lack of network or a busy server is tried again by itself (owner, 2026-11-17: the driver
     * is never asked to sign in for that); the button stays for whoever does not want to wait.
     */
    private fun retryLater(context: Context) {
        retryJob?.cancel()
        val wait = SessionRetry.delayMs(restoreFailures++)
        retryJob = viewModelScope.launch {
            kotlinx.coroutines.delay(wait)
            if (sessionRestoreStatus == SessionRestoreStatus.RETRYABLE_ERROR) {
                sessionRestoreStatus = SessionRestoreStatus.RESTORING
                startSessionRestore(context)
            }
        }
    }
    fun retrySessionRestore() {
        if (sessionRestoreStatus == SessionRestoreStatus.RETRYABLE_ERROR) {
            sessionRestoreStatus = SessionRestoreStatus.RESTORING
        }
    }
    fun startSessionRestore(context: Context) {
        if (sessionRestoreStatus != SessionRestoreStatus.RESTORING || restoreJob?.isActive == true) return
        val appContext = context.applicationContext
        restoreJob = viewModelScope.launch {
            try {
                if (!SupabaseClient.hasSavedSession()) {
                    sessionRestoreFinished(restored = false)
                    return@launch
                }
                val result = SupabaseClient.restoreSession()
                when {
                    result.getOrNull() == true && SupabaseClient.hasValidLicense() -> {
                        AccountData.adopt(appContext, SupabaseClient.accountId())
                        if (SupabaseClient.subscriptionSnapshot()?.state == LicenseState.ACTIVE) {
                            Settings.knownSubscriber = true
                        }
                        KeeperService.resumeIfWanted(appContext)
                        sessionRestoreFinished(restored = true)
                    }
                    // Signed in but without access (trial or subscription ended): the driver stays
                    // in, and the work page shows «انتهى اشتراكك» with the ways to subscribe.
                    result.getOrNull() == false && SupabaseClient.accountId() != null -> {
                        AccountData.adopt(appContext, SupabaseClient.accountId())
                        sessionRestoreFinished(restored = true)
                    }
                    result.isFailure && SupabaseClient.hasSavedSession() -> when (RestoreFailure.kind(result.exceptionOrNull(),
                            SupabaseClient.appUpdateRequired, SupabaseClient.accountId() != null)) {
                        // Moved to another phone: the move is made from the sign-in page, which offers it on this phone.
                        RestoreFailure.Kind.DEVICE_MOVED -> {
                            Settings.stopMonitoring("device_moved")
                            Settings.isActive = false
                            SupabaseClient.clearSession()
                            restoreNotice = R.string.login_info_device_moved
                            sessionRestoreFinished(restored = false)
                        }
                        // Blocked, refused or an update required: the driver stays in; the work page says it
                        // («انتهى اشتراكك» / «حسابك موقوف») and the update banner offers the update.
                        RestoreFailure.Kind.NO_ACCESS -> {
                            AccountData.adopt(appContext, SupabaseClient.accountId())
                            sessionRestoreFinished(restored = true)
                        }
                        RestoreFailure.Kind.RETRY -> { sessionRestoreUnavailable(); retryLater(appContext) }
                    }
                    else -> sessionRestoreFinished(restored = false)
                }
                if (sessionRestoreStatus == SessionRestoreStatus.NONE) restoreFailures = 0
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (SupabaseClient.hasSavedSession()) { sessionRestoreUnavailable(); retryLater(appContext) }
                else sessionRestoreFinished(restored = false)
            } finally {
                restoreJob = null
                if (sessionRestoreStatus == SessionRestoreStatus.RESTORING) startSessionRestore(appContext)
            }
        }
    }
    fun authenticated() {
        restoreNotice = null
        app.sabbaq.fleet.FloatingBubble.refresh()
        sessionRestoreStatus = SessionRestoreStatus.NONE
        route = AppState.DRIVER_PANEL
    }
    fun signedOut() { sessionRestoreStatus = SessionRestoreStatus.NONE; route = AppState.LOGIN; app.sabbaq.fleet.FloatingBubble.refresh() }
}

class MainActivity : AppCompatActivity() {
    /** Each request to show the restricted-settings guide (the floating button's start with the service off). */
    private val a11yGuideRequests = androidx.compose.runtime.mutableIntStateOf(0)
    /** Each tap on a phone notification of an inbox item: the inbox opens on it. */
    private val notificationRequests = androidx.compose.runtime.mutableIntStateOf(0)

    companion object {
        /** Sabbaq is on the screen: what the card says needs no notification (Gemini 279 #276). */
        @Volatile var visible = false
        const val ROUTE_A11Y_GUIDE = "a11y_guide"
        const val ROUTE_NOTIFICATIONS = "notifications"
    }

    /** The update notification's «تحديث الآن»: download, check and install the announced version. */
    private fun startUpdateIfAsked(intent: Intent?) {
        if (intent?.getStringExtra(app.sabbaq.fleet.FloatingBubble.EXTRA_ROUTE) != app.sabbaq.fleet.UpdateNotifier.ROUTE_UPDATE) return
        intent.removeExtra(app.sabbaq.fleet.FloatingBubble.EXTRA_ROUTE)
        val release = app.sabbaq.fleet.FleetRepository.release.value
        if (release.state(app.sabbaq.BuildConfig.VERSION_CODE.toLong()) == app.sabbaq.core.UpdateState.NONE) return
        app.sabbaq.fleet.ApkUpdater.start(this, release)
    }

    /** The reminder's «شغّل سبّاق»: the app is in front, so the system lets monitoring start (MonitoringStarter). */
    private fun startMonitoringIfAsked(intent: Intent?) {
        if (intent?.getStringExtra(app.sabbaq.fleet.FloatingBubble.EXTRA_ROUTE) != app.sabbaq.service.PausedOfferReminder.ROUTE_START) return
        intent.removeExtra(app.sabbaq.fleet.FloatingBubble.EXTRA_ROUTE)
        val token = intent.getStringExtra(app.sabbaq.service.PausedOfferReminder.EXTRA_START_TOKEN)
        intent.removeExtra(app.sabbaq.service.PausedOfferReminder.EXTRA_START_TOKEN)
        // Only Sabbaq's own reminder carries the secret: another app's intent opens the app and starts nothing.
        if (!app.sabbaq.service.PausedOfferReminder.takeStartToken(token)) return
        val why = app.sabbaq.service.MonitoringStarter.start(this)
        runCatching { app.sabbaq.telemetry.TelemetryRepository.trace(app.sabbaq.core.TelemetryStage.PAUSED,
            if (why == null) "monitoring_on:reminder" else "reminder_start_fail.$why") }
        // Not started: off everywhere, the wish kept (PendingStart), as the tile and the floating control do (audit A3-10:
        // the switch stayed on, the gate open, while every screen said «stopped»).
        if (why != null) {
            app.sabbaq.Settings.isActive = false
            if (app.sabbaq.Settings.monitoringWanted) app.sabbaq.Settings.stopMonitoring("start_failed")
        }
        if (why == null) android.widget.Toast.makeText(this,
            if (app.sabbaq.LocaleManager.isArabic()) "تم تشغيل سبّاق" else "Sabbaq started", android.widget.Toast.LENGTH_SHORT).show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        startUpdateIfAsked(intent)
        startMonitoringIfAsked(intent)
        routeFromIntent(intent)
    }

    private fun routeFromIntent(intent: Intent?) {
        when (intent?.getStringExtra(app.sabbaq.fleet.FloatingBubble.EXTRA_ROUTE)) {
            ROUTE_A11Y_GUIDE -> {
                intent.removeExtra(app.sabbaq.fleet.FloatingBubble.EXTRA_ROUTE)
                a11yGuideRequests.intValue += 1
            }
            ROUTE_NOTIFICATIONS -> {
                intent.removeExtra(app.sabbaq.fleet.FloatingBubble.EXTRA_ROUTE)
                notificationRequests.intValue += 1
            }
        }
    }

    /** On screen: a celebration that waited (a gain that came in the background) plays now. */
    override fun onStart() {
        super.onStart()
        visible = true
        app.sabbaq.celebrate.CelebrationCenter.onForeground()
        app.sabbaq.service.MonitoringStarter.tryPending(this, "app")
        // A keeper started from the background (boot) runs without the location type; from the foreground Android
        // grants it, so the zone stage gets live positions again.
        if (Settings.monitoringWanted && app.sabbaq.service.KeeperService.isRunning && app.sabbaq.service.KeeperService.withoutLocation) {
            app.sabbaq.service.KeeperService.resumeIfWanted(this)
        }
    }

    override fun onStop() {
        visible = false
        app.sabbaq.celebrate.CelebrationCenter.onBackground()
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) startUpdateIfAsked(intent)
        if (savedInstanceState == null) startMonitoringIfAsked(intent)
        val navigation = ViewModelProvider(this)[SessionNavigationViewModel::class.java]
        val loginFlow = ViewModelProvider(this)[LoginFlowModel::class.java]
        navigation.initialize(
            showWelcome = !OnboardingPreferences.isComplete(this),
            hasSavedSession = SupabaseClient.hasSavedSession(),
        )
        // After the route is set, so a cold start from a notification or the floating control finds the session's route
        // (audit A5-06). Only on a fresh start: a rotation keeps the route the driver is on.
        if (savedInstanceState == null) routeFromIntent(intent)
        setContent {
            var mode by remember { mutableStateOf(Settings.themeMode) }
            var showA11yDisclosure by remember { mutableStateOf(false) }
            var showRestrictedA11yGuidance by remember { mutableStateOf(false) }
            // The floating button found the service off on a sideloaded phone: the guide opens by itself.
            LaunchedEffect(a11yGuideRequests.intValue) { if (a11yGuideRequests.intValue > 0) showRestrictedA11yGuidance = true }
            var permissionMessage by remember { mutableStateOf<String?>(null) }
            val systemDark = isSystemInDarkTheme()
            val dark = when (mode) { ThemeMode.SYSTEM -> systemDark; ThemeMode.DARK -> true; ThemeMode.LIGHT -> false }
            var notificationsGranted by remember { mutableStateOf(hasNotificationPermission()) }
            // Read again on every return (audit 04 4.1): granted in the system settings the refusal opened, it stayed
            // «off» on every screen until the activity was made again.
            androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                notificationsGranted = hasNotificationPermission()
            }
            var filterSavePending by remember { mutableStateOf(false) }
            var hasUnpersistedFilterChanges by remember { mutableStateOf(false) }
            var driverDestinationRequest by rememberSaveable { mutableStateOf<DriverDestination?>(null) }
            var logoutRequests by remember { mutableIntStateOf(0) }
            var activeDriverDestination by rememberSaveable { mutableStateOf(DriverDestination.Dashboard) }
            // The cinematic clip precedes the existing logo intro once per install/update.
            var showVideoOpening by rememberSaveable {
                mutableStateOf(savedInstanceState == null && LaunchVideoPreferences.shouldShow(this@MainActivity))
            }
            // The existing logo intro plays once per cold start, not again on rotation.
            var showIntro by rememberSaveable { mutableStateOf(savedInstanceState == null) }
            DisposableEffect(showVideoOpening) {
                val bars = WindowInsetsControllerCompat(window, window.decorView)
                if (showVideoOpening) {
                    bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    bars.hide(WindowInsetsCompat.Type.systemBars())
                } else {
                    bars.show(WindowInsetsCompat.Type.systemBars())
                }
                onDispose { bars.show(WindowInsetsCompat.Type.systemBars()) }
            }
            val permissionRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                notificationsGranted = it
                // Refused for good: Android no longer asks, so open Sabbaq's own notification page instead.
                if (!it && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
                    runCatching { startActivity(SettingsHighlight.notificationSettings(this@MainActivity)) }
                }
            }
            val restrictedSettingsLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult()
            ) {
                // Android does not expose a public API that reports whether the
                // Restricted Settings menu action was accepted. Open the target
                // screen after the user returns; the system then reflects the
                // real state and shows no extra block when it was accepted.
                runCatching { startActivity(AccessibilitySetup.accessibilitySettingsIntent(this)) }
                    .onFailure { permissionMessage = (if (LocaleManager.isArabic()) "تعذر فتح إعدادات إمكانية الوصول. حاول مجددًا من لوحة القيادة." else "Could not open the accessibility settings. Try again from the dashboard.") }
            }
            val endSession = {
                // Signing out ends automatic resume too; clearSession() also wipes the saved session.
                Settings.stopMonitoring("signed_out")
                app.sabbaq.celebrate.CelebrationCenter.signedOut()
                Settings.isActive = false
                Settings.a11yDisclosureAccepted = false
                // C-06: the paid period belongs to the account that signed out.
                Settings.subscriptionEndsAtMs = 1L
                stopService(Intent(this@MainActivity, KeeperService::class.java))
                // Signed out on the server too, and this phone's push token unlinked from the account (audit 03 H-05:
                // the refresh token stayed valid and the server kept waking the phone). Cleared here at once; the
                // server calls go after, so a sign-in made meanwhile is never touched.
                val pushToken = runCatching { app.sabbaq.notifications.PushSetup.forgetSent(this@MainActivity) }.getOrNull()
                lifecycleScope.launch(kotlinx.coroutines.NonCancellable) { SupabaseClient.revokeSession(pushToken) }
                Settings.knownSubscriber = false
                ZoneActivation.clear()
                // The accepted destinations the excluded-zone alert watches belong to the account that left (audit 28 M-09).
                runCatching { app.sabbaq.service.zones.ExcludeZoneAlerts.clear(this@MainActivity) }
                // The account's country zones and its background retries go with it (audit 03 M-06).
                runCatching { app.sabbaq.fleet.ZonePolicyRepository.forget() }
                runCatching { app.sabbaq.fleet.BackgroundRetry.cancelAll() }
                // No session, no control over other apps (audit A4-21): it hides now, not at the next refresh.
                runCatching { app.sabbaq.fleet.FloatingBubble.refresh() }
                NotificationCenter.clear()
                SupportRepository.clear()
                app.sabbaq.agents.AgentRepository.clear()
                StagedSupportAttachment.clear()
                loginFlow.reset()
                filterSavePending = false
                hasUnpersistedFilterChanges = false
                driverDestinationRequest = null
                activeDriverDestination = DriverDestination.Dashboard
                navigation.signedOut()
            }
            LaunchedEffect(navigation.sessionRestoreStatus) {
                if (navigation.sessionRestoreStatus == SessionRestoreStatus.RESTORING)
                    navigation.startSessionRestore(this@MainActivity)
            }
            val showHeader = navigation.route != AppState.WELCOME && !showVideoOpening && !showIntro
            // Only when the theme or the header changes (audit 04 7.3: every recomposition re-applied the window bars).
            androidx.compose.runtime.LaunchedEffect(dark, showHeader) {
                val style = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.argb(210, 31, 42, 55))
                // The brand header is navy in both themes, so its status bar icons are light.
                val statusStyle = if (showHeader) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) else style
                enableEdgeToEdge(statusBarStyle = statusStyle, navigationBarStyle = style)
            }
            SabbaqTheme(darkTheme = dark) {
                SabbaqShell(
                    showHeader = showHeader,
                    themeMode = mode,
                    onThemeChange = { mode = it; Settings.themeMode = it },
                    isSavingFilters = filterSavePending,
                    hasUnpersistedFilterChanges = hasUnpersistedFilterChanges,
                    onLogout = endSession,
                    allowLogout = navigation.sessionRestoreStatus != SessionRestoreStatus.RESTORING,
                    isAuthenticated = navigation.route == AppState.DRIVER_PANEL,
                    activeDriverDestination = activeDriverDestination,
                    onOpenDriverDestination = { driverDestinationRequest = it },
                    onOpenLogin = { if (navigation.route == AppState.WELCOME) navigation.welcomeFinished(false) },
                    logoutRequests = logoutRequests,
                    notificationRequests = notificationRequests.intValue,
                ) {
                    SabbaqDepthContent(target = navigation.route, order = { it.ordinal }, label = "app-route") { route ->
                    when (route) {
                        AppState.WELCOME -> OnboardingScreen(onContinue = {
                            if (!OnboardingPreferences.markComplete(this@MainActivity)) {
                                permissionMessage = (if (LocaleManager.isArabic()) "قد تظهر هذه المقدمة مرة أخرى عند فتح التطبيق. يمكنك المتابعة الآن." else "This intro may appear again when you open the app. You can continue now.")
                            }
                            navigation.welcomeFinished(SupabaseClient.hasSavedSession())
                        })
                        AppState.LOGIN -> LoginScreen(flow = loginFlow, onLoginSuccess = {
                            loginFlow.reset()
                            // Another account on this phone starts clean (its own conditions, numbers and history).
                            AccountData.adopt(this@MainActivity, SupabaseClient.accountId())
                            navigation.authenticated()
                        }, initialInfo = navigation.restoreNotice?.let { stringResource(it) })
                        AppState.DRIVER_PANEL -> {
                        SettingsScreen(
                            notificationPermissionGranted = notificationsGranted,
                            autoSetupGuide = navigation.sessionRestoreStatus == SessionRestoreStatus.NONE,
                            isRestoringSession = navigation.sessionRestoreStatus == SessionRestoreStatus.RESTORING,
                            sessionRestoreError = navigation.sessionRestoreStatus == SessionRestoreStatus.RETRYABLE_ERROR,
                            onRetrySessionRestore = navigation::retrySessionRestore,
                            onRequestNotificationPermission = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                                    permissionRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
                            },
                            onOpenA11y = { runCatching {
                                showA11yDisclosure = true
                                Unit
                            } },
                            onToggleKeeper = { start -> runCatching {
                                val intent = Intent(this@MainActivity, KeeperService::class.java)
                                if (start) {
                                    if (!Settings.a11yDisclosureAccepted) {
                                        showA11yDisclosure = true
                                        throw StartRefused(StartFailure.DISCLOSURE_NEEDED)
                                    }
                                    // Rule 1.6, as MonitoringStarter: the saved paid period starts monitoring offline.
                                    if (!KeeperStart.licensed(SupabaseClient.hasValidLicense(), Settings.subscriptionEndsAtMs,
                                            System.currentTimeMillis())) throw StartRefused(StartFailure.NO_LICENCE)
                                    Settings.monitoringWanted = true
                                    Settings.isActive = true
                                    startForegroundService(intent)
                                } else {
                                    Settings.stopMonitoring("driver_stop")
                                    Settings.isActive = false
                                    stopService(intent)
                                }
                                Unit
                            }.onFailure { if (start) { Settings.isActive = false; Settings.stopMonitoring("start_failed") } } },
                            onFilterSaveStateChanged = { saving, unpersisted ->
                                filterSavePending = saving
                                hasUnpersistedFilterChanges = unpersisted
                            },
                            navigationRequest = driverDestinationRequest,
                            onRequestLogout = { logoutRequests++ },
                            onDestinationChanged = { activeDriverDestination = it },
                            onNavigationRequestHandled = { driverDestinationRequest = null },
                            themeMode = mode,
                            onThemeChange = { mode = it; Settings.themeMode = it },
                            onAccountDeleted = {
                                val wiped = Settings.clearAccountData()
                                val statsWiped = OfferStatsStore.clear(this@MainActivity)
                                val historyWiped = OfferDecisionLogStore.clear(this@MainActivity)
                                app.sabbaq.stats.AccountScope.forget(this@MainActivity)
                                AccountData.forget(this@MainActivity)
                                TelemetryRepository.clearForAccountDeletion()
                                endSession()
                                permissionMessage = if (wiped && statsWiped && historyWiped) (if (LocaleManager.isArabic()) "حُذف حسابك وبياناته المرتبطة. شكرًا لاستخدامك سبّاق." else "Your account and its related data were deleted. Thank you for using Sabbaq.")
                                    else (if (LocaleManager.isArabic()) "حُذف حسابك من الخادم، لكن تعذّر مسح بعض الإعدادات المحلية. احذف بيانات التطبيق من إعدادات الجهاز لإكمال المسح." else "Your account was deleted from the server, but some local settings could not be cleared. Delete the app data from the device settings to complete the wipe.")
                            },
                        )
                        }
                    }
                    }
                }
                if (showA11yDisclosure) AccessibilityDisclosureDialog(
                    onAccept = {
                        showA11yDisclosure = false
                        Settings.a11yDisclosureAccepted = true
                        if (AccessibilitySetup.requiresRestrictedSettingsGuidance(this@MainActivity)) {
                            showRestrictedA11yGuidance = true
                        } else {
                            runCatching { startActivity(AccessibilitySetup.accessibilitySettingsIntent(this)) }
                                .onFailure { permissionMessage = (if (LocaleManager.isArabic()) "تعذر فتح إعدادات إمكانية الوصول. حاول مجددًا من لوحة القيادة." else "Could not open the accessibility settings. Try again from the dashboard.") }
                        }
                    },
                    onDismiss = {
                        showA11yDisclosure = false
                        // «Not now» on the way to the accessibility settings takes back no consent given before (audit 04
                        // 3.4: a running driver who only opened the settings lost the consent and the keeper, and the switch
                        // stayed on). Declining it for the first time stops monitoring everywhere, with its reason.
                        if (!Settings.a11yDisclosureAccepted) {
                            if (Settings.monitoringWanted) Settings.stopMonitoring("disclosure_declined")
                            Settings.isActive = false
                            stopService(Intent(this@MainActivity, KeeperService::class.java))
                        }
                    }
                )
                if (showRestrictedA11yGuidance) RestrictedAccessibilityDialog(
                    onOpenAppDetails = {
                        showRestrictedA11yGuidance = false
                        runCatching {
                            restrictedSettingsLauncher.launch(AccessibilitySetup.appDetailsIntent(this@MainActivity))
                        }.onFailure {
                            permissionMessage = (if (LocaleManager.isArabic()) "تعذر فتح معلومات التطبيق. افتح إعدادات الجهاز ثم التطبيقات ثم سبّاق." else "Could not open the app info. Open the device settings, then Apps, then Sabbaq.")
                        }
                    },
                    onDismiss = { showRestrictedA11yGuidance = false },
                    onOpenAccessibility = {
                        runCatching { startActivity(AccessibilitySetup.accessibilitySettingsIntent(this@MainActivity)) }
                            .onFailure { permissionMessage = (if (LocaleManager.isArabic()) "تعذر فتح إعدادات إمكانية الوصول." else "Could not open the accessibility settings.") }
                    },
                )
                permissionMessage?.let { message -> AlertDialog(
                    onDismissRequest = { permissionMessage = null },
                    title = { Text(stringResource(R.string.ma_notice)) }, text = { Text(message) },
                    confirmButton = { TextButton(onClick = { permissionMessage = null }) { Text(stringResource(R.string.ma_ok)) } }
                ) }
                // Do not compose the logo intro underneath the cinematic clip: its
                // 2.3s animation would finish while hidden instead of playing after it.
                if (shouldRenderLogoIntro(showIntro, showVideoOpening)) {
                    SabbaqLaunchIntro(onFinished = { showIntro = false })
                }
                // The celebration layer: each gain once, over everything, in its own ceremony.
                val celebration by app.sabbaq.celebrate.CelebrationCenter.current.collectAsState()
                celebration?.let {
                    CelebrationHost(it, onDone = app.sabbaq.celebrate.CelebrationCenter::dismiss, onSubscribe = {
                        app.sabbaq.celebrate.CelebrationCenter.dismiss()
                        driverDestinationRequest = DriverDestination.Account
                    })
                }
                // The announcements board (0068): asked once each time Sabbaq is opened, shown after the intro and any celebration.
                // What the server decides for every phone (community links, the WhatsApp button, the ready zones, the
                // engine policy, the update notice) is fetched when the app opens signed in, not only while monitoring
                // runs: a driver who had not started monitoring never saw «مجتمع سبّاق» (owner, 2026-11-10).
                LaunchedEffect(navigation.route) {
                    if (navigation.route == AppState.DRIVER_PANEL) {
                        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { app.sabbaq.fleet.FleetRepository.refreshIfStale() } }
                    }
                }
                // Taken once the session is really back: during the resume a failed one returned to sign-in and the once-
                // per-open check was spent for nothing (audit A5-30).
                LaunchedEffect(navigation.route, navigation.sessionRestoreStatus) {
                    if (navigation.route == AppState.DRIVER_PANEL && navigation.sessionRestoreStatus == SessionRestoreStatus.NONE &&
                        AnnouncementCheck.take()) {
                        app.sabbaq.notifications.Announcements.checkOnOpen(this@MainActivity)
                    }
                }
                val announcement by app.sabbaq.notifications.Announcements.current.collectAsState()
                val announcementScope = rememberCoroutineScope()
                announcement?.takeIf { !showIntro && !showVideoOpening && celebration == null && navigation.route == AppState.DRIVER_PANEL }?.let { item ->
                    AnnouncementDialog(item,
                        onButton = { url ->
                            announcementPage(url)?.let { driverDestinationRequest = it } ?: openAnnouncementLink(this@MainActivity, url)
                            announcementScope.launch { app.sabbaq.notifications.Announcements.dismiss(clicked = true) }
                        },
                        onClose = { announcementScope.launch { app.sabbaq.notifications.Announcements.dismiss(clicked = false) } })
                }
                if (showVideoOpening) {
                    SabbaqVideoOpening(onFinished = {
                        LaunchVideoPreferences.markSeen(this@MainActivity)
                        showVideoOpening = false
                    })
                }
            }
        }
    }
    private fun hasNotificationPermission(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}

internal fun shouldRenderLogoIntro(showIntro: Boolean, showVideoOpening: Boolean): Boolean =
    showIntro && !showVideoOpening

/**
 * What another app built on this shell shows in place of the driver's pages (audit 24 H-02: the shell knew the
 * administration by a flag and carried its words): its badge, title and drawer section, and its sign-out words. With
 * one, the driver's pages, community, deletion request and the inbox's driver actions are absent.
 */
class ShellPanel(val badge: String, val title: String, val section: String, val logoutText: String, val logoutButton: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SabbaqShell(
    showHeader: Boolean,
    themeMode: ThemeMode,
    onThemeChange: (ThemeMode) -> Unit,
    onLogout: () -> Unit,
    allowLogout: Boolean = true,
    isSavingFilters: Boolean = false,
    hasUnpersistedFilterChanges: Boolean = false,
    isAuthenticated: Boolean = false,
    panel: ShellPanel? = null,
    activeDriverDestination: DriverDestination? = null,
    onOpenDriverDestination: (DriverDestination) -> Unit = {},
    onOpenLogin: () -> Unit = {},
    logoutRequests: Int = 0,
    notificationRequests: Int = 0,
    /** An app's own inbox: the bell shows [inboxUnread] and opens it, and the drivers' sheet is not used. */
    inboxUnread: Int? = null,
    onOpenInbox: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    var confirmLogout by remember { mutableStateOf(false) }
    var showNotifications by remember { mutableStateOf(false) }
    val isDriver = isAuthenticated && panel == null
    val inbox by NotificationCenter.state.collectAsState()
    val support by SupportRepository.state.collectAsState()
    val context = LocalContext.current
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val requestLogout = { confirmLogout = true }
    // Pages ask for sign-out through this counter so every path shares the one confirmation.
    LaunchedEffect(logoutRequests) { if (logoutRequests > 0 && allowLogout) confirmLogout = true }
    val closeDrawer = { scope.launch { drawerState.close() } }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    // Server messages arrive while the app is open: sync on entering either panel and on every return to the
    // foreground. An administrator is told by the server too (guard, autoheal), so the inbox is theirs as well.
    DisposableEffect(isAuthenticated, isDriver, lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (isAuthenticated && event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) scope.launch {
                NotificationCenter.refresh()
                if (isDriver) SupportRepository.refreshUnread()
                // The marketing agency (0210): the install tied if it waits, and whether this account is an agent.
                if (isDriver) runCatching { app.sabbaq.agents.AgentRepository.refresh() }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(isAuthenticated) { if (!isAuthenticated) showNotifications = false }
    // A tapped phone notification opens the inbox, once the session is back if the tap started the app.
    var handledNotificationRequests by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(notificationRequests, isAuthenticated) {
        if (isAuthenticated && notificationRequests > handledNotificationRequests) {
            handledNotificationRequests = notificationRequests
            showNotifications = true
        }
    }

    // Lowest priority (registered first): on a root page one back press only warns; a second
    // within two seconds leaves the app. Pages and the drawer register later and win.
    var lastRootBackAt by remember { mutableLongStateOf(0L) }
    BackHandler(enabled = showHeader) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastRootBackAt < 2_000) {
            (context as? android.app.Activity)?.finish()
        } else {
            lastRootBackAt = now
            android.widget.Toast.makeText(context, (if (LocaleManager.isArabic()) "اضغط رجوع مرة أخرى للخروج من سبّاق" else "Press back again to exit Sabbaq"), android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    // The drawer is an explicit navigation surface. Keep it closed whenever the
    // shell enters or leaves a header-bearing screen; it must never appear as a
    // side effect of the first render or another button navigation.
    LaunchedEffect(showHeader) {
        drawerState.close()
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        // Swipe only where the hamburger exists; on the welcome tour the drawer stays shut.
        gesturesEnabled = showHeader || drawerState.isOpen,
        // The sheet is always composed: when it appeared only with the header its width jumped
        // from 0 to full on the first page after the tour, so the drawer's "closed" anchor was
        // wrong for a frame and the menu flashed open and shut on taps like «ابدأ التجربة».
        drawerContent = {
            SabbaqDrawerSheet(
                isAuthenticated = isAuthenticated,
                panel = panel,
                activeDestination = activeDriverDestination,
                onOpenDriverDestination = { destination ->
                    closeDrawer()
                    onOpenDriverDestination(destination)
                },
                onOpenLogin = {
                    closeDrawer()
                    onOpenLogin()
                },
                onOpenPrivacy = {
                    closeDrawer()
                    PublicLinks.open(context, PublicLinks.PRIVACY_POLICY)
                },
                onOpenSocial = { link ->
                    closeDrawer()
                    app.sabbaq.fleet.SocialLinks.open(context, link)
                },
                onOpenDeletion = {
                    closeDrawer()
                    PublicLinks.open(context, PublicLinks.ACCOUNT_DELETION)
                },
                onRequestLogout = {
                    closeDrawer()
                    requestLogout()
                },
                logoutEnabled = allowLogout,
                themeMode = themeMode,
                onThemeChange = onThemeChange,
                onClose = { closeDrawer() },
            )
        },
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                if (showHeader) SabbaqTopBar(
                    onOpenDrawer = { scope.launch { drawerState.open() } },
                    showDriverActions = isDriver,
                    showBell = isAuthenticated,
                    unreadSupport = support.unread,
                    onOpenSupport = { onOpenDriverDestination(DriverDestination.Support) },
                    unreadNotifications = inboxUnread ?: if (NotificationCenter.belongsToCurrentAccount(inbox)) NotificationInbox.unread(inbox) else 0,
                    onOpenNotifications = { onOpenInbox?.invoke() ?: run { showNotifications = true } },
                )
            }
        ) { insets ->
            Box(Modifier.fillMaxSize()) {
                SabbaqAmbientBackground(Modifier.matchParentSize())
                Column(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)) {
                    val online = rememberIsOnline()
                    OfflineBanner(online = online)
                    WeakNetworkLine(online)
                    Box(Modifier.weight(1f).fillMaxWidth()) { content() }
                    // After the pages, so an open drawer closes before any page goes back.
                    BackHandler(enabled = drawerState.isOpen) { closeDrawer() }
                }
            }
        }
    }
    if (confirmLogout) AlertDialog(
        onDismissRequest = { confirmLogout = false },
        title = { Text(stringResource(R.string.ma_logout_q)) },
        text = { Text(when {
            isSavingFilters -> stringResource(R.string.ma_logout_saving)
            hasUnpersistedFilterChanges -> stringResource(R.string.ma_logout_unpersisted)
            else -> panel?.logoutText ?: stringResource(R.string.ma_logout_default)
        }) },
        confirmButton = { TextButton(
            enabled = !isSavingFilters,
            onClick = { confirmLogout = false; onLogout() },
        ) {
            Text(when {
                isSavingFilters -> stringResource(R.string.ma_logout_saving_btn)
                hasUnpersistedFilterChanges -> stringResource(R.string.ma_logout_leave_unsaved)
                else -> panel?.logoutButton ?: stringResource(R.string.ma_logout_stop_leave)
            })
        } },
        dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text(stringResource(R.string.ma_stay)) } }
    )
    if (showNotifications) NotificationsSheet(
        onDismiss = { showNotifications = false },
        onAction = { action ->
            showNotifications = false
            // The driver pages and the in-app update are the drivers' app's: another app's inbox only closes.
            if (panel != null) return@NotificationsSheet
            when (action) {
                NotificationAction.OPEN_ACCOUNT -> onOpenDriverDestination(DriverDestination.Account)
                NotificationAction.OPEN_SETUP -> onOpenDriverDestination(DriverDestination.Setup)
                NotificationAction.OPEN_FILTERS -> onOpenDriverDestination(DriverDestination.Filters)
                NotificationAction.OPEN_SUPPORT -> onOpenDriverDestination(DriverDestination.Support)
                NotificationAction.OPEN_HISTORY -> onOpenDriverDestination(DriverDestination.History)
                NotificationAction.OPEN_ZONES -> onOpenDriverDestination(DriverDestination.Zones)
                NotificationAction.OPEN_LIVE_TEST -> runCatching { context.startActivity(android.content.Intent(context, LiveAcceptTestActivity::class.java)) }
                // The update itself (download, check, install), as the update notification's «تحديث الآن»; with none
                // announced the driver is told the app is up to date instead of landing on the work page.
                NotificationAction.UPDATE_APP -> {
                    val release = app.sabbaq.fleet.FleetRepository.release.value
                    if (release.state(app.sabbaq.BuildConfig.VERSION_CODE.toLong()) == app.sabbaq.core.UpdateState.NONE) {
                        android.widget.Toast.makeText(context, context.getString(R.string.np_up_to_date), android.widget.Toast.LENGTH_LONG).show()
                    } else app.sabbaq.fleet.ApkUpdater.start(context, release)
                }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SabbaqTopBar(
    onOpenDrawer: () -> Unit,
    showDriverActions: Boolean,
    showBell: Boolean,
    unreadSupport: Int,
    onOpenSupport: () -> Unit,
    unreadNotifications: Int,
    onOpenNotifications: () -> Unit,
) {
    val brand = LocalSabbaqBrand.current
    // The design lab's navy bar in both themes: rounded lower corners and a soft shadow (owner, 2026-11-10).
    Surface(color = brand.heroStart, contentColor = brand.onHero, shape = SabbaqTopBarShape, shadowElevation = 10.dp) {
        TopAppBar(
            navigationIcon = {
                SabbaqMenuButton(Icons.Outlined.Menu, stringResource(R.string.ma_open_drawer_cd), onOpenDrawer)
            },
            title = { SabbaqBrand(compact = true, onHero = true) },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = Color.Transparent,
                navigationIconContentColor = brand.onHero,
                titleContentColor = brand.onHero,
                actionIconContentColor = brand.onHero,
            ),
            actions = {
                if (showDriverActions) SupportButton(unread = unreadSupport, onClick = onOpenSupport)
                if (showBell) NotificationBell(unread = unreadNotifications, onClick = onOpenNotifications)
            },
        )
    }
}

private data class SabbaqDrawerItem(
    val destination: DriverDestination,
    val labelRes: Int,
    val icon: ImageVector,
)

/** Drawer sections in the order a driver uses them: work, tools, account. */
private val sabbaqDrawerSections = listOf(
    R.string.ma_sec_work to listOf(
        SabbaqDrawerItem(DriverDestination.Dashboard, R.string.nav_dashboard, Icons.Outlined.Home),
        SabbaqDrawerItem(DriverDestination.Filters, R.string.nav_filters, Icons.Outlined.FilterAlt),
        SabbaqDrawerItem(DriverDestination.History, R.string.nav_history, Icons.Outlined.History),
        SabbaqDrawerItem(DriverDestination.RoadAlerts, R.string.ra_nav, Icons.Outlined.Campaign),
    ),
    R.string.ma_sec_tools to listOf(
        SabbaqDrawerItem(DriverDestination.Simulator, R.string.nav_simulator, Icons.Outlined.Visibility),
        SabbaqDrawerItem(DriverDestination.Setup, R.string.ss_setup_guide, Icons.Outlined.Checklist),
        SabbaqDrawerItem(DriverDestination.Power, R.string.settings_power, Icons.Outlined.Bolt),
        SabbaqDrawerItem(DriverDestination.Settings, R.string.nav_settings, Icons.Outlined.SettingsIcon),
    ),
    R.string.ma_sec_account to listOf(
        SabbaqDrawerItem(DriverDestination.Account, R.string.nav_account, Icons.Outlined.AccountCircle),
        SabbaqDrawerItem(DriverDestination.Referrals, R.string.ref_nav, Icons.Outlined.CardGiftcard),
        SabbaqDrawerItem(DriverDestination.Support, R.string.sub_contact_support, Icons.Outlined.SupportAgent),
    ),
)

@Composable
private fun SabbaqDrawerSheet(
    isAuthenticated: Boolean,
    panel: ShellPanel?,
    activeDestination: DriverDestination?,
    onOpenDriverDestination: (DriverDestination) -> Unit,
    onOpenLogin: () -> Unit,
    onOpenPrivacy: () -> Unit,
    onOpenSocial: (app.sabbaq.fleet.SocialLink) -> Unit,
    onOpenDeletion: () -> Unit,
    onRequestLogout: () -> Unit,
    logoutEnabled: Boolean,
    themeMode: ThemeMode,
    onThemeChange: (ThemeMode) -> Unit,
    onClose: () -> Unit,
) {
    val brand = LocalSabbaqBrand.current
    // The licence answer as it arrives (Gemini 279 #73): the drawer polled every 15 s while signed in, and showed the
    // old plan up to 15 s after an extension or a renewal. Signed out there is nothing to show.
    val live by SupabaseClient.subscriptionUpdates.collectAsState()
    val snapshot = if (isAuthenticated) live else null
    ModalDrawerSheet(
        modifier = Modifier.widthIn(max = 320.dp),
        drawerContainerColor = MaterialTheme.colorScheme.surface,
        drawerTonalElevation = 0.dp,
        drawerShape = RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp),
    ) {
        // Header: brand on the hero gradient, close, and who is signed in at a glance.
        Box(
            Modifier
                .fillMaxWidth()
                .background(Brush.linearGradient(listOf(brand.heroStart, brand.heroEnd)))
                .padding(start = 20.dp, end = 12.dp, top = 22.dp, bottom = 20.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SabbaqBrand(onHero = true)
                    IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.ma_close_menu_cd), tint = brand.onHero)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        panel != null -> DrawerPill(panel.badge, brand.onHero.copy(alpha = 0.18f), brand.onHero)
                        snapshot?.state == LicenseState.ACTIVE -> DrawerPill("PRO", brand.signature, brand.onSignature)
                        snapshot?.state == LicenseState.TRIAL -> DrawerPill(stringResource(R.string.ma_pill_trial), brand.onHero.copy(alpha = 0.18f), brand.onHero)
                    }
                    Text(
                        when {
                            !isAuthenticated -> stringResource(R.string.ma_drawer_explore)
                            panel != null -> panel.title
                            snapshot?.state == LicenseState.ACTIVE -> stringResource(R.string.ma_drawer_pro)
                            snapshot?.state == LicenseState.TRIAL -> stringResource(R.string.ma_drawer_trial)
                            else -> stringResource(R.string.ma_drawer_signed_in)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = brand.onHeroMuted,
                    )
                }
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (isAuthenticated && panel == null) {
                sabbaqDrawerSections.forEach { (title, items) ->
                    DrawerSectionTitle(stringResource(title))
                    items.forEach { item ->
                        DrawerEntry(
                            label = stringResource(item.labelRes),
                            icon = item.icon,
                            selected = item.destination == activeDestination,
                            onClick = { onOpenDriverDestination(item.destination) },
                        )
                    }
                }
                // «بوابة الوكيل»: shown only to an account the server says is an agent (0210), hidden from every other driver.
                // Every driver's (0212): an agent's portal, or the page to learn about the agency and apply.
                val agency by app.sabbaq.agents.AgentRepository.summary.collectAsState()
                run {
                    DrawerEntry(
                        label = stringResource(if (agency != null) R.string.ag_nav else R.string.ag_join_nav),
                        icon = Icons.Outlined.CardGiftcard,
                        selected = activeDestination == DriverDestination.Agent,
                        onClick = { onOpenDriverDestination(DriverDestination.Agent) },
                    )
                }
            }
            if (panel != null) {
                DrawerSectionTitle(panel.section)
                // The page already open: a tap closes the drawer onto it (audit 18 D5: it did nothing).
                DrawerEntry(panel.title, Icons.Outlined.Tune, selected = true, onClick = onClose)
            }
            if (!isAuthenticated) {
                DrawerEntry(stringResource(R.string.ma_sign_in), Icons.Outlined.AccountCircle, selected = false, onClick = onOpenLogin)
            }
            // «مجتمع سبّاق» (owner, 2026-11-04): the accounts the administration switched on, each opening in its
            // own app; the section is absent while none is on.
            val socialLinks by app.sabbaq.fleet.SocialLinks.links.collectAsState()
            // A driver's community: not another app's drawer (audit 18 §7.1).
            if (socialLinks.isNotEmpty() && panel == null) {
                DrawerSectionTitle(stringResource(R.string.settings_community))
                socialLinks.forEach { link ->
                    DrawerEntry(
                        label = app.sabbaq.fleet.SocialLinks.label(link.kind),
                        icon = SocialStyle.icon(link.kind),
                        selected = false,
                        accent = SocialStyle.color(link.kind),
                        external = true,
                        testTag = "drawer-social-${link.kind}",
                        onClick = { onOpenSocial(link) },
                    )
                }
            }
            DrawerSectionTitle(stringResource(R.string.language_title))
            LanguageSwitch(Modifier.fillMaxWidth().padding(horizontal = 10.dp).testTag("drawer-language"), fill = true)
            DrawerSectionTitle(stringResource(R.string.ma_sec_appearance))
            DrawerThemeChooser(themeMode, onThemeChange)
            DrawerSectionTitle(stringResource(R.string.ma_sec_privacy))
            DrawerEntry(stringResource(R.string.sub_privacy_policy), Icons.Outlined.PrivacyTip, selected = false, onClick = onOpenPrivacy)
            // The drivers' account deletion page: not another app's (audit 24 N-01).
            if (panel == null) DrawerEntry(stringResource(R.string.ma_request_deletion), Icons.Outlined.DeleteOutline, selected = false, onClick = onOpenDeletion)
        }
        // Footer: sign-out set apart, then the version.
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (isAuthenticated) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                DrawerEntry(stringResource(R.string.sub_sign_out), Icons.AutoMirrored.Outlined.Logout, selected = false, destructive = true,
                    enabled = logoutEnabled, onClick = onRequestLogout)
            }
            Text(
                stringResource(R.string.ma_version, BuildConfig.VERSION_NAME),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
        }
    }
}

/** System / light / dark, one tap each; the choice is applied and saved immediately. */
@Composable
private fun DrawerThemeChooser(themeMode: ThemeMode, onThemeChange: (ThemeMode) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        listOf(
            Triple(ThemeMode.SYSTEM, stringResource(R.string.ma_theme_auto), Icons.Outlined.SettingsBrightness),
            Triple(ThemeMode.LIGHT, stringResource(R.string.ma_theme_light), Icons.Outlined.LightMode),
            Triple(ThemeMode.DARK, stringResource(R.string.ma_theme_dark), Icons.Outlined.DarkMode),
        ).forEach { (mode, label, icon) ->
            val themeCd = stringResource(R.string.ma_theme_cd, label)
            SabbaqChip(
                selected = themeMode == mode,
                onClick = { onThemeChange(mode) },
                label = { Text(label) },
                leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.weight(1f).semantics { contentDescription = themeCd },
            )
        }
    }
}

@Composable
private fun DrawerSectionTitle(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 4.dp),
    )
}

@Composable
private fun DrawerPill(text: String, container: Color, content: Color) {
    Surface(shape = RoundedCornerShape(50), color = container, contentColor = content) {
        Text(text, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp))
    }
}

/**
 * One drawer row: a tinted icon badge and the label. The current page gets a filled pill and an
 * accent bar at its leading edge; sign-out uses the error colours so it is never tapped by habit.
 */
@Composable
private fun DrawerEntry(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    destructive: Boolean = false,
    enabled: Boolean = true,
    /** A platform's own colour for its icon badge (community rows). */
    accent: Color? = null,
    /** Opens outside Sabbaq; a trailing mark says so. */
    external: Boolean = false,
    testTag: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    val tint = when {
        destructive -> colors.error
        selected -> colors.primary
        accent != null -> accent
        else -> colors.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) colors.primaryContainer.copy(alpha = 0.7f) else Color.Transparent)
            .selectable(selected = selected, enabled = enabled, role = if (external) Role.Button else Role.Tab, onClick = onClick)
            .alpha(if (enabled) 1f else 0.45f)
            .padding(horizontal = 10.dp)
            .let { if (testTag != null) it.testTag(testTag) else it },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            Modifier
                .size(width = 4.dp, height = 22.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(if (selected) colors.primary else Color.Transparent),
        )
        Box(
            Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(tint.copy(alpha = if (selected || destructive) 0.16f else 0.08f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        }
        Text(
            label,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (destructive) colors.error else if (selected) colors.onPrimaryContainer else colors.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (external) {
            Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
    }
}
