package app.sabbaq.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.foundation.layout.width
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import app.sabbaq.ui.theme.LocalSabbaqBrand
import app.sabbaq.ui.theme.LocalReducedMotion
import app.sabbaq.ui.theme.SabbaqMotion
import app.sabbaq.ui.theme.tilt3D
import app.sabbaq.ui.theme.sabbaqEntrance
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.sabbaq.R
import androidx.compose.ui.res.stringResource
import app.sabbaq.Settings
import app.sabbaq.network.LicenseState
import app.sabbaq.network.SubscriptionSnapshot

@Composable
private fun ActiveSubscriptionStatusCard(
    snapshot: SubscriptionSnapshot?,
    onOpenAccount: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val state = snapshot?.state
    val isPro = state == LicenseState.ACTIVE
    val isTrial = state == LicenseState.TRIAL
    val until = when (state) {
        LicenseState.ACTIVE -> snapshot?.proUntil
        LicenseState.TRIAL -> snapshot?.trialUntil
        else -> null
    }
    // A live countdown in the last 48 hours (audit 31-13): the card redraws each minute then, each half hour before.
    // The gate's own clock (Gemini 279 #260): a phone clock moved forward or back no longer moves the bar.
    var nowMs by remember { mutableLongStateOf(app.sabbaq.service.EngineGate.licenceNow()) }
    LaunchedEffect(until) {
        while (true) {
            val left = until?.toEpochMilli()?.minus(app.sabbaq.service.EngineGate.licenceNow()) ?: return@LaunchedEffect
            if (left <= 0) { nowMs = app.sabbaq.service.EngineGate.licenceNow(); return@LaunchedEffect }
            kotlinx.coroutines.delay(if (left <= COUNTDOWN_MS) 60_000L - System.currentTimeMillis() % 60_000L else 30 * 60_000L)
            nowMs = app.sabbaq.service.EngineGate.licenceNow()
        }
    }
    val now = java.time.Instant.ofEpochMilli(nowMs)
    val remaining = until?.let { java.time.Duration.between(now, it).coerceAtLeast(java.time.Duration.ZERO) }
    val remainingDays = remaining?.toDays()
    val endDate = remember(until) {
        until?.let {
            java.time.format.DateTimeFormatter.ofPattern("d MMMM yyyy", sabbaqDateLocale())
                .withZone(java.time.ZoneId.systemDefault()).format(it)
        }
    }
    val title = when (state) {
        LicenseState.ACTIVE -> stringResource(R.string.ss_sub_pro)
        LicenseState.TRIAL -> stringResource(R.string.ss_sub_trial)
        LicenseState.PENDING -> stringResource(R.string.ss_sub_pending)
        LicenseState.EXPIRED -> stringResource(R.string.ss_sub_expired)
        LicenseState.DEVICE_MISMATCH -> stringResource(R.string.ss_sub_mismatch)
        LicenseState.BANNED, LicenseState.REJECTED -> stringResource(R.string.ss_sub_unavailable)
        LicenseState.UNREGISTERED, null -> stringResource(R.string.ss_sub_unknown)
    }
    val countdown = remaining?.takeIf { (isPro || isTrial) && it.toMillis() in 1..COUNTDOWN_MS }
    val detail = when {
        countdown != null -> stringResource(R.string.ss_sub_countdown, countdown.toHours().toInt(), (countdown.toMinutes() % 60).toInt(), endDate ?: "")
        (isPro || isTrial) && remainingDays == 0L -> stringResource(R.string.ss_sub_ends_today)
        (isPro || isTrial) && remainingDays != null -> stringResource(R.string.ss_sub_remaining, ArabicCount.days(remainingDays.toInt()), endDate ?: "")
        isPro || isTrial -> stringResource(R.string.ss_sub_available)
        state == LicenseState.PENDING -> stringResource(R.string.ss_sub_pending_detail)
        state == null -> stringResource(R.string.ss_sub_update_from_account)
        else -> stringResource(R.string.ss_sub_open_account_detail)
    }
    val endingSoon = (isPro || isTrial) && remainingDays != null && remainingDays <= 2
    // The share left of the period from the server's start (0156, audit 32-11), for a paid period too; without a start
    // (a period from before the server kept it) a trial falls back to its length, and a paid period shows the date only.
    val timeline = if (isPro || isTrial) app.sabbaq.core.SubscriptionTimeline.of(snapshot?.periodStart?.toEpochMilli(), until?.toEpochMilli(), nowMs) else null
    val trialProgress = timeline?.let { 1f - it.usedFraction }
        ?: if (isTrial && remaining != null) snapshot?.trialDays?.takeIf { it > 0 }?.let { days ->
            (remaining.toMinutes().toFloat() / (days * 24 * 60f)).coerceIn(0f, 1f)
        } else null

    val content = colors.onSurface
    val cardStateDescription = stringResource(R.string.ss_sub_state_desc, title, detail)
    // A paid or trial period is a membership card (owner, 2026-12-05: «يحسّ أنه Pro»): the brand's navy with a gold rim and
    // glow for Pro, the live green for a trial. The same words, numbers and tap as before; any other state keeps the plain
    // warning card below.
    if (isPro || isTrial) {
        val brand = LocalSabbaqBrand.current
        val accent = if (isPro) PRO_GOLD else brand.heroAccent
        val shape = MaterialTheme.shapes.large
        val openLabel = stringResource(R.string.ss_open_account_label)
        Box(
            modifier
                .fillMaxWidth()
                .shadow(if (isPro) 10.dp else 4.dp, shape, spotColor = if (isPro) PRO_GOLD_DEEP else Color.Black)
                .clip(shape)
                .background(Brush.linearGradient(listOf(brand.heroStart, brand.heroEnd, brand.heroStart)))
                .drawBehind {
                    // A soft glow from the top corner, under the content.
                    val center = androidx.compose.ui.geometry.Offset(size.width * 0.9f, 0f)
                    drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = 0.22f), Color.Transparent), center, size.height * 1.4f),
                        radius = size.height * 1.4f, center = center)
                }
                .border(1.dp, Brush.linearGradient(listOf(accent.copy(alpha = 0.85f), accent.copy(alpha = 0.12f), accent.copy(alpha = 0.55f))), shape)
                .semantics(mergeDescendants = true) { stateDescription = cardStateDescription }
                .clickable(onClickLabel = openLabel, onClick = onOpenAccount)
                .padding(horizontal = 18.dp, vertical = 16.dp)
                .testTag("subscription-card-premium"),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    MembershipBadge(isPro = isPro, isTrial = isTrial, onDark = true)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = brand.onHero,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(detail, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
                            color = if (endingSoon) ENDING_ON_DARK else accent, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = brand.onHeroMuted)
                }
                trialProgress?.let { progress ->
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                        color = if (endingSoon) ENDING_ON_DARK else accent,
                        trackColor = brand.onHero.copy(alpha = 0.14f),
                        drawStopIndicator = {},
                    )
                }
            }
        }
        return
    }
    SabbaqCard(
        modifier = modifier.semantics(mergeDescendants = true) { stateDescription = cardStateDescription },
        style = SabbaqCardStyle.Plain,
        destructive = !isPro && !isTrial,
        onClick = onOpenAccount,
        onClickLabel = stringResource(R.string.ss_open_account_label),
    ) {
        Box {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MembershipBadge(isPro = isPro, isTrial = isTrial)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = when {
                                endingSoon -> colors.error
                                else -> content.copy(alpha = 0.85f)
                            },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = content.copy(alpha = 0.8f))
                }
                trialProgress?.let { progress ->
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                        color = colors.primary,
                        trackColor = colors.primary.copy(alpha = 0.18f),
                    )
                }
            }
        }
    }
}

