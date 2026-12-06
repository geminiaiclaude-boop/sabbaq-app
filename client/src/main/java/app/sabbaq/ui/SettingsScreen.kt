package app.sabbaq.ui

import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import app.sabbaq.ui.theme.LocalSabbaqBrand
import app.sabbaq.ui.theme.SabbaqDepthContent
import app.sabbaq.ui.theme.flipWhenSelected
import androidx.compose.runtime.key
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Settings as SettingsIcon
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.sabbaq.R
import app.sabbaq.core.engine.Decision
import app.sabbaq.core.engine.EngineConfig
import androidx.compose.ui.res.stringResource
import app.sabbaq.Settings
import app.sabbaq.ThemeMode
import app.sabbaq.network.LicenseState
import app.sabbaq.network.SubscriptionSnapshot
import app.sabbaq.network.SupabaseClient
import app.sabbaq.service.SabbaqA11yService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import androidx.compose.runtime.toMutableStateList
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.listSaver

/** وجهات لوحة السائق؛ يمكن استدعاء الشاشة مباشرة إلى أي منها في معاينات/اختبارات الواجهة. */
enum class DriverDestination { Dashboard, Filters, Simulator, Account, History, Setup, Settings, Support, Referrals, Zones, ZonesAvoid, ZonesReady, Agent, RoadAlerts, Power }

internal data class DriverStatus(val message: String, val isError: Boolean = false, val success: Boolean = false) {
    val tone: SabbaqTone get() = when {
        isError -> SabbaqTone.Error
        success -> SabbaqTone.Success
        else -> SabbaqTone.Info
    }
}
internal data class PreviewResult(val decision: Decision?, val error: String? = null)
private data class DriverNavItem(
    val destination: DriverDestination,
    val labelRes: Int,
    val icon: ImageVector,
)

private val driverDestinations = listOf(
    DriverNavItem(DriverDestination.Dashboard, R.string.nav_dashboard, Icons.Outlined.Tune),
    DriverNavItem(DriverDestination.Filters, R.string.nav_filters, Icons.Outlined.FilterAlt),
    DriverNavItem(DriverDestination.Settings, R.string.nav_settings, Icons.Outlined.SettingsIcon),
    DriverNavItem(DriverDestination.Account, R.string.nav_account, Icons.Outlined.AccountCircle),
    DriverNavItem(DriverDestination.Simulator, R.string.nav_simulator, Icons.Outlined.Visibility),
    DriverNavItem(DriverDestination.History, R.string.nav_history, Icons.Outlined.Info),
)

// Four tabs on phones; «تجربة الطلب» and «النشاط والتشخيص» stay one tap away in the drawer and
// in «الإعدادات ← المزيد».
private val bottomDriverDestinations = driverDestinations.filter {
    it.destination in setOf(DriverDestination.Dashboard, DriverDestination.Filters, DriverDestination.Settings, DriverDestination.Account)
}

/**
 * لوحة السائق الإنتاجية. الحواف الآمنة وapp bar والخروج يملكها SabbaqShell في MainActivity؛
 * لذلك لا تضيف هذه الشاشة systemBarsPadding أو أي حالة مصادقة دائمة.
 */
