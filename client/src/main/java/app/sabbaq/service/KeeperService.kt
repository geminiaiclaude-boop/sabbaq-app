package app.sabbaq.service

import app.sabbaq.notifications.NotificationAccent
import app.sabbaq.fleet.FloatingBubble
import android.os.PowerManager
import app.sabbaq.fleet.FleetRepository
import app.sabbaq.fleet.KeepAlive
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.sabbaq.LocaleManager
import app.sabbaq.Settings
import app.sabbaq.core.TelemetryStage
import app.sabbaq.network.SupabaseClient
import app.sabbaq.notifications.NotificationCenter
import app.sabbaq.notifications.NotificationTemplates
import app.sabbaq.telemetry.TelemetryRepository
import app.sabbaq.voice.VoiceAnnouncer
import app.sabbaq.voice.VoiceKind
import app.sabbaq.voice.VoiceLines
import app.sabbaq.voice.VoiceRules
import java.time.Instant
import app.sabbaq.ui.MainActivity
import kotlinx.coroutines.*

/**
 * Keeps monitoring alive while the driver wants it: a visible foreground service that
 * renews the session and license lease, resumes on its own after the process is killed
 * (START_STICKY) or the phone restarts (BootReceiver), and re-checks the moment the screen
 * turns on so an offer shown right after unlocking is not missed. It never decides on an
 * offer itself; the accessibility service reads its state from [Settings.isActive].
 */