/** The live hours-and-minutes countdown starts 48 hours before the end. */
private const val COUNTDOWN_MS = 48L * 60 * 60_000L

/** «PRO» in gold for members, «تجربة» for trial users, a warning mark otherwise. */
@Composable
private fun MembershipBadge(isPro: Boolean, isTrial: Boolean, onDark: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val (label, fill, ink) = when {
        isPro -> Triple("PRO", Brush.linearGradient(listOf(Color(0xFFF7D774), Color(0xFFD9A526))), Color(0xFF3A2A00))
        // On the navy card the trial badge is the live green, not navy on navy.
        isTrial && onDark -> Triple(stringResource(R.string.ss_badge_trial), Brush.linearGradient(listOf(Color(0xFF22C55E), Color(0xFF16A34A))), Color(0xFF052E16))
        isTrial -> Triple(stringResource(R.string.ss_badge_trial), Brush.linearGradient(listOf(colors.primary, colors.primary)), colors.onPrimary)
        else -> Triple("!", Brush.linearGradient(listOf(colors.error, colors.error)), colors.onError)
    }
    Box(
        modifier = Modifier
            .heightIn(min = if (onDark) 44.dp else 36.dp)
            .widthIn(min = if (onDark) 64.dp else 52.dp)
            .shadow(if (isPro) 6.dp else 0.dp, RoundedCornerShape(12.dp), spotColor = Color(0xFFD9A526))
            .clip(RoundedCornerShape(12.dp))
            .background(fill)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = if (onDark) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge, color = ink,
            fontWeight = FontWeight.ExtraBold, letterSpacing = if (onDark && isPro) 1.5.sp else 0.sp)
    }
}