@Composable
fun SettingsScreen(
    notificationPermissionGranted: Boolean,
    onRequestNotificationPermission: () -> Unit,
    onOpenA11y: () -> Result<Unit>,
    onToggleKeeper: (Boolean) -> Result<Unit>,
    initialDestination: DriverDestination = DriverDestination.Dashboard,
    onFilterSaveStateChanged: (isSaving: Boolean, hasUnpersistedChanges: Boolean) -> Unit = { _, _ -> },
    onAccountDeleted: () -> Unit = {},
    onRequestLogout: () -> Unit = {},
    /** Opens the setup guide first for a driver who has not finished or dismissed it. */
    autoSetupGuide: Boolean = true,
    isRestoringSession: Boolean = false,
    sessionRestoreError: Boolean = false,
    onRetrySessionRestore: () -> Unit = {},
    navigationRequest: DriverDestination? = null,
    onDestinationChanged: (DriverDestination) -> Unit = {},
    onNavigationRequestHandled: () -> Unit = {},
    themeMode: ThemeMode = Settings.themeMode,
    onThemeChange: (ThemeMode) -> Unit = { Settings.themeMode = it },
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var destination by rememberSaveable {
        // First open after sign-in always starts with the guide; afterwards it is one tap away
        // from the dashboard.
        val needsSetup = autoSetupGuide && initialDestination == DriverDestination.Dashboard &&
            !SetupGuidePreferences.isDone(context)
        mutableStateOf(if (needsSetup) DriverDestination.Setup else initialDestination)
    }
    // Pages visited before the current one, so the system back button retraces them.
    val backStack = rememberSaveable(saver = listSaver<MutableList<DriverDestination>, String>(
        save = { stack -> stack.map { it.name } },
        restore = { names -> names.mapNotNull { name -> DriverDestination.entries.firstOrNull { it.name == name } }.toMutableStateList() },
    )) { mutableStateListOf() }
    var savedFilters by remember { mutableStateOf(Settings.engineConfig) }
    val draftSaver = remember {
        Saver<FilterDraft, String>(
            save = { Json.encodeToString(it) },
            restore = { runCatching { Json.decodeFromString<FilterDraft>(it) }.getOrNull() }
        )
    }
    var draft by rememberSaveable(stateSaver = draftSaver) { mutableStateOf(FilterDraft.from(savedFilters)) }
    val draftValidation = remember(draft, savedFilters) {
        draft.validate(savedFilters.copy(turboPoints = Settings.engineConfig.turboPoints, avoidBandsJson = Settings.engineConfig.avoidBandsJson,
            shiftsJson = Settings.engineConfig.shiftsJson))
    }
    val filtersDirty = remember(draft, savedFilters) { draft.isDirtyComparedTo(savedFilters) }
    var filtersMessage by remember { mutableStateOf<DriverStatus?>(null) }
    var runtimeMessage by remember { mutableStateOf<DriverStatus?>(null) }
    var accountMessage by remember { mutableStateOf<DriverStatus?>(null) }
    var isSavingFilters by remember { mutableStateOf(false) }
    var isActive by remember { mutableStateOf(Settings.isActive) }
    var accessibilityEnabled by remember(context) { mutableStateOf(context.isSabbaqAccessibilityEnabled()) }
    var notificationsEnabled by remember(context) { mutableStateOf(context.hasNotificationPermission()) }
    var batteryUnrestricted by remember(context) { mutableStateOf(PowerSetup.isBatteryUnrestricted(context)) }
    var deviceSetupTick by remember { mutableStateOf(0) }
    var hibernationOff by remember(context) { mutableStateOf(!app.sabbaq.fleet.KeepAlive.hibernationOn(context)) }
    // Jeeny's offer is accepted from its notification with the screen off or locked (SabbaqNotificationService).
    var notifAccessOn by remember(context) { mutableStateOf(app.sabbaq.service.NotificationAccess.isGranted(context)) }
    var autostartDone by remember { mutableStateOf(!PowerSetup.needsAutostart() || Settings.autostartConfirmed || DeviceSetupUi.autostartDone()) }
    var licenseInMemory by remember { mutableStateOf(SupabaseClient.hasValidLicense()) }
    var subscriptionSnapshot by remember { mutableStateOf(SupabaseClient.subscriptionSnapshot()) }
    var checkingActivation by remember { mutableStateOf(false) }
    var showActivationConsent by remember { mutableStateOf(false) }
    var showMissingPermissions by remember { mutableStateOf(false) }
    // The battery gate before «ابدأ» (audit 32-08): asked once per screen life, «المتابعة مؤقتًا» never asks again here,
    // and a driver who lifted the limit is started on return without a second tap.
    var batteryGate by remember { mutableStateOf(false) }
    var batteryGatePassed by rememberSaveable { mutableStateOf(false) }
    var startAfterBattery by rememberSaveable { mutableStateOf(false) }
    var resumeAfterBattery by remember { mutableStateOf(0) }
    var showResetFilters by remember { mutableStateOf(false) }
    var returnToSetupAfterAction by rememberSaveable { mutableStateOf(false) }
    val filterSaveMutex = remember { Mutex() }
    // Older versions could save the include switch on, hidden, in exclude mode; this page's draft never writes it, so
    // the saved conditions are cleared once, or the page would read as unsaved and «ابدأ» would wait on it for ever.
    // A new driver with one supported ride app on the phone starts on it (audit 33-17): once, only while the target is
    // still the first-install default and monitoring was never started, so a choice the driver made is never changed.
    LaunchedEffect(Unit) {
        if (Settings.targetAppAutoChecked) return@LaunchedEffect
        Settings.targetAppAutoChecked = true
        if (Settings.lastMonitoringStartedAtMs != 0L || savedFilters.targetApp != app.sabbaq.core.engine.EngineConfig().targetApp) return@LaunchedEffect
        val readable = runCatching { SupportedPlatforms.presence(context) }.getOrDefault(emptyMap())
            .filterValues { it == SupportedPlatforms.Presence.READABLE }.keys
        val only = readable.singleOrNull() ?: return@LaunchedEffect
        val target = runCatching { app.sabbaq.core.engine.TargetApp.valueOf(only.uppercase()) }.getOrNull() ?: return@LaunchedEffect
        if (target != savedFilters.targetApp) filterSaveMutex.withLock {
            val next = savedFilters.copy(targetApp = target)
            if (Settings.saveEngineConfig(next)) savedFilters = next
        }
    }
    LaunchedEffect(Unit) {
        val fixed = FilterDraft.withoutHiddenInclude(savedFilters)
        if (fixed != savedFilters) filterSaveMutex.withLock {
            if (Settings.saveEngineConfig(fixed)) savedFilters = fixed
        }
    }
    var filterRevision by remember { mutableStateOf(0L) }

    LaunchedEffect(navigationRequest) {
        navigationRequest?.let {
            // Drawer, bell and support entries record history like in-page navigation.
            if (it != destination) {
                if (it == DriverDestination.Dashboard) backStack.clear()
                else { backStack.remove(it); backStack.add(destination) }
            }
            destination = it
            onDestinationChanged(it)
            onNavigationRequestHandled()
        }
    }
    LaunchedEffect(destination) {
        onDestinationChanged(destination)
    }

    val latestToggleKeeper by rememberUpdatedState(onToggleKeeper)
    val haptics = LocalHapticFeedback.current
    val latestFilterSaveStateChanged by rememberUpdatedState(onFilterSaveStateChanged)
    LaunchedEffect(filtersDirty, isSavingFilters) {
        latestFilterSaveStateChanged(isSavingFilters, filtersDirty && !isSavingFilters)
    }

    fun stopKeeper(message: String? = null) {
        val stopResult = latestToggleKeeper(false)
        // الإيقاف المحلي دائم حتى إن لم تؤكد الخدمة ذلك؛ لا نترك واجهة توحي بتشغيل غير مؤكد.
        Settings.isActive = false
        isActive = false
        runtimeMessage = when {
            stopResult.isFailure -> DriverStatus(
                context.getString(R.string.ss_stop_unconfirmed),
                isError = true,
            )
            message != null -> DriverStatus(message)
            else -> DriverStatus(context.getString(R.string.ss_stop_default))
        }
    }

    fun refreshRuntimePrerequisites() {
        val a11y = context.isSabbaqAccessibilityEnabled()
        val notifications = context.hasNotificationPermission()
        val licensed = SupabaseClient.hasValidLicense() // لقطة ذاكرية فقط؛ لا شبكة في النبض الدوري.
        accessibilityEnabled = a11y
        notificationsEnabled = notifications
        batteryUnrestricted = PowerSetup.isBatteryUnrestricted(context)
        hibernationOff = !app.sabbaq.fleet.KeepAlive.hibernationOn(context)
        notifAccessOn = app.sabbaq.service.NotificationAccess.isGranted(context)
        deviceSetupTick++
        autostartDone = !PowerSetup.needsAutostart() || Settings.autostartConfirmed || DeviceSetupUi.autostartDone()
        licenseInMemory = licensed
        subscriptionSnapshot = SupabaseClient.subscriptionSnapshot()
        val persistedActive = Settings.isActive
        if (persistedActive != isActive) isActive = persistedActive
        // KeeperService owns the license and accessibility lifecycle: it pauses while the lease
        // cannot be renewed and resumes when accessibility comes back. Stopping here (which
        // clears monitoringWanted) turned every coverage gap or accessibility blip seen while
        // the dashboard was open into a permanent stop. The notification permission is not
        // required either (owner, 2026-11-12): this check stopped a driver who had refused it
        // two seconds after every start, logged as the driver's own stop.
        if (persistedActive && !a11y) {
            runtimeMessage = DriverStatus(context.getString(R.string.ss_a11y_off_running), isError = true)
        } else if (persistedActive && !licensed) {
            runtimeMessage = DriverStatus(context.getString(R.string.ss_license_checking_running), isError = true)
        }
    }

    /** لا طلبات شبكة كل خمس ثوانٍ: نرصد فقط شروط النظام والذاكرة أثناء RESUMED. */
    LaunchedEffect(lifecycleOwner, context, notificationPermissionGranted, isActive) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                refreshRuntimePrerequisites()
                delay(2_000)
            }
        }
    }
    DisposableEffect(lifecycleOwner, context, notificationPermissionGranted) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshRuntimePrerequisites()
                // Back from the battery setting: started if the limit is lifted, said if not (the next tap starts anyway).
                if (startAfterBattery) {
                    startAfterBattery = false
                    batteryGatePassed = true
                    resumeAfterBattery++
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(isRestoringSession, sessionRestoreError) {
        refreshRuntimePrerequisites()
    }

    /**
     * [stopIfActive] is false for the quick controls on «حالة العمل»: they are bounded steppers
     * and switches whose value is validated before the debounced save, and the service reads
     * the saved filters on the next offer, so a mid-shift adjustment applies without a restart.
     */
    fun updateDraft(next: FilterDraft, @Suppress("UNUSED_PARAMETER") stopIfActive: Boolean = false) {
        if (next === draft) return
        draft = next
        filtersMessage = null
        val revision = filterRevision + 1
        filterRevision = revision
        // The turbo points are saved by the calibration overlay, not by this draft (audit 31-03): the newest ones are kept.
        val newest = Settings.engineConfig.turboPoints
        val validation = next.validate(savedFilters.copy(turboPoints = newest, avoidBandsJson = Settings.engineConfig.avoidBandsJson,
            shiftsJson = Settings.engineConfig.shiftsJson))
        val filters = validation.config
        if (filters == null) {
            isSavingFilters = false
            filtersMessage = DriverStatus(context.getString(R.string.ss_review_marked_values), isError = true)
            return
        }
        isSavingFilters = true
        filtersMessage = DriverStatus(context.getString(R.string.ss_saving_auto))
        scope.launch {
            delay(180)
            filterSaveMutex.withLock {
                if (revision != filterRevision) return@withLock
                try {
                    val saved = Settings.saveEngineConfig(filters)
                    if (revision != filterRevision) {
                        // A later invalid edit has no save job of its own. Restore the last
                        // durable filters so an older in-flight commit cannot replace them.
                        if (saved && draft.validate(savedFilters).config == null && !Settings.saveEngineConfig(savedFilters)) {
                            filtersMessage = DriverStatus(context.getString(R.string.ss_restore_failed_after_invalid), isError = true)
                        }
                        return@withLock
                    }
                    if (saved) {
                        savedFilters = filters
                        // The typed text stays as typed: writing the saved (trimmed) values back erased
                        // the space a driver had just typed between two destination words (owner,
                        // 2026-10-31). The saved conditions are this draft's own validated values.
                        filtersMessage = DriverStatus(context.getString(R.string.ss_saved_auto), success = true)
                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        if (returnToSetupAfterAction && destination == DriverDestination.Filters) {
                            returnToSetupAfterAction = false
                            destination = DriverDestination.Setup
                        }
                    } else {
                        filtersMessage = DriverStatus(context.getString(R.string.ss_save_failed_retry), isError = true)
                        haptics.performHapticFeedback(HapticFeedbackType.Reject)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (revision == filterRevision) {
                        filtersMessage = DriverStatus(context.getString(R.string.ss_save_failed_retry), isError = true)
                    }
                } finally {
                    if (revision == filterRevision) isSavingFilters = false
                }
            }
        }
    }

    // A legacy «pending» zone finishes its warm-up outside the zone page (ZoneActivation); it is applied here, to the
    // conditions as they are now, so an edit made meanwhile is kept, and the result is said on the zone page.
    LaunchedEffect(Unit) {
        ZoneActivation.finished.collect { done ->
            done.forEach { finished ->
                ZoneActivation.taken(finished)
                val applied = ZoneActivation.applyTo(draft, finished, app.sabbaq.fleet.ZonePolicyRepository.policy.value.maxActiveZones)
                    ?: return@forEach
                updateDraft(applied.first)
                ZoneActivation.notice.value = when {
                    !applied.second -> context.getString(R.string.zp_limit, app.sabbaq.fleet.ZonePolicyRepository.policy.value.maxActiveZones) to true
                    // The zone may have been removed meanwhile: nothing to warm then, never a throw (audit A5-19).
                    !finished.ok -> { applied.first.zones(finished.exclude).firstOrNull { it.points == finished.points }
                        ?.let { app.sabbaq.service.zones.ZoneWarmer.warmUntilDone(it.corners()) }; null }
                    finished.names > 0 -> context.getString(R.string.zp_warm_done, finished.name, finished.names) to false
                    else -> context.getString(R.string.zp_warm_empty, finished.name) to true
                }
            }
        }
    }
    fun retrySaveDraft() {
        updateDraft(draft.copy())
    }

    fun navigateTo(next: DriverDestination) {
        if (next == destination) return
        // «حالة العمل» is home: reaching it resets the history, so back from home leaves the app.
        if (next == DriverDestination.Dashboard) backStack.clear()
        else {
            backStack.remove(next)
            backStack.add(destination)
            while (backStack.size > MAX_BACK_STACK) backStack.removeAt(0)
        }
        destination = next
    }

    // A page a support message linked (audit 31-14).
    val linked by InAppLinks.page.collectAsState()
    LaunchedEffect(linked) {
        when (linked ?: return@LaunchedEffect) {
            "setup" -> navigateTo(DriverDestination.Setup)
            "filters" -> navigateTo(DriverDestination.Filters)
            "account" -> navigateTo(DriverDestination.Account)
            "history" -> navigateTo(DriverDestination.History)
            "zones" -> navigateTo(DriverDestination.Zones)
            "live-test" -> runCatching { context.startActivity(android.content.Intent(context, LiveAcceptTestActivity::class.java)) }
        }
        InAppLinks.consume()
    }

    fun requestActivation() {
        // Running with accessibility on: nothing to start. Running by choice with accessibility off: the circle shows
        // stopped, and «ابدأ» lists what is missing (the accessibility setting) below.
        if (checkingActivation || (isActive && accessibilityEnabled)) return
        if (isRestoringSession || sessionRestoreError) {
            runtimeMessage = DriverStatus(
                if (isRestoringSession) context.getString(R.string.ss_restoring_session_wait)
                else context.getString(R.string.ss_session_update_failed),
                isError = sessionRestoreError,
            )
            return
        }
        if (!draftValidation.isValid) {
            runtimeMessage = DriverStatus(context.getString(R.string.ss_fix_conditions_before_start), isError = true)
            return
        }
        if (filtersDirty || isSavingFilters) {
            runtimeMessage = DriverStatus(context.getString(R.string.ss_autosave_wait), isError = true)
            return
        }
        if (!FilterDraft.canStartWith(savedFilters)) {
            navigateTo(DriverDestination.Filters)
            filtersMessage = DriverStatus(context.getString(R.string.ss_set_one_condition), isError = true)
            return
        }
        refreshRuntimePrerequisites()
        // Everything that blocks the start is listed together, not one prompt at a time. Notifications no longer block
        // it (owner, 2026-11-12): the keeper runs in the foreground without them; they are asked for, not required.
        if (!accessibilityEnabled) {
            showMissingPermissions = true
            return
        }
        if (!batteryUnrestricted && !batteryGatePassed) {
            batteryGate = true
            return
        }
        if (!notificationsEnabled) onRequestNotificationPermission()
        runtimeMessage = null
        // A paid period already saved on this phone starts at once: the server is asked in the
        // background, and only its explicit refusal stops monitoring (the licence loop handles it).
        // Waiting on «جارٍ التحقق من اشتراكك» at every start was dead time (owner, 2026-10-31).
        if (Settings.subscriptionEndsAtMs > System.currentTimeMillis()) {
            showActivationConsent = true
            scope.launch {
                runCatching { SupabaseClient.revalidateLicense() }
                licenseInMemory = SupabaseClient.hasValidLicense()
            }
            return
        }
        checkingActivation = true
        scope.launch {
            try {
                // هذا هو موضع الفحص الشبكي الصريح الوحيد في مسار بدء التشغيل.
                // A failed network check never blocks a subscriber whose end date is already saved.
                val verified = SupabaseClient.revalidateLicense().getOrNull() == true && SupabaseClient.hasValidLicense() ||
                    Settings.subscriptionEndsAtMs > System.currentTimeMillis()
                licenseInMemory = SupabaseClient.hasValidLicense()
                if (verified) {
                    showActivationConsent = true
                } else {
                    runtimeMessage = DriverStatus(
                        context.getString(R.string.ss_verify_failed_renew),
                        isError = true,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                runtimeMessage = DriverStatus(context.getString(R.string.ss_verify_failed_network), isError = true)
            } finally {
                checkingActivation = false
            }
        }
    }

    LaunchedEffect(resumeAfterBattery) {
        if (resumeAfterBattery == 0) return@LaunchedEffect
        delay(350)
        refreshRuntimePrerequisites()
        if (batteryUnrestricted) requestActivation()
        else runtimeMessage = DriverStatus(context.getString(R.string.ss_battery_still_limited), isError = true)
    }

    fun confirmActivation() {
        showActivationConsent = false
        refreshRuntimePrerequisites()
        if (filtersDirty || isSavingFilters || !FilterDraft.canStartWith(savedFilters) || !accessibilityEnabled ||
            !KeeperStart.licensed(SupabaseClient.hasValidLicense(), Settings.subscriptionEndsAtMs, System.currentTimeMillis())) {
            Settings.isActive = false
            isActive = false
            runtimeMessage = DriverStatus(context.getString(R.string.ss_requirements_changed), isError = true)
            return
        }
        val result = latestToggleKeeper(true)
        if (result.isFailure) {
            Settings.isActive = false
            isActive = false
            val why = when (KeeperStart.failureOf(result.exceptionOrNull())) {
                StartFailure.DISCLOSURE_NEEDED -> R.string.ss_start_failed_disclosure
                StartFailure.NO_LICENCE -> R.string.ss_start_failed_licence
                StartFailure.FOREGROUND_NOT_ALLOWED -> R.string.ss_start_failed_foreground
                StartFailure.OTHER -> R.string.ss_start_failed_perms
            }
            runtimeMessage = DriverStatus(context.getString(why), isError = true)
        } else {
            isActive = true
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            runtimeMessage = DriverStatus(context.getString(R.string.ss_monitoring_started), success = true)
        }
    }

    // Every page except home goes back one step (the page it was opened from), never out of the app.
    fun goBack() {
        returnToSetupAfterAction = false
        val previous = backStack.removeLastOrNull()
        destination = previous ?: DriverDestination.Dashboard
        if (destination == DriverDestination.Dashboard) backStack.clear()
    }
    BackHandler(enabled = destination != DriverDestination.Dashboard) { goBack() }

    if (batteryGate) {
        AlertDialog(
            onDismissRequest = { batteryGate = false },
            icon = { Icon(Icons.Outlined.WarningAmber, contentDescription = null) },
            title = { Text(stringResource(R.string.ss_battery_gate_title)) },
            text = { Text(stringResource(R.string.ss_battery_gate_text), style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(onClick = {
                    batteryGate = false
                    if (PowerSetup.open(context) { PowerSetup.batteryIntent(context) }) startAfterBattery = true
                    else { batteryGatePassed = true; runtimeMessage = DriverStatus(context.getString(R.string.ss_power_open_failed), true) }
                }, modifier = Modifier.testTag("battery-gate-allow")) { Text(stringResource(R.string.ss_battery_gate_allow)) }
            },
            dismissButton = {
                TextButton(onClick = { batteryGate = false; batteryGatePassed = true; requestActivation() },
                    modifier = Modifier.testTag("battery-gate-later")) { Text(stringResource(R.string.ss_battery_gate_later)) }
            },
        )
    }
    if (showMissingPermissions) {
        AlertDialog(
            onDismissRequest = { showMissingPermissions = false },
            icon = { Icon(Icons.Outlined.WarningAmber, contentDescription = null) },
            title = { Text(stringResource(R.string.ss_dlg_perms_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.ss_dlg_perms_text),
                        style = MaterialTheme.typography.bodyMedium)
                    if (!accessibilityEnabled) PermissionAction(Icons.Outlined.AccessibilityNew, stringResource(R.string.ss_perm_a11y_title),
                        stringResource(R.string.ss_perm_a11y_why), stringResource(R.string.ss_enable)) {
                        showMissingPermissions = false
                        if (onOpenA11y().isFailure) {
                            runtimeMessage = DriverStatus(context.getString(R.string.ss_a11y_open_failed), true)
                        }
                    }
                    if (!notificationsEnabled) PermissionAction(Icons.Outlined.Notifications, stringResource(R.string.ss_perm_notif_title),
                        stringResource(R.string.ss_perm_notif_why), stringResource(R.string.ss_allow)) {
                        showMissingPermissions = false
                        onRequestNotificationPermission()
                    }
                    if (!batteryUnrestricted) PermissionAction(Icons.Outlined.BatteryChargingFull, stringResource(R.string.ss_perm_batt_title),
                        stringResource(R.string.ss_perm_batt_why), stringResource(R.string.ss_allow)) {
                        if (!PowerSetup.open(context) { PowerSetup.batteryIntent(context) }) runtimeMessage = DriverStatus(context.getString(R.string.ss_power_open_failed), true)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showMissingPermissions = false }) { Text(stringResource(R.string.ss_done)) } },
        )
    }

    if (showActivationConsent) {
        AlertDialog(
            onDismissRequest = { showActivationConsent = false },
            title = { Text(stringResource(R.string.ss_dlg_start_title)) },
            text = {
                Text(
                    stringResource(R.string.ss_dlg_start_text)
                )
            },
            confirmButton = { TextButton(onClick = ::confirmActivation) { Text(stringResource(R.string.ss_dlg_start_confirm)) } },
            dismissButton = { TextButton(onClick = { showActivationConsent = false }) { Text(stringResource(R.string.ss_cancel)) } },
        )
    }

    if (showResetFilters) {
        AlertDialog(
            onDismissRequest = { showResetFilters = false },
            title = { Text(stringResource(R.string.ss_dlg_reset_title)) },
            text = { Text(stringResource(R.string.ss_dlg_reset_text)) },
            confirmButton = {
                TextButton(onClick = {
                    showResetFilters = false
                    updateDraft(FilterDraft.from(EngineConfig()))
                }) { Text(stringResource(R.string.ss_reset)) }
            },
            dismissButton = { TextButton(onClick = { showResetFilters = false }) { Text(stringResource(R.string.ss_cancel)) } },
        )
    }

    // Notifications are recommended, not required (owner, 2026-11-12), and a saved paid period is a licence offline
    // (rule 1.6), so neither leaves a red count the driver cannot clear.
    // One answer for «subscribed» on every readiness list (audit 04 3.3): the saved paid period counts offline (rule 1.6), as
    // the badge counts it; the lists read the licence held in memory alone and showed a paying driver's subscription red.
    val hasAccess = KeeperStart.licensed(licenseInMemory, Settings.subscriptionEndsAtMs, System.currentTimeMillis())
    val missingCount = DashboardBadge.missing(
        accessibility = accessibilityEnabled, licenseInMemory = licenseInMemory,
        subscriptionEndsAtMs = Settings.subscriptionEndsAtMs, nowMs = System.currentTimeMillis(),
        batteryUnrestricted = batteryUnrestricted, autostartDone = autostartDone,
    )
    DriverNavigationShell(
        destination = destination,
        onDestinationSelected = ::navigateTo,
        dashboardBadge = missingCount,
    ) {
        SabbaqDepthContent(target = destination, order = { it.ordinal }, label = "driver-destination") { page ->
        when (page) {
            DriverDestination.Dashboard -> DashboardPage(
                onAccessChecked = { refreshRuntimePrerequisites() },
                isActive = isActive,
                isCheckingActivation = checkingActivation,
                isRestoringSession = isRestoringSession,
                sessionRestoreError = sessionRestoreError,
                onRetrySessionRestore = onRetrySessionRestore,
                accessibilityEnabled = accessibilityEnabled,
                notificationsEnabled = notificationsEnabled,
                licenseInMemory = licenseInMemory,
                subscriptionSnapshot = subscriptionSnapshot,
                draft = draft,
                draftErrors = draftValidation.errors,
                filtersMessage = filtersMessage,
                onQuickDraftChange = { updateDraft(it, stopIfActive = false) },
                activeFilterCount = FilterDraft.from(savedFilters).activeCount(),
                message = runtimeMessage,
                onToggle = { enabled -> if (enabled) requestActivation() else stopKeeper() },
                onOpenA11y = {
                    if (onOpenA11y().isFailure) {
                        runtimeMessage = DriverStatus(context.getString(R.string.ss_a11y_open_failed2), true)
                    }
                },
                onRequestNotifications = onRequestNotificationPermission,
                onOpenFilters = { navigateTo(DriverDestination.Filters) },
                onOpenZone = { kind ->
                    navigateTo(when (kind) { ZoneKind.GO -> DriverDestination.Zones; ZoneKind.AVOID -> DriverDestination.ZonesAvoid; ZoneKind.GOV -> DriverDestination.ZonesReady })
                },
                onOpenAccount = { navigateTo(DriverDestination.Account) },
                onOpenSupport = { navigateTo(DriverDestination.Support) },
                onOpenSetupGuide = { navigateTo(DriverDestination.Setup) },
                onOpenHistory = { navigateTo(DriverDestination.History) },
                onOpenPower = { navigateTo(DriverDestination.Power) },
                batteryUnrestricted = batteryUnrestricted,
                hibernationOff = hibernationOff,
                onOpenHibernation = {
                    if (!PowerSetup.open(context) { app.sabbaq.fleet.KeepAlive.hibernationIntent(context) }) runtimeMessage = DriverStatus(context.getString(R.string.ss_power_open_failed), true)
                },
                // Only where this phone has an auto-start screen: the app info page is no such screen (owner, 2026-12-06).
                autostartNeeded = PowerSetup.needsAutostart() && (autostartDone || PowerSetup.autostartAvailable(context)),
                autostartDone = autostartDone,
                notifAccessNeeded = app.sabbaq.service.NotificationAccess.needed(Settings.engineConfig.targetApp),
                notifAccessOn = notifAccessOn,
                onOpenNotifAccess = {
                    if (!app.sabbaq.service.NotificationAccess.open(context)) {
                        runtimeMessage = DriverStatus(context.getString(R.string.ss_ready_notif_access_failed), true)
                    }
                },
                onOpenBattery = {
                    if (!PowerSetup.open(context) { PowerSetup.batteryIntent(context) }) runtimeMessage = DriverStatus(context.getString(R.string.ss_power_open_failed), true)
                },
                onOpenAutostart = {
                    if (PowerSetup.openAutostart(context)) {
                        // The setting cannot be read back; opening it is taken as done, and the row explains what to switch on.
                        Settings.autostartConfirmed = true
                        autostartDone = true
                    } else runtimeMessage = DriverStatus(context.getString(R.string.ss_power_open_failed), true)
                },
            )

            DriverDestination.Setup -> DriverPage {
                val leaveGuide = {
                    SetupGuidePreferences.markDone(context)
                    navigateTo(DriverDestination.Dashboard)
                }
                // The guide takes a new driver once, in order, from installing to Sabbaq able to accept offers (owner,
                // 2026-12-06), and asks only what this phone has: its maker and its Android version decide each step.
                // The subscription is the server's (the trial starts by itself after sign-in); the recommendations are in
                // «جاهزية الجهاز»; the floating button, location, microphone and updates are asked where they are used.
                // A step whose setting this phone does not have (this maker, model or Android version) is not asked.
                val makerSteps = DeviceSetupUi.steps().filter { deviceSetupTick >= 0 && it in DeviceSetupUi.guideSteps() &&
                    (DeviceSetupUi.isDone(it) || DeviceSetupUi.tried(it) || DeviceSetupUi.available(context, it)) }
                SetupGuidePage(
                    steps = listOfNotNull(
                        // 1. Reading and accepting the offer. Android 13+ on a file install asks «السماح بالإعدادات المقيّدة»
                        // inside this step (MainActivity's restricted-settings guidance), on that phone only.
                        SetupStep(
                            icon = Icons.Outlined.AccessibilityNew,
                            title = stringResource(R.string.ss_setup_a11y_title),
                            why = stringResource(R.string.ss_setup_a11y_why),
                            actionLabel = stringResource(R.string.ss_setup_a11y_action),
                            done = accessibilityEnabled,
                            onAction = {
                                if (onOpenA11y().isFailure) {
                                    runtimeMessage = DriverStatus(context.getString(R.string.ss_a11y_open_failed2), true)
                                }
                            },
                        ),
                        // 2. Android's own battery limit, where this phone has the screen to lift it.
                        if (PowerSetup.batteryAvailable(context)) SetupStep(
                            icon = Icons.Outlined.BatteryChargingFull,
                            title = stringResource(R.string.ss_setup_batt_title),
                            why = stringResource(R.string.ss_setup_batt_why),
                            actionLabel = stringResource(R.string.ss_allow),
                            done = batteryUnrestricted,
                            onAction = {
                                if (!PowerSetup.open(context) { PowerSetup.batteryIntent(context) }) runtimeMessage = DriverStatus(context.getString(R.string.ss_power_open_failed), true)
                            },
                        ) else null,
                    ) + makerSteps.map { step ->
                        // 3. The maker's own setting that stops apps, where the maker has one (handbook 51). Opened once
                        // counts, kept: Sabbaq cannot always read it, and a done step that turned back put another button
                        // under the driver's finger.
                        SetupStep(
                            icon = Icons.Outlined.RestartAlt,
                            title = DeviceSetupUi.title(step),
                            why = DeviceSetupUi.how(step),
                            actionLabel = stringResource(R.string.ss_setup_open_setting),
                            done = DeviceSetupUi.isDone(step) || DeviceSetupUi.tried(step),
                            onAction = { DeviceSetupUi.open(context, step, orAppInfo = false); deviceSetupTick++ },
                        )
                    } + listOfNotNull(
                        // 3, for a maker Sabbaq has no screens of but that has an auto-start setting (Asus, Meizu…).
                        if (DeviceSetupUi.family == app.sabbaq.core.engine.DeviceSetup.Family.OTHER && PowerSetup.needsAutostart() &&
                            (autostartDone || PowerSetup.autostartAvailable(context))) SetupStep(
                            icon = Icons.Outlined.RestartAlt,
                            title = stringResource(R.string.ss_setup_autostart_title),
                            why = stringResource(R.string.ss_setup_autostart_why),
                            actionLabel = stringResource(R.string.ss_setup_open_setting),
                            done = autostartDone,
                            onAction = {
                                if (PowerSetup.openAutostart(context)) {
                                    Settings.autostartConfirmed = true
                                    autostartDone = true
                                } else runtimeMessage = DriverStatus(context.getString(R.string.ss_power_open_failed), true)
                            },
                        ) else null,
                        // 4. Being told when Sabbaq stops. Asked only from Android 13: before it Android grants it by itself.
                        if (android.os.Build.VERSION.SDK_INT >= 33) SetupStep(
                            icon = Icons.Outlined.Notifications,
                            title = stringResource(R.string.ss_setup_notif_title),
                            why = stringResource(R.string.ss_setup_notif_why),
                            actionLabel = stringResource(R.string.ss_allow_notifications),
                            done = notificationsEnabled,
                            onAction = onRequestNotificationPermission,
                        ) else null,
                    ),
                    onTryExample = { SetupGuidePreferences.markDone(context); navigateTo(DriverDestination.Simulator) },
                    onFinish = leaveGuide,
                    onLater = leaveGuide,
                )
            }

            DriverDestination.Filters -> FiltersPage(
                draft = draft,
                validationErrors = draftValidation.errors,
                dirty = filtersDirty,
                isSaving = isSavingFilters,
                message = filtersMessage,
                onDraftChange = ::updateDraft,
                onSave = ::retrySaveDraft,
                // Back to what is saved without saving it again (Gemini 279 #19: the revert wrote the same values and said
                // «saved»); the new revision drops a save still waiting.
                onRevert = { draft = FilterDraft.from(savedFilters); filterRevision += 1; isSavingFilters = false; filtersMessage = null },
                onReset = { showResetFilters = true },
            )

            DriverDestination.Simulator -> SimulatorPage(savedFilters = savedFilters)

            DriverDestination.Zones, DriverDestination.ZonesAvoid, DriverDestination.ZonesReady -> DriverPage {
                SabbaqAnimatedMessage(filtersMessage?.message, filtersMessage?.tone ?: SabbaqTone.Info)
                // The page being drawn, not the one chosen: leaving a zone page mid-animation switched its kind (audit A5-18).
                val kind = when (page) { DriverDestination.ZonesAvoid -> ZoneKind.AVOID; DriverDestination.ZonesReady -> ZoneKind.GOV; else -> ZoneKind.GO }
                androidx.compose.runtime.key(kind) { ZoneKindPage(kind, draft, draftValidation.errors, ::updateDraft) }
            }

            // «التشغيل والطاقة» from the side menu opens that section of the settings itself (owner, 2026-12-06).
            DriverDestination.Settings, DriverDestination.Power -> key(page) { DriverPage {
                val openBattery = {
                    if (!PowerSetup.open(context) { PowerSetup.batteryIntent(context) }) runtimeMessage = DriverStatus(context.getString(R.string.ss_power_open_failed), true)
                    Unit
                }
                val openA11y = {
                    if (onOpenA11y().isFailure) {
                        runtimeMessage = DriverStatus(context.getString(R.string.ss_a11y_open_failed2), true)
                    }
                }
                SettingsHubPage(
                    permissions = listOf(
                        ReadinessItem(Icons.Outlined.AccessibilityNew, stringResource(R.string.ss_perm_a11y_title), accessibilityEnabled,
                            stringResource(R.string.ss_ready_a11y_ready), stringResource(R.string.ss_ready_a11y_why), stringResource(R.string.ss_setup_a11y_action), openA11y),
                        ReadinessItem(Icons.Outlined.Notifications, stringResource(R.string.ss_ready_notif_title), notificationsEnabled,
                            stringResource(R.string.ss_ready_notif_ready), stringResource(R.string.ss_ready_notif_why), stringResource(R.string.ss_allow), onRequestNotificationPermission),
                        ReadinessItem(Icons.Outlined.VerifiedUser, stringResource(R.string.ss_ready_sub_title), hasAccess,
                            stringResource(R.string.ss_ready_sub_ready), stringResource(R.string.ss_ready_sub_why), stringResource(R.string.ss_setup_open_account)) { navigateTo(DriverDestination.Account) },
                    ),
                    power = buildList {
                        // Read here, on every phone (audit 04 4.4): read only inside the maker steps' filter, a phone with
                        // no maker steps never re-read the rows below after the driver came back from the settings.
                        @Suppress("UNUSED_VARIABLE") val refresh = deviceSetupTick
                        add(ReadinessItem(Icons.Outlined.BatteryChargingFull, stringResource(R.string.ss_perm_batt_title), batteryUnrestricted,
                            stringResource(R.string.ss_setup_batt_done), stringResource(R.string.ss_ready_batt_why), stringResource(R.string.ss_allow), openBattery))
                        // The floating button's permission is asked where the button is turned on («الزر العائم» on the
                        // dashboard, the turbo calibration), never listed here as missing (owner, 2026-12-06).
                        if (android.os.Build.VERSION.SDK_INT >= 30) add(ReadinessItem(Icons.Outlined.BatteryAlert, stringResource(R.string.keep_hib_t),
                            hibernationOff, stringResource(R.string.keep_hib_done), stringResource(R.string.keep_hib_b),
                            stringResource(R.string.ss_setup_open_setting)) {
                            if (!PowerSetup.open(context) { app.sabbaq.fleet.KeepAlive.hibernationIntent(context) }) runtimeMessage = DriverStatus(context.getString(R.string.ss_power_open_failed), true)
                        }.recommended())
                        DeviceSetupUi.steps().filter { deviceSetupTick >= 0 }.forEach { step ->
                            val manual = DeviceSetupUi.tried(step) && !DeviceSetupUi.isDone(step)
                            add(ReadinessItem(Icons.Outlined.RestartAlt, DeviceSetupUi.title(step), DeviceSetupUi.isDone(step), DeviceSetupUi.done(),
                                if (manual) DeviceSetupUi.notConfirmed() else DeviceSetupUi.how(step),
                                stringResource(if (manual) R.string.ds_manual_action else R.string.ds_verify_action)) {
                                if (manual) { DeviceSetupUi.markManual(step); deviceSetupTick++ } else DeviceSetupUi.open(context, step)
                            }.let { if (step !in DeviceSetupUi.guideSteps()) it.recommended() else it })
                        }
                        if (DeviceSetupUi.family == app.sabbaq.core.engine.DeviceSetup.Family.OTHER && PowerSetup.needsAutostart() &&
                            (autostartDone || PowerSetup.autostartAvailable(context))) add(ReadinessItem(Icons.Outlined.RestartAlt, stringResource(R.string.ss_ready_autostart_title), autostartDone,
                            stringResource(R.string.ss_setup_autostart_done), stringResource(R.string.ss_ready_autostart_why), stringResource(R.string.ss_setup_open_setting)) {
                            if (PowerSetup.openAutostart(context)) {
                                Settings.autostartConfirmed = true
                                autostartDone = true
                            } else runtimeMessage = DriverStatus(context.getString(R.string.ss_power_open_failed), true)
                        })
                        if (app.sabbaq.service.NotificationAccess.needed(Settings.engineConfig.targetApp)) add(ReadinessItem(Icons.Outlined.Notifications,
                            stringResource(R.string.ss_ready_notif_access_title), notifAccessOn, stringResource(R.string.ss_ready_notif_access_done),
                            stringResource(R.string.ss_ready_notif_access_why), stringResource(R.string.ss_setup_open_setting)) {
                            if (!app.sabbaq.service.NotificationAccess.open(context)) {
                                runtimeMessage = DriverStatus(context.getString(R.string.ss_ready_notif_access_failed), true)
                            }
                        }.recommended())
                    },
                    themeMode = themeMode,
                    onThemeChange = onThemeChange,
                    onOpenSimulator = { navigateTo(DriverDestination.Simulator) },
                    onOpenHistory = { navigateTo(DriverDestination.History) },
                    onOpenSetupGuide = { navigateTo(DriverDestination.Setup) },
                    openSection = if (page == DriverDestination.Power) SettingsSection.Power else null,
                )
            } }

            DriverDestination.History -> DriverPage {
                OfferDecisionLogScreen(
                    onDiagnosisAction = { action ->
                        when (action) {
                            DiagnosisAction.ACCESSIBILITY -> if (onOpenA11y().isFailure) {
                                runtimeMessage = DriverStatus(context.getString(R.string.ss_a11y_open_failed2), true)
                            }
                            DiagnosisAction.ACCOUNT -> navigateTo(DriverDestination.Account)
                            DiagnosisAction.CONDITIONS -> navigateTo(DriverDestination.Filters)
                            DiagnosisAction.ZONES_GO -> navigateTo(DriverDestination.Zones)
                            DiagnosisAction.ZONES_AVOID -> navigateTo(DriverDestination.ZonesAvoid)
                            DiagnosisAction.ZONES_READY -> navigateTo(DriverDestination.ZonesReady)
                            DiagnosisAction.SUPPORT -> navigateTo(DriverDestination.Support)
                            // The app's own scope and context, as every other way to update (audit 04 4.5, A5-15): leaving
                            // or turning the screen no longer cuts the download.
                            DiagnosisAction.UPDATE -> app.sabbaq.fleet.ApkUpdater.start(context, app.sabbaq.fleet.FleetRepository.release.value)
                            DiagnosisAction.NONE -> Unit
                        }
                    },
                )
            }

            DriverDestination.Support -> SupportPage()

            DriverDestination.Referrals -> DriverPage { ReferralsPage() }

            // «بوابة الوكيل» (0210): only an account the server says is an agent reaches it (the menu shows it then).
            DriverDestination.Agent -> DriverPage { AgentPortalPage() }

            // In the side menu by its own name (owner 2026-12-06: nobody found it inside «الإعدادات»).
            DriverDestination.RoadAlerts -> DriverPage { RoadAlertsPage() }

            DriverDestination.Account -> AccountPage(
                licenseInMemory = licenseInMemory,
                message = accountMessage,
                onLicenseChanged = {
                    licenseInMemory = it
                    if (returnToSetupAfterAction && it) {
                        returnToSetupAfterAction = false
                        navigateTo(DriverDestination.Setup)
                    }
                },
                onMessage = { accountMessage = it },
                onAccountDeleted = {
                    if (isActive) stopKeeper()
                    onAccountDeleted()
                },
                onOpenSupport = { navigateTo(DriverDestination.Support) },
                onOpenReferrals = { navigateTo(DriverDestination.Referrals) },
                onSignOut = onRequestLogout,
            )
        }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun DriverNavigationShell(
    destination: DriverDestination,
    onDestinationSelected: (DriverDestination) -> Unit,
    dashboardBadge: Int = 0,
    content: @Composable () -> Unit,
) {
    // A red count on «حالة العمل» keeps missing permissions visible from every page.
    val navIcon: @Composable (DriverNavItem) -> Unit = { item ->
        val selected = destination == item.destination
        if (item.destination == DriverDestination.Dashboard && dashboardBadge > 0) {
            BadgedBox(badge = { Badge { Text("$dashboardBadge") } }) {
                Icon(item.icon, contentDescription = stringResource(R.string.nav_missing_badge, stringResource(item.labelRes), dashboardBadge), modifier = Modifier.flipWhenSelected(selected))
            }
        } else {
            Icon(item.icon, contentDescription = stringResource(item.labelRes), modifier = Modifier.flipWhenSelected(selected))
        }
    }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 700.dp
        if (useRail) {
            Row(modifier = Modifier.fillMaxSize()) {
                // Wide screens: the same navy bar standing at the side, items stacked.
                val brand = LocalSabbaqBrand.current
                Surface(
                    modifier = Modifier.fillMaxHeight().width(104.dp),
                    color = brand.heroStart,
                    shape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp),
                    shadowElevation = 10.dp,
                ) {
                    Column(
                        Modifier.fillMaxHeight().padding(vertical = 16.dp).selectableGroup(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        driverDestinations.forEach { item ->
                            SabbaqBarItem(
                                selected = destination == item.destination,
                                label = stringResource(item.labelRes),
                                onClick = { onDestinationSelected(item.destination) },
                                modifier = Modifier.fillMaxWidth(),
                            ) { navIcon(item) }
                        }
                    }
                }
                Box(modifier = Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                    content()
                    // Not over the support chat: it covered the message box and the send button; the chat has its own WhatsApp line.
                    if (destination != DriverDestination.Support) WhatsAppQuickButton(Modifier.align(Alignment.BottomEnd).padding(16.dp))
                }
            }
        } else {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                floatingActionButton = { if (destination != DriverDestination.Support) WhatsAppQuickButton() },
                bottomBar = {
                    // Hidden while the keyboard is up (owner, 2026-12-05: the support message box went under the keyboard):
                    // the bar's height plus the keyboard left the chat less room than its own lines.
                    if (!androidx.compose.foundation.layout.WindowInsets.isImeVisible) SabbaqBottomBar(
                        items = bottomDriverDestinations,
                        isSelected = { destination == it.destination },
                        label = { stringResource(it.labelRes) },
                        icon = { item, _ -> navIcon(item) },
                        onSelect = { onDestinationSelected(it.destination) },
                    )
                },
            ) { padding ->
                // The bar's padding is consumed, so a page's imePadding adds only the keyboard part the bar does not already
                // take: it was added on top, and pushed the support message box under the keyboard.
                Box(
                    modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
                    contentAlignment = Alignment.TopCenter,
                ) { content() }
            }
        }
    }
}

@Composable
internal fun DriverPage(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .widthIn(max = 900.dp)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) { content() }
}

/**
 * When the work page becomes [SubscriptionRequiredPage]: the server says there is no access
 * (ended, never started, suspended or rejected by the administration), or a trial or subscription
 * the phone holds has passed its end while the app stayed open. Unknown (no answer yet) never does.
 */
internal object SubscriptionGate {
    private val NO_ACCESS = setOf(LicenseState.EXPIRED, LicenseState.PENDING, LicenseState.UNREGISTERED, LicenseState.BANNED, LicenseState.REJECTED)

    fun blocks(snapshot: SubscriptionSnapshot?, nowMs: Long): Boolean {
        val state = snapshot?.state ?: return false
        if (state in NO_ACCESS) return true
        val until = snapshot.validUntil ?: return false
        return (state == LicenseState.ACTIVE || state == LicenseState.TRIAL) && until.toEpochMilli() <= nowMs
    }
}

internal data class ReadinessItem(
    val icon: ImageVector,
    val title: String,
    val ready: Boolean,
    val readyText: String,
    val missingText: String,
    val actionLabel: String,
    val onAction: () -> Unit,
) {
    /**
     * A recommendation, never a condition: shown with its button, not counted missing (the battery exemption, owner
     * 2026-12-05). Outside the constructor so every call keeps passing its action last, as a trailing lambda.
     */
    var optional: Boolean = false
        private set

    fun recommended(): ReadinessItem = apply { optional = true }
}

private fun Context.isSabbaqAccessibilityEnabled(): Boolean {
    val expectedId = ComponentName(this, SabbaqA11yService::class.java).flattenToString()
    val manager = getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager ?: return false
    return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any { it.id == expectedId }
}

private fun Context.hasNotificationPermission(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

private const val MAX_BACK_STACK = 12

/** What the «ابدأ» circle shows: working only when the driver's choice is on and the accessibility service is too. */
internal object OperationState {
    fun running(choiceOn: Boolean, accessibilityOn: Boolean): Boolean = choiceOn && accessibilityOn
}