class KeeperService : Service() {
    // A throw that escapes a launch is traced, not handed to the platform (CrashLog rethrows, which kills the process).
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate +
        CoroutineExceptionHandler { _, e -> TelemetryRepository.trace(TelemetryStage.UPDATE_STATE, "keeper_loop_error", detail = app.sabbaq.ErrorWhere.of(e)) })
    private var licenseMonitor: Job? = null
    private var screenReceiver: BroadcastReceiver? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    /** The network came back while the session restore waited: it tries again now, not at the end of its backoff. */
    private val restoreWake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private var offlineAlert: Job? = null
    private var offlineAnnounced = false
    private var monitoringLive = false
    private var inboxSyncedAt = 0L
    private var pausedForOutage = false
    private var accessibilityWasOn: Boolean? = null
    private var subscriptionWarnedFor: Instant? = null
    private var subscriptionWarnedLevel = 0

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Special use always; plus location while a geographic rule is on and location is granted, so
     * the zone stage keeps the driver's position while the ride app is in front. Android refuses
     * the location type when the start comes from the background (boot, sticky restart): then the
     * service runs without it and the zones use the last saved position.
     */
    private fun startForegroundWithTypes(notification: android.app.Notification) {
        val base = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        val wantsLocation = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            Settings.engineConfig.zoneStageOn && app.sabbaq.service.zones.DriverLocationTracker.hasPermission(this)
        if (wantsLocation) {
            try {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, base or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                withoutLocation = false
                return
            } catch (e: SecurityException) {
                withoutLocation = true
                Log.w(TAG, "location type refused, running without it")
                TelemetryRepository.trace(TelemetryStage.DEVICE_INFO, "keeper_no_location_type", detail = "security")
            } catch (e: IllegalStateException) {
                withoutLocation = true
                Log.w(TAG, "location type refused, running without it")
                TelemetryRepository.trace(TelemetryStage.DEVICE_INFO, "keeper_no_location_type", detail = "background")
            }
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, base)
    }

    /**
     * A start Android refused. On a keeper already running in the foreground (a later start from the settings or the
     * bubble, refused from the background on Android 14) the running monitoring is kept as it is (audit M-02: it was
     * stopped by the refusal of a start it did not need).
     */
    private fun refusedStart(startId: Int, why: String): Int {
        if (isRunning) {
            // Not a pause: monitoring runs on. DEVICE_INFO keeps it out of every count of stops.
            TelemetryRepository.trace(TelemetryStage.DEVICE_INFO, "keeper_restart_refused_kept:$why")
            return START_STICKY
        }
        TelemetryRepository.trace(TelemetryStage.PAUSED, "keeper_start_refused:$why")
        Settings.isActive = false
        stoppingOnPurpose = true
        stopSelf(startId)
        return START_NOT_STICKY
    }

    /** Android kills the app if a service started in the foreground exits without startForeground. */
    private fun enterForegroundBeforeExit() {
        if (isRunning) return
        createChannel()
        runCatching { startForegroundWithTypes(buildNotification(resuming = true)) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            enterForegroundBeforeExit()
            // The driver stopped it: do not resume after a restart either.
            Settings.stopMonitoring("notification_stop")
            Settings.isActive = false
            KeepAlive.schedule(this)
            stoppingOnPurpose = true
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        // Monitoring on and the disclosure accepted are all a start needs: without the notification permission (Android
        // 13+) the foreground service still runs and still protects monitoring (owner, 2026-11-12). The former
        // ServicesSafetyPolicy said only that, with four functions no code called (audit D-02).
        if (!Settings.monitoringWanted || !Settings.a11yDisclosureAccepted) {
            Log.w(TAG, "تم رفض تشغيل خدمة أمامية غير مفعلة")
            TelemetryRepository.trace(TelemetryStage.PAUSED, if (!Settings.monitoringWanted) "keeper_start_not_wanted" else "keeper_start_no_disclosure")
            enterForegroundBeforeExit()
            Settings.isActive = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stoppingOnPurpose = true
            stopSelf(startId)
            return START_NOT_STICKY
        }

        createChannel()
        return try {
            // Visible first: Android requires the notification within seconds of the start.
            startForegroundWithTypes(buildNotification(resuming = !SupabaseClient.hasValidLicense()))
            registerScreenReceiver()
            if (licenseMonitor?.isActive != true) {
                licenseMonitor = serviceScope.launch { monitor() }
            }
            if (!isRunning) Settings.lastMonitoringStartedAtMs = System.currentTimeMillis()
            running = java.lang.ref.WeakReference(this)
            isRunning = true
            KeeperGap.started(intent?.action)
            BootStartAlert.cancel(this)
            KeepAlive.startedOk(this)
            KeepAlive.schedule(this)
            acquireWakeLock()
            FloatingBubble.refresh()
            // Android recreates a sticky service after killing it; monitor() restores the session.
            START_STICKY
        } catch (e: SecurityException) {
            Log.e(TAG, "رفض النظام تشغيل الخدمة الأمامية")
            refusedStart(startId, "security")
        } catch (e: IllegalStateException) {
            Log.e(TAG, "لم تعد حالة التطبيق تسمح بخدمة أمامية")
            refusedStart(startId, "background")
        }
    }

    private suspend fun monitor() {
        // After a restart the license lease is empty: resume the saved session first.
        val resuming = !SupabaseClient.hasValidLicense()
        if (resuming) {
            // The restore may wait up to 20 minutes for the network (audit H-06): what does not need the licence runs now,
            // the network's return wakes the restore at once, and with the saved paid period running (the gate already
            // taps, rule 6) the state the driver sees says running, not stopped.
            KeeperLoop.step(::loopError) { registerNetworkCallback(); true }
            KeeperLoop.step(::loopError) { checkAccessibility(); true }
            if (KeeperLicense.unconfirmed(null, Settings.subscriptionEndsAtMs, EngineGate.licenceNow()) == KeeperLicense.Action.RUN) {
                Settings.isActive = true
                updateNotification()
            }
            val restored = restoreWithRetry()
            // The driver stopped it while the session was being restored: no alert for a stop they chose.
            if (!Settings.monitoringWanted) { shutDown(); return }
            // Rule 6, the same answer as every later minute: only the server's refusal stops a subscriber; unreachable
            // past the saved paid period waits for the network with the engine gated. Stopping here told the driver
            // Sabbaq had stopped, and the watchdog restarted it into the same stop every 15 minutes without coverage.
            when (KeeperLicense.unconfirmed(restored, Settings.subscriptionEndsAtMs, EngineGate.licenceNow())) {
                KeeperLicense.Action.STOP -> { stoppedOnItsOwn(); shutDown(); return }
                KeeperLicense.Action.PAUSE -> pauseForOutage()
                KeeperLicense.Action.RUN -> Unit
            }
        }
        monitoringLive = true
        if (!pausedForOutage) {
            Settings.isActive = true
            updateNotification()
            VoiceAnnouncer.announce(VoiceKind.Status, if (resuming) VoiceLines.RESUMED else VoiceLines.STARTED)
        }
        // Each step on its own: one throw ended the loop for good, and with it every licence re-check (KeeperLoop).
        KeeperLoop.step(::loopError) { registerNetworkCallback(); true }
        KeeperLoop.step(::loopError) { checkAccessibility(); true }
        KeeperLoop.step(::loopError) { EngineGate.refresh(this); true }
        KeeperLoop.step(::loopError) { warnIfSubscriptionEnding(); true }
        refreshProfiles(force = true)
        runCatching { FleetRepository.refreshIfStale(force = true) }
        KeeperLoop.step(::loopError) { syncInbox(); true }
        while (currentCoroutineContext().isActive) {
            delay(60_000)
            if (!KeeperLoop.step(::loopError) { checkStillAllowed() }) break
            // The full gate once a minute, as EngineGate.open promises: a debugger attached since, and the newest-seen time
            // moving on while the phone is offline (audit A3-02).
            KeeperLoop.step(::loopError) { EngineGate.refresh(this@KeeperService); true }
            KeeperLoop.step(::loopError) {
                KeeperGap.alive()
                refreshProfiles(force = false)
                runCatching { FleetRepository.refreshIfStale() }
                acquireWakeLock()
                FloatingBubble.refresh()
                syncInbox()
                // A notification listener Android unbound stays dead until rebound (SabbaqNotificationService).
                if (NotificationAccess.needed(Settings.engineConfig.targetApp)) SabbaqNotificationService.rebindIfLost(this@KeeperService)
                true
            }
        }
    }

    private fun loopError(e: Throwable) {
        TelemetryRepository.trace(TelemetryStage.UPDATE_STATE, "keeper_loop_error", detail = app.sabbaq.ErrorWhere.of(e))
    }

    /**
     * The driver works inside the ride app, so administration messages would wait unseen in the
     * inbox: every few minutes sync it and raise recent new ones as a system alert.
     */
    private suspend fun syncInbox() {
        val now = SystemClock.elapsedRealtime()
        if (inboxSyncedAt != 0L && now - inboxSyncedAt < INBOX_SYNC_MILLIS) return
        inboxSyncedAt = now
        val known = NotificationCenter.state.value.items.mapTo(HashSet()) { it.id }
        val synced = try {
            NotificationCenter.refresh()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (!synced) return
        // Shared with NotificationSyncJob (app closed), so each message is raised once.
        app.sabbaq.notifications.SystemAlerts.raiseNew(this, known)
    }

    /**
     * After a reboot the service usually starts before Wi-Fi or mobile data is up. A network
     * failure leaves the saved session intact, so keep retrying with backoff; only a definitive
     * answer (refresh token refused, no saved session, license not valid) stops monitoring.
     */
    /** true restored; false refused by the server; null not reachable before the retry window ended. */
    private suspend fun restoreWithRetry(): Boolean? {
        val deadline = SystemClock.elapsedRealtime() + RESTORE_RETRY_WINDOW_MILLIS
        var backoff = RESTORE_FIRST_RETRY_MILLIS
        while (currentCoroutineContext().isActive) {
            val result = try {
                SupabaseClient.restoreSession()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
            if (result.getOrNull() == true) return true
            if (result.isSuccess) {
                TelemetryRepository.trace(TelemetryStage.PAUSED, "keeper_restore_refused")
                return false
            }
            if (!Settings.monitoringWanted) return false
            if (SystemClock.elapsedRealtime() + backoff > deadline) {
                TelemetryRepository.trace(TelemetryStage.PAUSED, "keeper_restore_timeout")
                return null
            }
            TelemetryRepository.trace(TelemetryStage.PAUSED, "keeper_restore_retry")
            withTimeoutOrNull(backoff) { restoreWake.receive() }
            backoff = (backoff * 2).coerceAtMost(RESTORE_MAX_RETRY_MILLIS)
        }
        return false
    }

    // One licence check at a time (audit M-01): the minute loop, the screen turning on and the network's return each asked
    // the server at once. The session renewal was already one at a time and the stop alert once (monitoringLive, all on the
    // main thread); the second check only repeated the request. It waits for nothing: the running one decides.
    private var checkInFlight = false

    /** One license check; false when monitoring must stop. Network hiccups ride on the lease's grace. */
    private suspend fun checkStillAllowed(): Boolean {
        if (checkInFlight) return true
        checkInFlight = true
        return try { checkLicenceOnce() } finally { checkInFlight = false }
    }

    private suspend fun checkLicenceOnce(): Boolean {
        val revalidation = try {
            SupabaseClient.revalidateLicense()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
        // Notifications switched off no longer stop monitoring (owner, 2026-11-12): the foreground keeper runs without them.
        val driverAllows = Settings.monitoringWanted && Settings.a11yDisclosureAccepted
        if (!driverAllows) {
            TelemetryRepository.trace(TelemetryStage.PAUSED, if (!Settings.monitoringWanted) "keeper_stopped_by_driver" else "keeper_disclosure_withdrawn")
            // A stop the driver chose (stop button, consent withdrawn) needs no alert.
            shutDown()
            return false
        }
        if (SupabaseClient.hasValidLicense()) {
            resumeAfterOutage()
            checkAccessibility()
            warnIfSubscriptionEnding()
            return true
        }
        // The server answered and the license is not valid: a definitive stop.
        if (revalidation.isSuccess) return stopForLicense()
        // The subscription period ended locally and the server could not be reached to confirm a
        // renewal (no coverage, session renewal failed). Pause instead of stopping: the old
        // behaviour shut monitoring down for good and a driver who drove through a dead zone lost
        // every offer until reopening the app. A still-valid subscription never reaches here,
        // because its lease stays valid for the whole paid period without a periodic re-check.
        val restored = try {
            SupabaseClient.restoreSession()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
        val answer = when {
            restored.getOrNull() == true -> true
            restored.isSuccess -> false
            else -> null
        }
        // Unreachable within the saved paid period: monitoring stays on (the tap gate reads the same period) and the
        // next minute tries again; only the end of the paid period pauses it.
        return when (KeeperLicense.unconfirmed(answer, Settings.subscriptionEndsAtMs, EngineGate.licenceNow())) {
            KeeperLicense.Action.RUN -> { resumeAfterOutage(); true }
            KeeperLicense.Action.STOP -> stopForLicense()
            KeeperLicense.Action.PAUSE -> { pauseForOutage(); true }
        }
    }

    /** Picks up profile fixes published by the administration (at most every six hours). */
    private suspend fun refreshProfiles(force: Boolean) {
        try {
            withContext(Dispatchers.IO) { ProfileRepository.refreshIfStale(force) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A failed fetch keeps the cached profiles; the next interval retries.
        }
    }

    private fun stopForLicense(): Boolean {
        TelemetryRepository.trace(TelemetryStage.PAUSED, "keeper_license_lost")
        if (monitoringLive) stoppedOnItsOwn()
        shutDown()
        return false
    }

    /** Keeps the foreground service alive with the engine gated until the license is confirmed. */
    private fun pauseForOutage() {
        if (pausedForOutage) return
        pausedForOutage = true
        Settings.isActive = false
        TelemetryRepository.trace(TelemetryStage.PAUSED, "keeper_waiting_network")
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification(resuming = true, waitingForNetwork = true))
    }

    private fun resumeAfterOutage() {
        if (!pausedForOutage) return
        pausedForOutage = false
        Settings.isActive = true
        TelemetryRepository.trace(TelemetryStage.SERVICE_CONNECTED, "keeper_resumed")
        updateNotification()
        VoiceAnnouncer.announce(VoiceKind.Status, VoiceLines.RESUMED)
    }

    /** Monitoring stopped without the driver: say why, and leave a notification that opens the app. */
    private fun stoppedOnItsOwn() {
        val cause = VoiceRules.stopCause(
            hasSavedSession = SupabaseClient.hasSavedSession(),
            serverState = SupabaseClient.subscriptionSnapshot()?.state,
        )
        monitoringLive = false
        VoiceAnnouncer.announce(VoiceKind.Problem, VoiceRules.line(cause))
        val stopText = VoiceRules.line(cause).removePrefix(if (LocaleManager.isArabic()) "توقف سبّاق. " else "Sabbaq stopped. ")
        notifyAlert(STOP_NOTIFICATION_ID, (if (LocaleManager.isArabic()) "توقفت متابعة الطلبات" else "Order monitoring stopped"), stopText)
        NotificationCenter.post(NotificationTemplates.monitoringStopped(stopText, System.currentTimeMillis()))
    }

    private var a11yMissingSinceMs = 0L
    private var a11yAlertAtMs = 0L
    private var a11yReminders = 0
    private var a11yOffAtMs = 0L
    private var overlayWasAllowed: Boolean? = null

    /** The floating button needs «display over other apps»; losing it while it is wanted is said once, when it happens. */
    private fun checkOverlay() {
        if (!Settings.floatingBubble) { overlayWasAllowed = null; return }
        val allowed = app.sabbaq.fleet.FloatingBubble.permitted(this)
        val before = overlayWasAllowed
        overlayWasAllowed = allowed
        if (!allowed && before == true) {
            val ar = LocaleManager.isArabic()
            notifyAlert(OVERLAY_NOTIFICATION_ID, if (ar) "الزر العائم توقف" else "Floating button stopped",
                if (ar) "سُحب إذن «الظهور فوق التطبيقات». افتح سبّاق لإعادته." else "The «display over other apps» permission was removed. Open Sabbaq to give it back.")
            TelemetryRepository.trace(TelemetryStage.PAUSED, "overlay_revoked")
        }
    }

    /** The engine cannot accept anything while its permission is off, or its service is dead: warn once per change. */
    private fun checkAccessibility() {
        checkOverlay()
        val enabled = isAccessibilityEnabled()
        // Time since boot: a clock set by the network does not move the reminders or the minutes off (audit A3-09).
        val nowMs = SystemClock.elapsedRealtime()
        a11yMissingSinceMs = app.sabbaq.core.engine.A11yHealth.missingSince(enabled, SabbaqA11yService.instance != null, a11yMissingSinceMs, nowMs)
        val on = enabled && !app.sabbaq.core.engine.A11yHealth.dead(a11yMissingSinceMs, nowMs)
        val before = accessibilityWasOn
        accessibilityWasOn = on
        if (!on && before != false) {
            VoiceAnnouncer.announce(VoiceKind.Problem, VoiceLines.ACCESSIBILITY_OFF)
            A11yLostAlert.show(this)
            a11yAlertAtMs = nowMs
            a11yOffAtMs = nowMs
            NotificationCenter.post(NotificationTemplates.accessibilityOff(System.currentTimeMillis()))
            // Why it went: switched off in the system (a cleaner or the driver) or left enabled but unbound (a kill).
            TelemetryRepository.trace(TelemetryStage.PAUSED, "a11y_off", detail = A11yLostAlert.offDetail(this, enabled))
            updateNotification()
        } else if (!on && Settings.monitoringWanted && A11yLostAlert.remindDue(a11yAlertAtMs, nowMs, a11yReminders)) {
            // Still off while the driver wants Sabbaq on (owner, 2026-11-22: a driver stayed 44 hours without it after
            // swiping the one alert away). Not a nag (owner: «اليس مزعجة»): two quiet reminders, after 30 minutes and then
            // 2 hours, and from then on only when an offer arrives while it is off (A11yLostAlert.offerWhileOff).
            A11yLostAlert.show(this, quiet = true)
            a11yAlertAtMs = nowMs
            a11yReminders++
        } else if (on && before == false) {
            VoiceAnnouncer.announce(VoiceKind.Problem, VoiceLines.ACCESSIBILITY_BACK)
            A11yLostAlert.cancel(this)
            if (a11yOffAtMs > 0L) TelemetryRepository.trace(TelemetryStage.PAUSED, "a11y_back", detail = "m=${(nowMs - a11yOffAtMs) / 60_000L}")
            a11yOffAtMs = 0L
            a11yReminders = 0
            updateNotification()
        }
        // A rooted phone that granted Sabbaq root gets the switch turned back on at once (A11yRestore).
        if (!enabled && Settings.monitoringWanted) A11yRestore.tryRestore(this)
    }

    /** One reminder a day before the end and one in the last hour, per subscription period. */
    private fun warnIfSubscriptionEnding() {
        val validUntil = SupabaseClient.subscriptionSnapshot()?.validUntil ?: return
        val millisLeft = validUntil.toEpochMilli() - System.currentTimeMillis()
        val level = VoiceRules.subscriptionWarningLevel(millisLeft)
        if (validUntil != subscriptionWarnedFor) {
            subscriptionWarnedFor = validUntil
            subscriptionWarnedLevel = 0
        }
        if (level > subscriptionWarnedLevel) {
            subscriptionWarnedLevel = level
            VoiceAnnouncer.announce(VoiceKind.Subscription, VoiceLines.subscriptionEnding(VoiceRules.hoursLeft(millisLeft)))
        }
    }

    /** Internet loss is announced only if it lasts, and its return only after a loss was announced. */
    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        val manager = getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val online = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                serviceScope.launch { onConnectivity(online) }
            }

            override fun onLost(network: Network) {
                // Wi-Fi going while the mobile data carries on is no outage (audit A3-09).
                val stillOnline = runCatching {
                    manager.getNetworkCapabilities(manager.activeNetwork)?.let {
                        it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    } == true
                }.getOrDefault(false)
                serviceScope.launch { onConnectivity(stillOnline) }
            }
        }
        if (runCatching { manager.registerDefaultNetworkCallback(callback) }.isSuccess) networkCallback = callback
    }

    private fun onConnectivity(online: Boolean) {
        if (online) {
            restoreWake.trySend(Unit)
            offlineAlert?.cancel()
            offlineAlert = null
            // Paused for the outage: the licence is confirmed now, not at the next minute's check (same debounce as unlock).
            if (KeeperLoop.resumeNow(online, pausedForOutage, monitoringLive)) {
                val now = SystemClock.elapsedRealtime()
                if (KeeperLicense.screenCheckDue(screenCheck?.isActive == true, screenCheckedAt, now)) {
                    screenCheckedAt = now
                    screenCheck = serviceScope.launch { if (monitoringLive) KeeperLoop.step(::loopError) { checkStillAllowed() } }
                }
            }
            if (offlineAnnounced) {
                offlineAnnounced = false
                VoiceAnnouncer.announce(VoiceKind.Connection, VoiceLines.CONNECTION_BACK)
            }
        } else if (offlineAlert?.isActive != true && !offlineAnnounced) {
            offlineAlert = serviceScope.launch {
                delay(OFFLINE_GRACE_MILLIS)
                if (monitoringLive) {
                    offlineAnnounced = true
                    VoiceAnnouncer.announce(VoiceKind.Connection, VoiceLines.CONNECTION_LOST)
                }
            }
        }
    }

    private fun isAccessibilityEnabled(): Boolean = app.sabbaq.telemetry.DeviceHealthProbe.accessibilityEnabled(this)

    private fun shutDown() {
        stoppingOnPurpose = true
        releaseWakeLock()
        Settings.isActive = false
        FloatingBubble.refresh()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    @Volatile private var screenCheck: kotlinx.coroutines.Job? = null
    @Volatile private var screenCheckedAt = 0L

    private fun registerScreenReceiver() {
        if (screenReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                // The device may have slept through the periodic check: refresh at once.
                // Not while the saved session is still being restored: that is not a lost license.
                // Unlocking sends SCREEN_ON and then USER_PRESENT: one check, not two racing ones.
                val now = SystemClock.elapsedRealtime()
                if (!KeeperLicense.screenCheckDue(screenCheck?.isActive == true, screenCheckedAt, now)) return
                screenCheckedAt = now
                screenCheck = serviceScope.launch { if (monitoringLive) checkStillAllowed() }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(receiver, filter)
        }
        screenReceiver = receiver
    }

    private fun createChannel() = createChannels(this)

    private fun updateNotification() {
        // Waiting for the network stays said while it waits (audit A3-09: any other change wrote «on» over it).
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID,
            buildNotification(resuming = pausedForOutage, waitingForNetwork = pausedForOutage))
    }

    private fun notifyAlert(id: Int, title: String, text: String) {
        createChannel()
        val notification = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(app.sabbaq.R.drawable.ic_stat_sabbaq)
            .setColor(NotificationAccent.NAVY)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        runCatching { getSystemService(NotificationManager::class.java)?.notify(id, notification) }
    }

    private fun openAppIntent() = android.app.PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        },
        android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
    )

    private fun buildNotification(resuming: Boolean, waitingForNetwork: Boolean = false, a11yOff: Boolean = accessibilityWasOn == false) = NotificationCompat.Builder(this, CHANNEL_ID)
        .setContentTitle(when {
            a11yOff -> (if (LocaleManager.isArabic()) "سبّاق متوقف: إمكانية الوصول مطفأة" else "Sabbaq stopped: accessibility is off")
            waitingForNetwork -> (if (LocaleManager.isArabic()) "سبّاق متوقف مؤقتًا" else "Sabbaq is paused")
            resuming -> (if (LocaleManager.isArabic()) "سبّاق يستأنف المتابعة…" else "Sabbaq is resuming monitoring…")
            else -> (if (LocaleManager.isArabic()) "سبّاق الطلبات مفعّل" else "Sabbaq order monitoring is on")
        })
        .setContentText(when {
            a11yOff -> (if (LocaleManager.isArabic()) "اضغط لإعادة تفعيل إمكانية الوصول لسبّاق؛ يعود القبول فورًا بعدها." else "Tap to switch Sabbaq's accessibility back on; accepting resumes at once.")
            waitingForNetwork -> (if (LocaleManager.isArabic()) "بانتظار الإنترنت لتأكيد اشتراكك؛ يعود تلقائيًا عند الاتصال." else "Waiting for the internet to confirm your subscription; it returns automatically when connected.")
            resuming -> (if (LocaleManager.isArabic()) "نتحقق من اشتراكك ونعيد المتابعة تلقائيًا." else "We are verifying your subscription and resuming monitoring automatically.")
            else -> (if (LocaleManager.isArabic()) "يراقب العروض وفق الإعدادات التي اخترتها." else "It monitors orders according to the settings you chose.")
        })
        .setSmallIcon(app.sabbaq.R.drawable.ic_stat_sabbaq)
        .setColor(NotificationAccent.NAVY)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .addAction(
            android.R.drawable.ic_media_pause,
            (if (LocaleManager.isArabic()) "إيقاف" else "Stop"),
            stopIntent(this),
        )
        .setContentIntent(if (a11yOff) A11yLostAlert.settingsIntent(this) else openAppIntent())
        .build()

    /** Swiping Sabbaq out of recents kills the service on many phones: come back shortly after. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        KeepAlive.restartWithBackoff(this)
        super.onTaskRemoved(rootIntent)
    }

    /**
     * The reference engine holds a partial wake lock while it runs (30-minute timeout, renewed
     * every minute), so a sleeping CPU never delays reading an offer. Released when monitoring stops.
     */
    private var wakeLock: PowerManager.WakeLock? = null

    private fun acquireWakeLock() {
        // One lock, renewed in place: a non-counted acquire restarts its timeout with no gap and no new object each
        // minute (audit A3-24).
        runCatching {
            val lock = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sabbaq:engine").apply { setReferenceCounted(false) }
            wakeLock = lock
            lock.acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    /** Set by every stop Sabbaq decides itself (driver, licence, refused start): no restart then. */
    private var stoppingOnPurpose = false

    override fun onDestroy() {
        val wasRunning = isRunning
        isRunning = false
        if (running?.get() === this) running = null
        releaseWakeLock()
        FloatingBubble.refresh()
        // Running and not stopped on purpose: Android or a cleaner ended it, come back with backoff.
        if (wasRunning && !stoppingOnPurpose && Settings.monitoringWanted) KeepAlive.restartWithBackoff(this)
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenReceiver = null
        networkCallback?.let { callback ->
            runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback) }
        }
        networkCallback = null
        // The driver turned it off (here, from the app or by signing out): confirm it aloud.
        if (monitoringLive && !Settings.monitoringWanted) VoiceAnnouncer.announce(VoiceKind.Status, VoiceLines.STOPPED)
        monitoringLive = false
        serviceScope.cancel()
        // Not monitoringWanted: if Android destroyed us, the sticky restart resumes monitoring.
        Settings.isActive = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "KeeperService"
        private const val CHANNEL_ID = "sabbaq_monitoring"
        /** The alerts channel, also used outside this service (PausedOfferReminder). */
        // High importance like the reference's engine_alerts; a channel's importance cannot change, so a new id.
        const val ALERT_CHANNEL_ID = "sabbaq_engine_alerts"
        private const val OLD_ALERT_CHANNEL_ID = "sabbaq_alerts"

        /** Creates the monitoring and alerts channels; safe to call any time, also without this service. */
        fun createChannels(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return
                manager.createNotificationChannel(NotificationChannel(
                    CHANNEL_ID,
                    (if (LocaleManager.isArabic()) "حالة سبّاق الطلبات" else "Sabbaq order status"),
                    NotificationManager.IMPORTANCE_LOW
                ).apply { description = (if (LocaleManager.isArabic()) "إشعار دائم يوضح أن مراقبة العروض مفعلة." else "A persistent notification showing that order monitoring is on.") })
                manager.createNotificationChannel(NotificationChannel(
                    ALERT_CHANNEL_ID,
                    (if (LocaleManager.isArabic()) "تنبيهات سبّاق" else "Sabbaq alerts"),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply { description = (if (LocaleManager.isArabic()) "تنبيه عندما تتوقف المتابعة أو يُغلق إذن تحتاجه." else "An alert when monitoring stops or a permission you need is turned off.") })
                runCatching { manager.deleteNotificationChannel(OLD_ALERT_CHANNEL_ID) }
            }
        }

        private const val NOTIFICATION_ID = 1001
        private const val STOP_NOTIFICATION_ID = 1002
        private const val OVERLAY_NOTIFICATION_ID = 1092
        private const val INBOX_SYNC_MILLIS = 5L * 60 * 1000
        private const val OFFLINE_GRACE_MILLIS = 20_000L
        private const val RESTORE_FIRST_RETRY_MILLIS = 5_000L
        private const val RESTORE_MAX_RETRY_MILLIS = 60_000L
        private const val RESTORE_RETRY_WINDOW_MILLIS = 20 * 60_000L
        private const val ACTION_STOP = "app.sabbaq.STOP_MONITORING"
        private const val WAKE_LOCK_TIMEOUT_MS = 30 * 60_000L

        /** The driver's own stop from an alert («إيقاف سبّاق»): the same path as the ongoing notification's Stop. */
        /**
         * «إيقاف سبّاق» from a notification: a broadcast to Sabbaq's own receiver, which works with the service stopped and
         * the app in the background (audit A3-09: a service start from there is refused on Android 8+ and the stop failed).
         */
        fun stopIntent(context: Context): android.app.PendingIntent = android.app.PendingIntent.getBroadcast(
            context, 2, Intent(context, app.sabbaq.receiver.StopMonitoringReceiver::class.java).setAction(ACTION_STOP),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)

        /** The stop asked of the running service (it leaves the foreground itself), or done here when none runs. */
        internal fun stopFromNotification(context: Context) {
            if (isRunning && runCatching { context.startService(Intent(context, KeeperService::class.java).setAction(ACTION_STOP)) }.isSuccess) return
            Settings.stopMonitoring("notification_stop")
            Settings.isActive = false
            KeepAlive.schedule(context)
        }

        /** True between a successful foreground start and onDestroy (the watchdog reads it). */
        @Volatile private var running: java.lang.ref.WeakReference<KeeperService>? = null

        /**
         * The app's language changed (LocaleManager.set): the ongoing notification and the channels' names are written
         * again in it now (audit F-06: they kept the old language until the service restarted).
         */
        fun languageChanged() {
            val service = running?.get() ?: return
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                runCatching { if (isRunning) { service.createChannel(); service.updateNotification() } }
            }
        }

        @Volatile var isRunning: Boolean = false
            private set

        /** The keeper wanted the location type and Android refused it (a background start); MainActivity retries. */
        @Volatile var withoutLocation: Boolean = false
            private set

        /** Starts monitoring if the driver left it on; safe to call from any context. */
        fun resumeIfWanted(context: Context): Boolean = resumeOrWhy(context) == null

        /**
         * Starts monitoring when it is wanted; null when it started, else why not ("not_wanted", "no_session",
         * "no_disclosure", "refused", "security"), so a failed start from the floating button says
         * what to do and the administration sees the cause (2026-11-12: three failed starts, then a day stopped).
         */
        fun resumeOrWhy(context: Context): String? {
            // Only what onStartCommand would accept is started, so a refused start never loops.
            if (!Settings.monitoringWanted) return "not_wanted"
            if (!SupabaseClient.hasSavedSession()) return "no_session"
            if (!Settings.a11yDisclosureAccepted) return "no_disclosure"
            val intent = Intent(context, KeeperService::class.java)
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
                else context.startService(intent)
                null
            } catch (e: IllegalStateException) {
                // Android may refuse a background start (no battery exemption): the next
                // boot, app open or sticky restart will try again.
                Log.w(TAG, "رفض النظام استئناف الخدمة الآن")
                "refused"
            } catch (e: SecurityException) {
                Log.w(TAG, "تعذر استئناف الخدمة لسبب أمني")
                "security"
            }
        }
    }
}