@Composable
internal fun DashboardPage(
    isActive: Boolean,
    isCheckingActivation: Boolean,
    isRestoringSession: Boolean,
    sessionRestoreError: Boolean,
    onRetrySessionRestore: () -> Unit,
    accessibilityEnabled: Boolean,
    notificationsEnabled: Boolean,
    licenseInMemory: Boolean,
    subscriptionSnapshot: SubscriptionSnapshot?,
    activeFilterCount: Int,
    draft: FilterDraft,
    draftErrors: Map<String, String>,
    filtersMessage: DriverStatus?,
    onQuickDraftChange: (FilterDraft) -> Unit,
    message: DriverStatus?,
    onToggle: (Boolean) -> Unit,
    onOpenA11y: () -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenFilters: () -> Unit,
    onOpenZone: (ZoneKind) -> Unit,
    onOpenAccount: () -> Unit,
    onOpenSupport: () -> Unit = {},
    onOpenSetupGuide: () -> Unit,
    batteryUnrestricted: Boolean = true,
    hibernationOff: Boolean = true,
    onOpenHibernation: () -> Unit = {},
    autostartNeeded: Boolean = false,
    autostartDone: Boolean = true,
    onOpenBattery: () -> Unit = {},
    onOpenAutostart: () -> Unit = {},
    onOpenHistory: () -> Unit = {},
    notifAccessNeeded: Boolean = false,
    notifAccessOn: Boolean = true,
    onOpenNotifAccess: () -> Unit = {},
    onAccessChecked: () -> Unit = {},
) = DriverPage {
    val readiness = listOf(
        ReadinessItem(Icons.Outlined.AccessibilityNew, stringResource(R.string.ss_perm_a11y_title), accessibilityEnabled,
            stringResource(R.string.ss_ready_a11y_ready), stringResource(R.string.ss_ready_a11y_why), stringResource(R.string.ss_setup_a11y_action), onOpenA11y),
        ReadinessItem(Icons.Outlined.Notifications, stringResource(R.string.ss_ready_notif_title), notificationsEnabled,
            stringResource(R.string.ss_ready_notif_ready), stringResource(R.string.ss_ready_notif_why), stringResource(R.string.ss_allow), onRequestNotifications),
        ReadinessItem(Icons.Outlined.VerifiedUser, stringResource(R.string.ss_ready_sub_title),
            KeeperStart.licensed(licenseInMemory, Settings.subscriptionEndsAtMs, System.currentTimeMillis()),
            stringResource(R.string.ss_ready_sub_ready), stringResource(R.string.ss_ready_sub_why), stringResource(R.string.ss_setup_open_account), onOpenAccount),
    )
    // What keeps it running when the screen locks, the phone sleeps or restarts.
    val power = buildList {
        add(ReadinessItem(Icons.Outlined.BatteryChargingFull, stringResource(R.string.ss_perm_batt_title), batteryUnrestricted,
            stringResource(R.string.ss_setup_batt_done), stringResource(R.string.ss_ready_batt_why), stringResource(R.string.ss_allow), onOpenBattery, optional = true))
        // Android 11+ pauses apps it considers unused; a row here, not a separate warning card.
        if (android.os.Build.VERSION.SDK_INT >= 30) add(ReadinessItem(Icons.Outlined.BatteryAlert, stringResource(R.string.keep_hib_t), hibernationOff,
            stringResource(R.string.keep_hib_done), stringResource(R.string.keep_hib_b), stringResource(R.string.ss_setup_open_setting), onOpenHibernation))
        if (autostartNeeded) add(ReadinessItem(Icons.Outlined.RestartAlt, stringResource(R.string.ss_ready_autostart_title), autostartDone,
            stringResource(R.string.ss_setup_autostart_done), stringResource(R.string.ss_ready_autostart_why), stringResource(R.string.ss_setup_open_setting), onOpenAutostart))
        if (notifAccessNeeded) add(ReadinessItem(Icons.Outlined.Notifications, stringResource(R.string.ss_ready_notif_access_title), notifAccessOn,
            stringResource(R.string.ss_ready_notif_access_done), stringResource(R.string.ss_ready_notif_access_why), stringResource(R.string.ss_setup_open_setting), onOpenNotifAccess))
    }
    val readyCount = readiness.count { it.ready }
    // A recommendation (the battery exemption) is shown but never counted, so «ابدأ» never reads it as missing.
    val counted = power.filterNot { it.optional }
    val allCount = readiness.size + counted.size
    val allReady = readyCount + counted.count { it.ready }
    if (isRestoringSession || sessionRestoreError) {
        SessionRestoreNotice(isRestoring = isRestoringSession, onRetry = onRetrySessionRestore)
    }
    // The reference app's «انتهى اشتراكك»: without access the work page is this page, not the engine.
    if (!isRestoringSession && SubscriptionGate.blocks(subscriptionSnapshot, System.currentTimeMillis())) {
        SubscriptionRequiredPage(snapshot = subscriptionSnapshot, onOpenAccount = onOpenAccount, onOpenSupport = onOpenSupport,
            onAccessChecked = onAccessChecked)
        return@DriverPage
    }
    ActiveSubscriptionStatusCard(
        snapshot = subscriptionSnapshot,
        onOpenAccount = onOpenAccount,
        modifier = Modifier.sabbaqEntrance(0),
    )
    MaintenanceBanner()
    UpdateBanner()
    OperationHero(
        // «يعمل» only when Sabbaq can read offers (owner, 2026-11-22: «زر ابدأ اذا تفعيل يعمل مفترض كل شي تمام»).
        // Android may switch accessibility off while the driver's choice stays on; the circle then shows stopped and
        // «ابدأ» leads to the setting, while the saved choice still resumes monitoring by itself once it is back.
        isActive = OperationState.running(isActive, accessibilityEnabled),
        isChecking = isCheckingActivation || isRestoringSession,
        readyCount = allReady,
        totalCount = allCount,
        onToggle = onToggle,
        canStart = !isRestoringSession && !sessionRestoreError,
        busyText = if (isRestoringSession) stringResource(R.string.ss_busy_restoring) else stringResource(R.string.ss_busy_verifying),
        modifier = Modifier.sabbaqEntrance(1),
    )
    SabbaqAnimatedMessage(message?.message, message?.tone ?: SabbaqTone.Info)
    // What stops the work comes right under «ابدأ», not after the conditions (UX review 2026-11-09).
    val missing = (readiness + counted).filterNot { it.ready }
    if (missing.isNotEmpty()) MissingPermissionsCard(missing, Modifier.sabbaqEntrance(1))
    FirstWinRescueCard(isActive = isActive, onOpenFilters = onOpenFilters, onOpenA11y = onOpenA11y,
        onOpenNotifAccess = onOpenNotifAccess, onOpenSupport = onOpenSupport)
    TodayStatsStrip(onOpen = onOpenHistory, modifier = Modifier.sabbaqEntrance(2))
    // The last 48 hours of a period (audit 33-18): what Sabbaq did, beside the countdown, before the end.
    run {
        val s = subscriptionSnapshot
        val end = when (s?.state) {
            app.sabbaq.network.LicenseState.ACTIVE -> s?.proUntil
            app.sabbaq.network.LicenseState.TRIAL -> s?.trialUntil
            else -> null
        }
        val left = end?.toEpochMilli()?.minus(System.currentTimeMillis())
        if (left != null && left in 1..48 * 3_600_000L) ValueBackedRenewalCard()
    }
    AcceptSpeedBadge()
    DailyGoalCard()
    AvoidBandsBadge(onOpen = onOpenFilters)
    ActiveShiftBadge()
    // Always on the dashboard, whether monitoring runs or not: the control works in both states.
    FloatingControlButton(Modifier.sabbaqEntrance(2))
    ActiveConditionsCockpit(
        draft = draft,
        errors = draftErrors,
        activeCount = activeFilterCount,
        isActive = isActive,
        saveMessage = filtersMessage,
        onDraftChange = onQuickDraftChange,
        onOpenFilters = onOpenFilters,
        onOpenZone = onOpenZone,
        modifier = Modifier.sabbaqEntrance(2),
    )
    // «تشخيص الرصد» lives only in «النشاط والتشخيص», next to the statistics (owner, 2026-10-30).
    // A missing step is shown once, in the red card above; the two checklists below only confirm a ready phone.
    if (missing.isEmpty()) {
        SabbaqCard(
            title = if (readyCount == readiness.size) stringResource(R.string.ss_card_ready_title) else stringResource(R.string.ss_card_before_start),
            subtitle = if (readyCount == readiness.size) stringResource(R.string.ss_card_ready_sub)
                else stringResource(R.string.ss_card_steps_left, ArabicCount.steps(readiness.size - readyCount)),
            modifier = Modifier.sabbaqEntrance(1),
        ) {
            val readyCountState = stringResource(R.string.ss_ready_count_state, readyCount, readiness.size)
            val progress by animateFloatAsState(
                targetValue = readyCount.toFloat() / readiness.size,
                animationSpec = tween(SabbaqMotion.LONG, easing = SabbaqMotion.Emphasized),
                label = "readiness-progress",
            )
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().semantics { stateDescription = readyCountState },
            )
            readiness.forEachIndexed { index, item ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ReadinessRow(item)
            }
            SabbaqButton(
                if (readyCount < readiness.size) stringResource(R.string.ss_complete_setup_steps) else stringResource(R.string.ss_setup_guide),
                onClick = onOpenSetupGuide,
                style = if (readyCount < readiness.size) SabbaqButtonStyle.Secondary else SabbaqButtonStyle.Text,
                icon = Icons.Outlined.Tune,
            )
        }

        val powerReady = power.all { it.ready || it.optional }
        SabbaqCard(
            title = if (powerReady) stringResource(R.string.ss_card_full_power_on) else stringResource(R.string.ss_card_full_power_off),
            subtitle = if (powerReady) stringResource(R.string.ss_card_full_power_on_sub)
                else stringResource(R.string.ss_card_full_power_off_sub),
            modifier = Modifier.sabbaqEntrance(2),
        ) {
            power.forEachIndexed { index, item ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ReadinessRow(item)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ReadinessRow(ReadinessItem(Icons.Outlined.Autorenew, stringResource(R.string.ss_resume_after_restart), true,
                stringResource(R.string.ss_resume_after_restart_ready), "", "", {}))
        }
    }

    // Voice alerts live in «الإعدادات ← الصوت والتنبيهات»; statistics live in «النشاط والتشخيص».
    // A new driver's question; after the first week it stays in «الإعدادات ← المنصات المدعومة» (UX review 2026-11-09).
    val context = LocalContext.current
    val firstWeek = remember {
        runCatching { System.currentTimeMillis() - context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime < 7L * 24 * 3_600_000 }
            .getOrDefault(true)
    }
    if (firstWeek) SupportedPlatformsCard(Modifier.sabbaqEntrance(5))
}

@Composable
private fun SessionRestoreNotice(isRestoring: Boolean, onRetry: () -> Unit) {
    val container = if (isRestoring) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.errorContainer
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = container,
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    if (isRestoring) stringResource(R.string.ss_restore_welcome) else stringResource(R.string.ss_restore_session_failed),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    if (isRestoring) stringResource(R.string.ss_restore_checking)
                    else stringResource(R.string.ss_restore_local),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!isRestoring) TextButton(onClick = onRetry) { Text(stringResource(R.string.ss_retry)) }
            }
            if (isRestoring) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        }
    }
}

/**
 * «شروط القيادة»: the ride app, the conditions drivers change most and, below «قنص الطلبات بدون
 * وجهة», the places and zones, editable in place (the same components as «طلبات تناسبك», so both
 * edit one draft). Everything else stays on the full page behind the button.
 */
@Composable
private fun ActiveConditionsCockpit(
    draft: FilterDraft,
    errors: Map<String, String>,
    activeCount: Int,
    isActive: Boolean,
    saveMessage: DriverStatus?,
    onDraftChange: (FilterDraft) -> Unit,
    onOpenFilters: () -> Unit,
    onOpenZone: (ZoneKind) -> Unit,
    modifier: Modifier = Modifier,
) {
    SabbaqCard(
        title = stringResource(R.string.ss_conditions_title),
        subtitle = when {
            activeCount == 0 -> stringResource(R.string.ss_conditions_none)
            isActive -> stringResource(R.string.ss_conditions_active_live, ArabicCount.conditions(activeCount))
            else -> stringResource(R.string.ss_conditions_active_saved, ArabicCount.conditions(activeCount))
        },
        modifier = modifier,
    ) {
        QuickConditionsPanel(draft, errors, onDraftChange)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        ZoneConditions(draft, errors, onOpenZone)
        SabbaqAnimatedMessage(saveMessage?.message, saveMessage?.tone ?: SabbaqTone.Info)
        // A link, plainly one (owner 2026-11-16): brand-coloured underlined words with an arrow; the whole row is the target.
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MaterialTheme.shapes.medium)
                .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onOpenFilters)
                .padding(horizontal = 4.dp).testTag("conditions-more-link"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Outlined.FilterAlt, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Text(
                stringResource(R.string.ss_conditions_more),
                style = MaterialTheme.typography.titleSmall.copy(textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
    }
}

/**
 * The single control of the dashboard. While monitoring is live a slow radar pulse
 * radiates from the status mark; it stops the moment monitoring stops, so the motion
 * itself is the state signal (paired with text for screen readers).
 */
@Composable
private fun OperationHero(
    isActive: Boolean,
    isChecking: Boolean,
    readyCount: Int,
    totalCount: Int,
    onToggle: (Boolean) -> Unit,
    canStart: Boolean = true,
    busyText: String = stringResource(R.string.ss_busy_verifying),
    modifier: Modifier = Modifier,
) {
    val brand = LocalSabbaqBrand.current
    val reduced = LocalReducedMotion.current
    val readinessState = stringResource(R.string.ss_readiness_state, readyCount, totalCount)
    val readiness = if (totalCount > 0) readyCount.toFloat() / totalCount else 0f
    val ring by animateFloatAsState(
        targetValue = if (isActive) 1f else readiness,
        animationSpec = tween(SabbaqMotion.LONG, easing = SabbaqMotion.Emphasized),
        label = "dial-ring",
    )
    // One 12 s clock drives the radar face: three times faster while monitoring runs, slow and
    // dim while stopped, frozen under reduced motion.
    val clock = if (reduced) null else rememberInfiniteTransition(label = "dial-clock").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(12_000, easing = LinearEasing)),
        label = "dial-clock-phase",
    )
    // Read only where it is drawn: read here, the whole hero was composed again on every frame (audit A5-04).
    val sweepAngleOf = { ((clock?.value ?: 0.15f) * (if (isActive) 3f else 1f) * 360f) % 360f }

    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        // A quarter smaller than the first dial (owner, 2026-11-09), so the cards under it show sooner.
        val dial = minOf(maxWidth * 0.75f, 255.dp)
        Box(
            modifier = Modifier
                .size(dial)
                .tilt3D(maxDegrees = 6f, idle = true)
                .shadow(18.dp, CircleShape, ambientColor = brand.heroEnd, spotColor = brand.heroEnd)
                .clip(CircleShape)
                .border(2.dp, brand.signature.copy(alpha = 0.6f), CircleShape)
                .background(Brush.radialGradient(listOf(brand.heroEnd, brand.heroStart))),
            contentAlignment = Alignment.Center,
        ) {
            DialRadarFace(sweepAngleOf = sweepAngleOf, active = isActive, modifier = Modifier.matchParentSize())
            Canvas(Modifier.matchParentSize()) {
                val radius = size.minDimension / 2f
                val bezel = 10.dp.toPx()
                // Minute ticks: 60 marks, longer every five like a watch bezel.
                for (i in 0 until 60) {
                    val major = i % 5 == 0
                    val angle = Math.toRadians(i * 6.0 - 90.0)
                    val outer = radius - bezel
                    val inner = outer - if (major) 9.dp.toPx() else 4.dp.toPx()
                    drawLine(
                        color = brand.onHero.copy(alpha = if (major) 0.55f else 0.22f),
                        start = center + androidx.compose.ui.geometry.Offset((kotlin.math.cos(angle) * inner).toFloat(), (kotlin.math.sin(angle) * inner).toFloat()),
                        end = center + androidx.compose.ui.geometry.Offset((kotlin.math.cos(angle) * outer).toFloat(), (kotlin.math.sin(angle) * outer).toFloat()),
                        strokeWidth = if (major) 2.dp.toPx() else 1.dp.toPx(),
                    )
                }
                // Readiness ring (stopped) / full live ring (running).
                val ringWidth = 6.dp.toPx()
                val inset = bezel / 2f + ringWidth / 2f - 2.dp.toPx()
                val arcSize = androidx.compose.ui.geometry.Size(size.width - inset * 2, size.height - inset * 2)
                val topLeft = androidx.compose.ui.geometry.Offset(inset, inset)
                drawArc(brand.onHero.copy(alpha = 0.14f), -90f, 360f, false, topLeft, arcSize, style = Stroke(ringWidth))
                drawArc(brand.heroAccent, -90f, 360f * ring, false, topLeft, arcSize,
                    style = Stroke(ringWidth, cap = androidx.compose.ui.graphics.StrokeCap.Round))
                // The bezel tip of the radar sweep: the dial's second hand.
                if (isActive) {
                    drawArc(
                        brush = Brush.sweepGradient(listOf(Color.Transparent, brand.onHero.copy(alpha = 0.9f)), center),
                        startAngle = sweepAngleOf() - 90f - 36f, sweepAngle = 36f, useCenter = false,
                        topLeft = topLeft, size = arcSize,
                        style = Stroke(ringWidth, cap = androidx.compose.ui.graphics.StrokeCap.Round),
                    )
                }
            }
            Column(
                modifier = Modifier
                    .widthIn(max = dial * 0.74f)
                    .semantics(mergeDescendants = false) { liveRegion = LiveRegionMode.Polite },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isActive) LiveStatusMark(isActive = true)
                else SabbaqProgressCoin(done = readyCount, total = totalCount,
                    modifier = Modifier.semantics { stateDescription = readinessState })
                AnimatedContent(
                    targetState = isActive,
                    transitionSpec = { (fadeIn(tween(SabbaqMotion.MEDIUM)) togetherWith fadeOut(tween(SabbaqMotion.SHORT))) },
                    label = "hero-status",
                ) { active ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            if (active) stringResource(R.string.ss_hero_active) else stringResource(R.string.ss_hero_stopped),
                            style = MaterialTheme.typography.titleMedium,
                            color = brand.onHero,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            if (active) stringResource(R.string.ss_hero_active_sub)
                            else if (readyCount < totalCount) stringResource(R.string.ss_hero_ready_sub, readyCount, totalCount)
                            else stringResource(R.string.ss_hero_allready_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = brand.onHeroMuted,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                        )
                    }
                }
                val toggleContentDescription = if (isActive) stringResource(R.string.ss_stop_cd) else stringResource(R.string.ss_start_cd)
                SabbaqButton(
                    text = if (isActive) stringResource(R.string.ss_stop) else stringResource(R.string.ss_start),
                    onClick = { onToggle(!isActive) },
                    enabled = isActive || canStart,
                    busy = isChecking,
                    busyText = busyText,
                    icon = if (isActive) Icons.Outlined.Stop else Icons.Outlined.PlayArrow,
                    fillWidth = false,
                    modifier = Modifier.semantics {
                        contentDescription = toggleContentDescription
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isActive) brand.onHero.copy(alpha = 0.14f) else brand.signature,
                        contentColor = if (isActive) brand.onHero else brand.onSignature,
                        disabledContainerColor = brand.onHero.copy(alpha = 0.24f),
                        disabledContentColor = brand.onHero,
                    ),
                )
            }
        }
    }
}

/**
 * The dial's own 3D scene: a radar seen from above. Depth rings shade toward the rim, a lit
 * cone sweeps with the second hand, and order blips flare as it passes (the matched one keeps a
 * halo). A soft dark core behind the centre keeps the text readable over the motion.
 */
@Composable
private fun DialRadarFace(sweepAngleOf: () -> Float, active: Boolean, modifier: Modifier = Modifier) {
    val brand = LocalSabbaqBrand.current
    Canvas(modifier) {
        val sweepAngle = sweepAngleOf()
        val radius = size.minDimension / 2f
        val accent = brand.heroAccent
        val light = brand.onHero
        val intensity = if (active) 1f else 0.45f

        // Depth: the face is lit at the centre and falls into shadow toward the bezel.
        drawCircle(Brush.radialGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.28f)), center, radius), radius, center)
        for (ring in 1..4) {
            val k = ring / 4.6f
            drawCircle(accent.copy(alpha = 0.10f * intensity * (1.2f - k)), radius * k, center, style = Stroke(1.dp.toPx()))
        }
        drawLine(accent.copy(alpha = 0.08f * intensity), center.copy(x = center.x - radius * 0.86f), center.copy(x = center.x + radius * 0.86f), strokeWidth = 1.dp.toPx())
        drawLine(accent.copy(alpha = 0.08f * intensity), center.copy(y = center.y - radius * 0.86f), center.copy(y = center.y + radius * 0.86f), strokeWidth = 1.dp.toPx())

        // The sweep cone trailing behind the hand, in canvas angles (0° = 3 o'clock).
        val handAngle = sweepAngle - 90f
        drawArc(
            brush = Brush.sweepGradient(
                0f to Color.Transparent,
                0.85f to Color.Transparent,
                1f to accent.copy(alpha = 0.38f * intensity),
                center = center,
            ),
            startAngle = handAngle - 60f, sweepAngle = 60f, useCenter = true,
            topLeft = center - androidx.compose.ui.geometry.Offset(radius * 0.86f, radius * 0.86f),
            size = androidx.compose.ui.geometry.Size(radius * 1.72f, radius * 1.72f),
        )
        rotate(handAngle + 90f, center) {
            drawLine(
                Brush.verticalGradient(listOf(accent.copy(alpha = 0.9f * intensity), Color.Transparent), startY = center.y - radius * 0.86f, endY = center.y),
                start = center, end = center.copy(y = center.y - radius * 0.86f), strokeWidth = 2.dp.toPx(),
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
            )
        }

        // Order blips: brightest right after the sweep passes them, fading over the next turn.
        listOf(Triple(38f, 0.62f, false), Triple(152f, 0.74f, true), Triple(250f, 0.52f, false), Triple(318f, 0.80f, false)).forEach { (angle, dist, matched) ->
            val since = ((sweepAngle - angle) % 360f + 360f) % 360f / 360f
            val glow = (1f - since).let { it * it } * intensity
            val rad = Math.toRadians(angle - 90.0)
            val spot = center + androidx.compose.ui.geometry.Offset(
                (kotlin.math.cos(rad) * radius * dist).toFloat(), (kotlin.math.sin(rad) * radius * dist).toFloat(),
            )
            val color = if (matched) accent else light
            drawCircle(color.copy(alpha = 0.18f + 0.6f * glow), radius = (3.dp.toPx() + 3.dp.toPx() * glow), center = spot)
            if (matched && active) drawCircle(accent.copy(alpha = 0.22f * (0.4f + glow)), radius = 11.dp.toPx(), center = spot, style = Stroke(1.5.dp.toPx()))
        }

        // Readability core behind the centred status, button and text.
        drawCircle(Brush.radialGradient(listOf(brand.heroStart.copy(alpha = 0.78f), Color.Transparent), center, radius * 0.62f), radius * 0.62f, center)
    }
}

@Composable
private fun LiveStatusMark(isActive: Boolean) {
    val brand = LocalSabbaqBrand.current
    val reduced = LocalReducedMotion.current
    Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
        if (isActive && !reduced) {
            val pulse = rememberInfiniteTransition(label = "live-pulse")
            val phase by pulse.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing)),
                label = "live-pulse-phase",
            )
            Canvas(Modifier.matchParentSize()) {
                listOf(phase, (phase + 0.5f) % 1f).forEach { p ->
                    drawCircle(
                        color = brand.heroAccent.copy(alpha = (1f - p) * 0.45f),
                        radius = size.minDimension / 2f * (0.45f + 0.55f * p),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }
        }
        Surface(
            shape = CircleShape,
            color = if (isActive) brand.heroAccent else brand.onHero.copy(alpha = 0.16f),
            contentColor = if (isActive) brand.heroStart else brand.onHero,
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (isActive) Icons.Outlined.CheckCircle else Icons.Outlined.Stop,
                    contentDescription = if (isActive) stringResource(R.string.ss_hero_active) else stringResource(R.string.ss_hero_stopped),
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
}

/** One readiness requirement. The whole row is the action, so no extra button rows are needed. */
@Composable
internal fun ReadinessRow(item: ReadinessItem) {
    val tint by animateColorAsState(
        if (item.ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        tween(SabbaqMotion.MEDIUM),
        label = "readiness-tint",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            // A row with nothing to do is not announced as a button (audit 04 7.8).
            .then(if (item.actionLabel.isEmpty()) Modifier
                else Modifier.clickable(onClickLabel = item.actionLabel, role = Role.Button, onClick = item.onAction))
            .heightIn(min = 56.dp)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(item.icon, contentDescription = null, tint = tint)
        Column(modifier = Modifier.weight(1f)) {
            Text(item.title, style = MaterialTheme.typography.titleSmall)
            Text(if (item.ready) item.readyText else item.missingText, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (item.ready) {
            SabbaqStatusPill(stringResource(R.string.ss_ready_pill), ready = true)
        } else if (item.actionLabel.isNotEmpty()) {
            Button(onClick = item.onAction, contentPadding = PaddingValues(horizontal = 16.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                Text(item.actionLabel, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/**
 * The missing permissions in the warning colours, kept compact so the work page stays visible (owner,
 * 2026-11-10): one line per permission with why it matters and the button to the exact system screen.
 * Disappears once everything is granted.
 */
@Composable
private fun MissingPermissionsCard(missing: List<ReadinessItem>, modifier: Modifier = Modifier) {
    SabbaqCard(
        title = stringResource(R.string.ss_missing_title, ArabicCount.permissions(missing.size)),
        destructive = true,
        // One line on a phone (owner, 2026-11-10): the long title in the smaller title size.
        titleStyle = MaterialTheme.typography.titleSmall,
        modifier = modifier,
    ) {
        missing.forEach { item -> CompactPermissionRow(item) }
    }
}

/** One missing permission on a single row: its icon, name and one line of why, and the grant button. */
@Composable
private fun CompactPermissionRow(item: ReadinessItem) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(item.icon, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(item.missingText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (item.actionLabel.isNotEmpty()) {
            Button(onClick = item.onAction, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                Text(item.actionLabel, style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}

/** One permission: what it is, why, and the button that grants it. */
@Composable
internal fun PermissionAction(icon: ImageVector, title: String, why: String, action: String, onClick: () -> Unit) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SabbaqIconBadge(icon, destructive = true)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(onClick = onClick, contentPadding = PaddingValues(horizontal = 16.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                Text(action, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** The Pro gold of the badge, and its deeper shade for the glow under the card. */
private val PRO_GOLD = Color(0xFFF7D774)
private val PRO_GOLD_DEEP = Color(0xFFD9A526)
/** «Ending soon» on the navy card: the light red that reads on navy (the theme's red is for white cards). */
private val ENDING_ON_DARK = Color(0xFFFCA5A5)
