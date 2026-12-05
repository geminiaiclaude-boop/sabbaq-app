package app.sabbaq.service

import app.sabbaq.fleet.FleetRepository
import app.sabbaq.fleet.FloatingBubble
import app.sabbaq.fleet.ScreenSamples
import app.sabbaq.service.zones.ExcludeZoneAlerts
import app.sabbaq.fleet.ShadowTester
import app.sabbaq.core.engine.UiNode
import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import app.sabbaq.Settings
import app.sabbaq.core.DiagnosticStage
import app.sabbaq.core.LiveAcceptProbe
import app.sabbaq.core.TelemetryStage
import app.sabbaq.core.engine.Decision
import app.sabbaq.core.engine.JeenyScreenReader
import app.sabbaq.core.engine.MissedOfferWatch
import app.sabbaq.core.engine.PartialFrame
import app.sabbaq.core.engine.RejectionInsight
import app.sabbaq.core.engine.ParsedRide
import app.sabbaq.core.engine.PendingOutcome
import app.sabbaq.core.engine.PendingRide
import app.sabbaq.core.engine.RideApp
import app.sabbaq.core.engine.RideApps
import app.sabbaq.core.engine.SnipingGate
import app.sabbaq.notifications.NotificationCenter
import app.sabbaq.service.engine.EngineHost
import app.sabbaq.service.engine.LiveNode
import app.sabbaq.stats.DecisionLogOutcome
import app.sabbaq.stats.OfferDecisionLogStore
import app.sabbaq.stats.OfferStatsStore
import app.sabbaq.telemetry.TelemetryRepository
import app.sabbaq.voice.OfferEvents
import java.math.BigDecimal

/**
 * Gates every event (consent, monitoring switch, licence) and hands Jeeny's events to
 * [EngineHost], which reads, decides and taps exactly like the reference engine
 * (engine design notes). This class only reports what the engine did.
 */
class SabbaqA11yService : AccessibilityService(), EngineHost.Listener {

    private lateinit var host: EngineHost
    /** Ride app of the offer being reported ("jeeny", "bolt", "petra"). */
    private var provider = "jeeny"
    /** Offers the driver accepted by hand after Sabbaq missed or never saw them. */
    // One watch per ride app (audit 09 P1-2): a Petra reject no longer hid a Jeeny offer the driver took by hand.
    private val missedWatches = HashMap<String, MissedOfferWatch>()
    private fun missedOffers(provider: String): MissedOfferWatch = synchronized(missedWatches) { missedWatches.getOrPut(provider) { MissedOfferWatch() } }
    /** One count per offer for seen, matched and turned down, so the three always add up (OfferLedger). */
    private val offerLedger = app.sabbaq.core.engine.OfferLedger()

    override fun onServiceConnected() {
        super.onServiceConnected()
        runCatching { OfferStatsStore.init(applicationContext) }
        runCatching { OfferDecisionLogStore.init(applicationContext) }
        app.sabbaq.security.TamperInspector.warmUp(this)
        TelemetryRepository.serviceConnected = true
        DiagnosisRepository.funnel.serviceConnected(true)
        host = EngineHost(this, { FleetRepository.effectiveConfig(Settings.engineConfig) }, ::canProcess, this)
        host.onConnected()
        instance = this
        applyTargetPackages()
        // A policy that adds a ride app's new package must reach the listened packages at once, not at the next save.
        app.sabbaq.fleet.EnginePolicyRepository.onChange = { android.os.Handler(android.os.Looper.getMainLooper()).post { if (instance === this) applyTargetPackages() } }
        LiveAcceptTest.onArmChanged = { android.os.Handler(android.os.Looper.getMainLooper()).post { if (instance === this) applyTargetPackages() } }
        TelemetryRepository.trace(TelemetryStage.SERVICE_CONNECTED, reasonCode = "ready", detail = "engine=v3")
        // A start that failed before Accessibility was on runs now (PendingStart).
        runCatching { MonitoringStarter.tryPending(this, "a11y") }
        TelemetryRepository.regionSoon()
        A11yLostAlert.cancel(this)
        // Android rebinds the accessibility service after killing the process: bring the
        // foreground service back with it when the driver left monitoring on.
        if (Settings.monitoringWanted && !KeeperService.isRunning) KeeperService.resumeIfWanted(this)
        FloatingBubble.attach(this)
    }

    /**
     * The reference engine's gate: the driver's own switch, consent and the saved subscription end date.
     * A network failure, a lost session or a process restart never stops a tap.
     */
    private fun gate(): SnipingGate.Result = EngineGate.check(this)

    /**
     * A notification accept just went out: the same offer is not tapped again from Jeeny's window (NotificationAccepts).
     * Only Jeeny's: a Bolt or Petra offer in those seconds is another app's offer (audit 09 P1-4).
     */
    private fun canProcess(): Boolean = EngineGate.open(this) &&
        !(lastRideApp == RideApp.JEENY && NotificationAccepts.holdsWindowTaps(SystemClock.elapsedRealtime()))

    /** The ride app of the last event the engine was given. */
    @Volatile private var lastRideApp: RideApp? = null

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        // Monitoring switched on or off since the service settings were fitted: refitted at once (audit 33-05).
        if (Settings.gateInputsVersion != gateSeen) runCatching { applyTargetPackages() }
        // Windows added or removed carry no package (audit 32-03): a ride app's floating offer is read from it.
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            if (::host.isInitialized && EngineGate.open(this)) runCatching { host.onWindowsChanged() }
            return
        }
        val now = SystemClock.elapsedRealtime()
        val packageName = event.packageName?.toString() ?: return
        if (packageName == applicationContext.packageName) {
            if (LiveAcceptTest.isArmed(now)) handleLiveAcceptTest(now)
            return
        }
        val rideApp = RideApps.of(packageName, Settings.engineConfig.targetApp)
        if (rideApp != null) lastRideApp = rideApp
        if (rideApp == null) {
            // A settings screen or the other ride app, watched only for the driver's check or trip mode (the separate
            // settings-package check above was this one twice, audit D-09). The other ride app the package watches for
            // trip mode reaches the package alone (audit H-08).
            if (packageName in tripPackages && ::host.isInitialized && EngineGate.open(this)) runCatching { host.onWatchedEvent(event) }
            return
        }
        record(DiagnosticStage.EVENT_RECEIVED, now)
        DiagnosisRepository.funnel.event()
        rideAppEvents++
        // The precomputed window answers an open gate; only a shut one is worked out again, for its reason.
        val gate = if (EngineGate.open(this)) null else gate().takeIf { !it.allowed }
        if (gate != null) {
            DiagnosisRepository.funnel.gateBlocked(gate.reason)
            DiagnosisRepository.refresh()
            record(DiagnosticStage.GATE_BLOCKED, now, gate.reason)
            if (gate.reason == "service_paused" && app.sabbaq.fleet.EnginePolicyRepository.policy().switches.pausedReminder) {
                runCatching { PausedOfferReminder.onBlockedEvent(this, event.source) { sampleRoot() } }
            }
            return
        }
        PausedOfferReminder.monitoringRunning()
        if (::host.isInitialized) runCatching { host.onEvent(event) }.onFailure {
            record(DiagnosticStage.TREE_REJECTED, now, it.javaClass.simpleName.lowercase().take(40), detail = app.sabbaq.ErrorWhere.of(it))
        }
    }

    private var tripPackages = emptySet<String>()
    private var setupPackages = emptySet<String>()
    private val deviceSetupLazy = lazy {
        DeviceSetupSession(this, android.os.Handler(android.os.Looper.getMainLooper()),
            onPackages = { setupPackages = it; applyTargetPackages() },
            onFinished = { step, verified, seen ->
                TelemetryRepository.trace(TelemetryStage.DEVICE_INFO, if (verified) "setup_verified" else "setup_unverified",
                    detail = ("s=" + app.sabbaq.core.engine.DeviceSetup.key(app.sabbaq.core.engine.DeviceSetup.familyOf(android.os.Build.MANUFACTURER, android.os.Build.BRAND), step) +
                        if (verified) "" else ",$seen").take(96))
                if (verified) android.widget.Toast.makeText(this, if (app.sabbaq.LocaleManager.isArabic()) "تم التأكد من الإعداد ✓" else "Setting confirmed ✓", android.widget.Toast.LENGTH_SHORT).show()
            })
    }

    /** The driver started a check from Sabbaq; the settings screen opens next. */
    private val deviceSetup by deviceSetupLazy
    fun beginDeviceSetupCheck(step: app.sabbaq.core.engine.DeviceSetup.Step) = deviceSetup.start(step)

    override fun onMainThreadLate(lagMs: Long, spans: String) {
        TelemetryRepository.trace(TelemetryStage.DEVICE_INFO, "main_thread_late",
            detail = ("lag=$lagMs," + spans.replace('/', '-')).take(96), provider = provider)
    }

    /** When Android last cancelled a tap's stroke (audit 32-01). */
    @Volatile private var gestureCancelledAtMs = 0L

    /** A cancelled stroke: counted; if the tap then does not confirm, the decision log names this as why. */
    override fun onGestureCancelled() {
        gestureCancelledAtMs = SystemClock.elapsedRealtime()
        TelemetryRepository.trace(TelemetryStage.ACCEPT_DISPATCHED, "gesture_cancelled", provider = provider)
    }

    override fun onTouchOccluded() {
        TelemetryRepository.trace(TelemetryStage.ACCEPT_DISPATCHED, "occluded_by_upper_window", provider = provider)
    }

    /**
     * The cause for an unconfirmed tap, from the screen now (audit 31-11, Gemini 279 #247): a stroke Android cancelled,
     * the ride app saying the offer went (audit 33-22), another window over the ride app, the button still there (the
     * tap did nothing) or gone with the card still up, or the card gone.
     */
    private fun unconfirmedCause(p: PendingRide, stillVisible: Boolean): String {
        val fallback = if (stillVisible) app.sabbaq.core.engine.UnconfirmedCause.CLICK_NO_OP else app.sabbaq.core.engine.UnconfirmedCause.OFFER_DISAPPEARED
        return runCatching {
            val root = sampleRoot()
            val policy = app.sabbaq.fleet.EnginePolicyRepository.policy()
            app.sabbaq.core.engine.UnconfirmedCause.of(stillVisible, gestureCancelledAtMs != 0L && gestureCancelledAtMs >= p.clickedAtMs,
                root?.let { LiveNode(it) }, RideApps.isListed(root?.packageName?.toString()), policy)
        }.getOrDefault(fallback)
    }

    override fun onTripModePackages(packages: Set<String>) {
        tripPackages = packages
        applyTargetPackages()
    }

    override fun onDirectionsMissing(app: app.sabbaq.core.engine.RideApp, screen: app.sabbaq.core.engine.UiNode) {
        val name = app.name.lowercase()
        TelemetryRepository.trace(TelemetryStage.ACCEPT_LEARNED, "no_directions", provider = name)
        ScreenSamples.capture(name, (screen as? LiveNode)?.packageName, "no_directions", screen)
        // No «directions» button to tap: the maps app opened on the accepted destination by its text (geo:), once a ride,
        // when the driver chose «open the map after the accept» (Gemini 279 #272).
        val dest = lastAcceptedDestination
        if (Settings.engineConfig.autoOpenMaps && !dest.isNullOrBlank() && geoOpenedFor != dest) {
            geoOpenedFor = dest
            runCatching {
                startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("geo:0,0?q=" + android.net.Uri.encode(dest)))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onSuccess { TelemetryRepository.trace(TelemetryStage.ACCEPT_LEARNED, "directions_geo", provider = name) }
        }
    }

    /** The last accepted ride's destination as the card showed it, and the one the maps app was opened on. */
    @Volatile private var lastAcceptedDestination: String? = null
    @Volatile private var geoOpenedFor: String? = null
    /** Trip screens over time, for when a trip ends (Gemini 279 #272); the app whose offers trip mode stopped. */
    private val tripLife = app.sabbaq.core.engine.TripLifecycle()
    @Volatile private var tripOffline: Pair<app.sabbaq.core.engine.RideApp, Long>? = null

    /** A ride-app screen that is no trip: a trip that just ended tells the driver to turn the other app back on. */
    private fun notTripScreen() {
        val now = SystemClock.elapsedRealtime()
        if (!synchronized(tripLife) { tripLife.otherScreen(now) }) return
        TelemetryRepository.trace(TelemetryStage.PAUSED, "trip_ended")
        val (other, at) = tripOffline ?: return
        tripOffline = null
        if (now - at > 4 * 60 * 60_000L) return
        // The driver's option: back online by Sabbaq itself; otherwise, or when that app's «go online» is unknown, told.
        if (::host.isInitialized && runCatching { host.rearmTripApp(other) }.getOrDefault(false)) return
        runCatching { TripModeNotice.showEnded(this, other) }
    }

    override fun onTripRearmed(other: app.sabbaq.core.engine.RideApp, online: Boolean) {
        val name = other.name.lowercase()
        TelemetryRepository.trace(TelemetryStage.PAUSED, if (online) "trip_rearm:${name}_on" else "trip_rearm:${name}_failed", provider = name)
        if (!online) runCatching { TripModeNotice.showEnded(this, other) }
    }

    override fun onTripModeFinished(other: app.sabbaq.core.engine.RideApp, offline: Boolean, stuck: app.sabbaq.core.engine.UiNode?) {
        if (offline) tripOffline = other to SystemClock.elapsedRealtime()
        val name = other.name.lowercase()
        if (stuck != null) ScreenSamples.capture(name, (stuck as? LiveNode)?.packageName, "trip_mode_stuck", stuck)
        TelemetryRepository.trace(TelemetryStage.PAUSED, if (offline) "trip_mode:${name}_off" else "trip_mode:${name}_failed", provider = name)
        runCatching { TripModeNotice.show(this, other, offline) }
    }

    /** Called on the main thread after the driver saves settings. */
    fun onConfigSaved() {
        applyTargetPackages()
        TelemetryRepository.conditionsNow()
        TelemetryRepository.regionSoon()
        if (::host.isInitialized) host.onConfigSaved()
    }

    /** Ride-app events this service was given, for the deafness check (A11yLiveness, audit 31-01). */
    @Volatile var rideAppEvents = 0L
        private set

    /**
     * The front window for the deafness check: whether it is a listed ride app's and a fingerprint of its first
     * [app.sabbaq.core.engine.A11yLiveness.FINGERPRINT_NODES] nodes (texts, descriptions and sizes). On the main thread,
     * once a minute from the keeper; an unreadable window answers «not in front», so it never counts as deaf.
     */
    fun livenessProbe(): app.sabbaq.core.engine.A11yLiveness.Probe {
        val none = app.sabbaq.core.engine.A11yLiveness.Probe(false, 0L)
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return none
        val pkg = root.packageName?.toString()
        if (!RideApps.isListed(pkg) || RideApps.of(pkg, Settings.engineConfig.targetApp) == null) return none
        val parts = ArrayList<String>()
        val queue = ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
        queue.add(root)
        val rect = android.graphics.Rect()
        while (queue.isNotEmpty() && parts.size < app.sabbaq.core.engine.A11yLiveness.FINGERPRINT_NODES) {
            val n = queue.removeFirst()
            n.getBoundsInScreen(rect)
            parts.add("${n.text ?: ""}|${n.contentDescription ?: ""}|${rect.width()}x${rect.height()}@${rect.left},${rect.top}")
            for (i in 0 until n.childCount) runCatching { n.getChild(i) }.getOrNull()?.let(queue::add)
        }
        return app.sabbaq.core.engine.A11yLiveness.Probe(true, app.sabbaq.core.engine.A11yLiveness.fingerprint(parts))
    }

    /**
     * Re-registers the listener: Android re-reads the service's settings when they are set, which is how a deaf service
     * starts hearing again without the driver. The package list is cleared and set back so the system sees a change.
     */
    fun reapplyServiceInfo() {
        val info = serviceInfo ?: return
        val wanted = info.packageNames
        info.packageNames = null
        runCatching { serviceInfo = info }
        info.packageNames = wanted
        runCatching { serviceInfo = info }
    }

    /** The reference engine's `applyTargetAppRouting`: listen only to the ride apps the driver chose (and Sabbaq's own test card). */
    private fun applyTargetPackages() {
        val info = serviceInfo ?: return
        // Sabbaq's own window only while the live accept test waits for it (audit A3-23: every tap and scroll inside
        // Sabbaq reached this service for nothing).
        val own = if (LiveAcceptTest.isArmed()) listOf(applicationContext.packageName) else emptyList()
        val wanted = (RideApps.packages(Settings.engineConfig.targetApp, applicationContext.packageName).toList()
            .filter { it != applicationContext.packageName } + own + tripPackages + setupPackages).distinct().toTypedArray()
        // Monitoring off and nothing else listening (audit 33-05): events come at most every 250 ms, enough for the
        // «وصلك عرض وسبّاق متوقف» reminder and the missed-offer watch, and back to at once when monitoring starts.
        val idle = !Settings.monitoringWanted && own.isEmpty() && tripPackages.isEmpty() && setupPackages.isEmpty()
        val timeout = if (idle) IDLE_NOTIFICATION_TIMEOUT_MS else 0L
        gateSeen = Settings.gateInputsVersion
        if (info.packageNames?.contentEquals(wanted) == true && info.notificationTimeout == timeout) return
        info.packageNames = wanted
        info.notificationTimeout = timeout
        runCatching { serviceInfo = info }
    }

    /** The gate inputs' version the service settings were last fitted to (monitoring on or off). */
    @Volatile private var gateSeen = -1

    override fun onOffer(ride: ParsedRide, source: String) {
        val now = SystemClock.elapsedRealtime()
        // The driver's one-shot look at this screen (audit 32-10), off the accept path.
        if (NextOfferInspector.armed.value) runCatching { NextOfferInspector.onOffer(sampleRoot(), now) }
        provider = ride.provider
        // Offers whose minutes did not come from a number on screen are counted apart (policy "reading").
        val minutesTag = when (ride.minutesSource) { "unknown", "fixed", "phrase" -> ",min=" + ride.minutesSource; else -> "" }
        record(DiagnosticStage.OFFER_DETECTED, now, if (ride.price == null) "price_missing" else "complete",
            detail = "src=$source,n=${ride.nodesVisited}$minutesTag")
        missedOffers(ride.provider).offerSeen(now)
        // OFFER_DETECTED above is per screen read (about ten per offer); "new_offer" counts each offer once (0024).
        if (offerLedger.seen(ride, now, ::offerClosed)) offerCounted(ride.provider)
    }

    /** A new offer of the ledger: seen once, here and on the driver's own counter. */
    private fun offerCounted(provider: String) {
        TelemetryRepository.trace(TelemetryStage.OFFER_DETECTED, "new_offer", provider = provider)
        runCatching { OfferStatsStore.recordVisibleCounted() }
        // The diagnosis counts the ledger's offers too (audit 09 P1-2): its own key held the accept button's place, so
        // every frame of a sliding card was another offer there.
        runCatching { DiagnosisRepository.funnel.offer() }
    }

    /** An offer closed: turned down and never matched, it counts as turned down once, with its first reason. */
    private fun offerClosed(closed: app.sabbaq.core.engine.OfferLedger.Closed) {
        if (closed.decision != app.sabbaq.core.engine.OfferLedger.Decision.REJECTED) return
        TelemetryRepository.trace(TelemetryStage.REJECTED, closed.rejectTelemetry ?: closed.rejectReason, provider = closed.provider)
        closed.rejectReason?.let { reason -> runCatching { OfferStatsStore.recordRejectedCounted(reason) } }
    }

    override fun onRejected(ride: ParsedRide, decision: Decision, firstTime: Boolean) {
        if (!firstTime) return
        // The driver's own choice to clear a turned-down card (audit 33-23): off unless switched on, guarded throughout.
        runCatching {
            val cfg = FleetRepository.effectiveConfig(Settings.engineConfig)
            app.sabbaq.service.engine.AutoDeclineExecutor.onRejected(ride, decision, cfg, { EngineGate.open(this) }) { what ->
                TelemetryRepository.trace(TelemetryStage.REJECTED, what, provider = ride.provider)
            }
        }
        DiagnosisRepository.funnel.rejected(decision.reason ?: "rejected")
        DiagnosisRepository.refresh()
        val now = SystemClock.elapsedRealtime()
        val reason = decision.reason.orEmpty()
        // The config the decision was made with (audit F-05): the driver's merged with the fleet's policy and zones.
        val config = FleetRepository.effectiveConfig(Settings.engineConfig)
        // The server gets the side and distance from the limit and the fare's source, never a value (RejectionInsight).
        // Counted when the offer closes without a match (OfferLedger); the diagnosis sees it now.
        record(DiagnosticStage.REJECTED, now, decision.reason?.take(40), telemetry = false)
        if (offerLedger.rejected(ride, reason, RejectionInsight.telemetryReason(reason, ride, config), now, ::offerClosed)) offerCounted(ride.provider)
        missedOffers(ride.provider).rejected(now)
        provider = ride.provider
        val note = RejectionInsight.localNote(reason, ride, config, app.sabbaq.LocaleManager.isArabic())
        runCatching { OfferDecisionLogStore.recordDecision(fingerprint(ride), ride.provider, reason, note, ride.price, ride.minutes, ride.destination, ride.pickup) }
        if (reason.startsWith("failed_")) {
            val kind = if ("price" in reason) "price" else "time"
            val read = "p=${ride.price?.let { if (it % 1.0 == 0.0) it.toLong().toString() else String.format(java.util.Locale.ROOT, "%.2f", it) } ?: "-"},m=${ride.minutes ?: "-"},s=${ride.priceSource.ifEmpty { "na" }}"
            // The server keeps sample text under 7 digits: keep the fare alone when both would pass it.
            val safe = if (read.count { it.isDigit() } >= 7) read.substringBefore(",m=") + ",s=" + ride.priceSource.ifEmpty { "na" } else read
            sampleRoot()?.let { root ->
                ScreenSamples.captureRejected(provider, root.packageName?.toString(), kind, LiveNode(root), safe)
            }
        }
    }

    override fun onTap(ride: ParsedRide, decision: Decision, pending: PendingRide, method: String, latencyMs: Long, ladder: String?) {
        val now = SystemClock.elapsedRealtime()
        missedOffers(ride.provider).tapped(now)
        provider = ride.provider
        // The driver's live speed (audit 33-06): a tap that went out, from the offer read to it.
        if (!method.startsWith("not_dispatched")) CoexistenceAdvisor.speed.add(latencyMs)
        if (method.startsWith("not_dispatched")) {
            DiagnosisRepository.funnel.notDispatched(method.substringAfter(':', "unknown"))
            sampleActiveWindow("not_sent_" + method.substringAfter(':', "unknown"))
        } else {
            tapSent(now)
        }
        lastTapSignature = acceptSignature(ride)
        lastTapMs = latencyMs
        DiagnosisRepository.refresh()
        // A tap that was not sent decides the same offer again: the offer is matched once, by the tap that goes out.
        if (!method.startsWith("not_dispatched")) {
            val match = offerLedger.matched(ride, now, ::offerClosed)
            if (match.new) offerCounted(ride.provider)
            if (match.first) {
                TelemetryRepository.trace(TelemetryStage.DECISION_ACCEPTED, "rules_passed", provider = provider)
                runCatching { OfferStatsStore.recordMatchedCounted() }
            }
        }
        record(DiagnosticStage.CLICK_PATH, now, method, detail = ladder, latencyMs = latencyMs.coerceAtLeast(0))
        // A click the card refused or held: the screen as it is at that instant, not 6 s later (ScreenSamples), once the
        // tap and its retries are on their way.
        if (ladder != null && (ladder.startsWith("a=no") || ladder.startsWith("a=late"))) {
            android.os.Handler(mainLooper).post { sampleActiveWindow("tap_refused") }
        }
        runCatching { OfferDecisionLogStore.recordDecision(fingerprint(ride), provider, "", price = ride.price, minutes = ride.minutes, destination = ride.destination, pickup = ride.pickup) }
        if (!method.startsWith("not_dispatched")) logTapSent(method)
    }

    /** A tap reached the ride app: only then does the funnel count a tap and the status show a click. */
    private fun tapSent(now: Long) {
        lastA11yTapAt = now
        DiagnosisRepository.funnel.tapped()
    }

    private fun logTapSent(method: String) {
        runCatching {
            OfferDecisionLogStore.recordOutcome(provider,
                if (method == "gesture" || method == "turbo" || method == "root") DecisionLogOutcome.GESTURE_CLICK_SENT else DecisionLogOutcome.SEMANTIC_CLICK_SENT)
        }
    }

    override fun onClickRetried(pending: PendingRide, method: String, first: Boolean) {
        // Not CLICK_RESULT: the server counts those as taps, one for each decided offer.
        TelemetryRepository.trace(TelemetryStage.ACCEPT_DISPATCHED, "click_retry_$method", provider = pending.provider)
        // The decided tap reached nothing and this one is the first that was sent (PostClickRetry.afterTap).
        if (first) {
            provider = pending.provider
            tapSent(SystemClock.elapsedRealtime())
            DiagnosisRepository.refresh()
            logTapSent(method)
        }
    }

    override fun onPendingOutcome(outcome: PendingOutcome) {
        val now = SystemClock.elapsedRealtime()
        val p = outcome.pending
        provider = p.provider
        when (outcome) {
            is PendingOutcome.Confirmed -> {
                DiagnosisRepository.funnel.confirmed()
                // The first accept and each milestone are celebrated, later, never over the ride app.
                runCatching { app.sabbaq.celebrate.CelebrationCenter.acceptConfirmed(lastTapMs.takeIf { it > 0 }) }
                // One aggregation key per signature, so two signatures never merge their counts.
                lastTapSignature?.let {
                    TelemetryRepository.trace(TelemetryStage.ACCEPT_LEARNED, "confirmed:" + Integer.toHexString(it.hashCode()), detail = it, provider = provider)
                }
                lastTapSignature = null
                if (p.tapX > 0 && p.tapY > 0) { Settings.lastConfirmedTapX = p.tapX; Settings.lastConfirmedTapY = p.tapY }
                record(DiagnosticStage.CONFIRMATION_CONFIRMED, now, if (outcome.late) app.sabbaq.core.engine.OfferFlow.LATE_TRIP_CONFIRMED else "post_click_confirmed")
                runCatching { OfferDecisionLogStore.recordOutcome(provider, DecisionLogOutcome.ACCEPTED_CONFIRMED) }
                runCatching { app.sabbaq.stats.WinLedger.confirmed(this, p.reportPrice, (p.clickedAtMs - p.detectedAtMs).takeIf { it >= 0 }, provider) }
                val fare = p.reportPrice?.let { BigDecimal.valueOf(it) }
                // The distance the card printed is said with the fare (audit 33-12), not left out.
                val km = p.pickupKm?.let { BigDecimal.valueOf(it) }
                runCatching { NotificationCenter.postAcceptedRide(fare, km, provider) }
                lastAcceptedDestination = p.reportDestination
                OfferEvents.accepted(fare, km, provider, p.reportDestination)
                // A late confirmation already had its zone check when the tap was declared disappeared.
                if (!outcome.late) ExcludeZoneAlerts.onAccepted(this, p.reportDestination)
            }
            is PendingOutcome.NewOfferAppeared -> {
                DiagnosisRepository.funnel.unconfirmed("new_offer_appeared")
                record(DiagnosticStage.CONFIRMATION_TIMEOUT, now, "new_offer_appeared")
                runCatching { OfferDecisionLogStore.recordOutcome(provider, DecisionLogOutcome.CONFIRMATION_TIMEOUT, "new_offer_appeared") }
            }
            is PendingOutcome.ConfirmationTimeout -> {
                DiagnosisRepository.funnel.unconfirmed("confirmation_timeout")
                sampleActiveWindow("confirmation_timeout", confirmation = true)
                record(DiagnosticStage.CONFIRMATION_TIMEOUT, now, "confirmation_timeout")
                runCatching { OfferDecisionLogStore.recordOutcome(provider, DecisionLogOutcome.CONFIRMATION_TIMEOUT, unconfirmedCause(p, stillVisible = true)) }
            }
            is PendingOutcome.Disappeared -> {
                DiagnosisRepository.funnel.unconfirmed("offer_disappeared")
                sampleActiveWindow("offer_disappeared", confirmation = true)
                record(DiagnosticStage.CONFIRMATION_TIMEOUT, now, "offer_disappeared_after_click")
                runCatching { OfferDecisionLogStore.recordOutcome(provider, DecisionLogOutcome.CONFIRMATION_TIMEOUT, unconfirmedCause(p, stillVisible = false)) }
                // The reference treats a vanished offer like an accept for this check: it was most likely taken.
                ExcludeZoneAlerts.onAccepted(this, p.reportDestination)
            }
        }
    }

    override fun onIdle(reason: String) {
        // A trip means the offer card is gone: every open offer closes now; otherwise the ones past their window.
        offerLedger.flush(SystemClock.elapsedRealtime(), all = reason == "active_ride", closed = ::offerClosed)
        if (reason == "no_offer") { notTripScreen(); return }
        if (reason == "active_ride") {
            DiagnosisRepository.funnel.activeRide()
            val tripApp = lastRideApp?.name?.lowercase() ?: provider
            missedOffers(tripApp).tripScreen(SystemClock.elapsedRealtime())?.takeIf { app.sabbaq.fleet.EnginePolicyRepository.policy().switches.missedOfferWatch }?.let { missed ->
                // A trip the driver began by hand: the offer before it is what the reader must learn.
                TelemetryRepository.trace(TelemetryStage.OFFER_NOT_PARSED, missed.reason, detail = missed.detail, provider = tripApp)
                if (!missed.reason.endsWith(":unseen")) ScreenSamples.sendManualAccept(MissedOfferWatch.WINDOW_MS)
                // An offer no window showed (locked screen, another app in front) is accepted from Jeeny's notification
                // only with notification access: without it the driver is told at once what takes it next time.
                if (missed.reason.endsWith(":no_window") || missed.reason.endsWith(":unseen")) NotificationAccess.remindAfterLoss(this)
            }
        }
        if (reason in HELD_REASONS) DiagnosisRepository.funnel.held(reason)
        record(DiagnosticStage.STALE, SystemClock.elapsedRealtime(), reason)
    }

    /** When a trip screen was last read (elapsed realtime): a notification accept sent then has no new trip to prove it. */
    @Volatile private var lastTripScreenAt = 0L

    override fun onTripScreen(app: RideApp?) {
        synchronized(tripLife) { tripLife.tripScreen(SystemClock.elapsedRealtime()) }
        if (app == RideApp.JEENY) lastTripScreenAt = SystemClock.elapsedRealtime()
        // The trip that proves an accept sent from the offer's notification: Jeeny's, and new (NotificationAccepts).
        NotificationAccepts.tripScreen(app)
    }

    /** When this pipeline last sent a tap (elapsed realtime): the notification path leaves that offer alone. */
    @Volatile private var lastA11yTapAt = 0L

    private fun rideWindowShowing(): Boolean = ::host.isInitialized && host.rideWindowInFront()
    private fun windowBusy(): Boolean = ::host.isInitialized && host.windowPipelineBusy()

    private fun sampleRoot(confirmation: Boolean = false): android.view.accessibility.AccessibilityNodeInfo? =
        if (::host.isInitialized) host.sampleRoot(confirmation) else runCatching { rootInActiveWindow }.getOrNull()


    /** How the last tapped offer was found; reported once Android confirms the accept. */
    private var lastTapSignature: String? = null
    /** The last tap's time from the offer on screen (the first accept's proof, Gemini 279 #40). */
    @Volatile private var lastTapMs = 0L

    private fun acceptSignature(ride: ParsedRide): String {
        val id = ride.acceptViewId.orEmpty().substringAfter(":id/").lowercase()
            .filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }
            .replace(FORBIDDEN_DETAIL, "x").take(32).ifEmpty { "none" }
        return "aw=${ride.acceptWord},vid=$id,n=${ride.nodesVisited.coerceIn(0, 9999)}"
    }

    /**
     * Redacted structure of the ride-app window now on screen (ScreenSamples decides whether it is due): the window the
     * cycle reads (EngineHost.sampleRoot), which over the lock screen or another app is not the active one.
     */
    private fun sampleActiveWindow(reason: String, confirmation: Boolean = false) {
        val root = sampleRoot(confirmation) ?: return
        val pkg = root.packageName?.toString()
        ScreenSamples.capture(providerOf(pkg), pkg, reason, LiveNode(root))
    }

    /**
     * The ride app of [packageName], else the last offer's: with two apps watched, the last offer's app is not the
     * screen's (audit A3-16: a Jeeny miss was filed under Petra).
     */
    private fun providerOf(packageName: String?): String =
        RideApps.of(packageName, app.sabbaq.core.engine.TargetApp.BOTH)?.name?.lowercase() ?: provider

    override fun onReadMiss(kind: String, readReason: String, detail: String?, screen: UiNode?, packageName: String?) {
        val now = SystemClock.elapsedRealtime()
        val weak = runCatching { FleetRepository.effectiveConfig(Settings.engineConfig).policy.decision.weakAcceptNotOffer }.getOrDefault(true)
        val reason = if (PartialFrame.notAnOffer(readReason, detail, weak)) "not_offer_screen" else readReason
        if (kind == "failed") {
            DiagnosisRepository.funnel.readFailed(reason)
            // A trip right after a read that found no window is an offer shown where no read reached it (MissedOfferWatch).
            missedOffers(providerOf(packageName)).failed(now)
            // A window not read is a failure only where an offer could be: during a trip or with another app in front it
            // is the state of the phone, recorded as such (owner 2026-12-04: 4,483 of 4,570 such rows in 14 days were a
            // trip, a read just after, or no offer around, and every statistic counted them as failures). An offer lost
            // that way is still reported by the missed-offer watch above (manual_accept:no_window).
            when {
                DiagnosisRepository.funnel.onTrip() -> record(DiagnosticStage.STALE, now, "trip_screen.no_window")
                reason == "other_app" -> record(DiagnosticStage.STALE, now, "other_app_front")
                else -> record(DiagnosticStage.ROOT_UNAVAILABLE, now, reason)
            }
        } else {
            val partial = PartialFrame.worthRereading(reason, detail)
            val onTrip = DiagnosisRepository.funnel.readMiss(reason, partialOffer = partial)
            if (!onTrip) {
                // Only an offer seen in part counts as a missed offer; a wallet or map screen does not.
                missedOffers(providerOf(packageName)).screen(now, if (partial) reason else "not_offer_screen", detail)
                if (partial) ScreenSamples.remember(providerOf(packageName), packageName, reason, screen)
            }
            // A plain map or menu screen is normal; only half-read offers go to telemetry.
            when {
                onTrip -> record(DiagnosticStage.STALE, now, "trip_screen", detail = detail)
                reason != "not_offer_screen" -> record(DiagnosticStage.OFFER_NOT_PARSED, now, reason, detail = detail)
            }
            if (!onTrip && ScreenSamples.eligibleMiss(reason)) {
                ScreenSamples.capture(providerOf(packageName), packageName, "miss_$reason", screen)
                ShadowTester.test(providerOf(packageName), reason, screen, resources.displayMetrics.heightPixels)
            }
            // A trip or non-offer screen tells which shadow word would read it as an offer (audit 11 UPG-04), in every ride app.
            if (onTrip || reason == "not_offer_screen") {
                ShadowTester.testNotOffer(providerOf(packageName), screen, resources.displayMetrics.heightPixels)
            }
        }
        DiagnosisRepository.refresh()
    }

    /**
     * The live acceptance test: Sabbaq's own mock card goes through the same reader, with the reading rules in effect
     * (shared words and engine policy), and the same tap ladder as a Jeeny offer. It checks the path, not the offer:
     * the driver's conditions do not apply to the mock card, or a fare limit above its fare ended the test as a tap
     * the system refused.
     */
    private fun handleLiveAcceptTest(now: Long) {
        LiveAcceptTest.reach(LiveAcceptProbe.Step.EVENT, now)
        val root = rootInActiveWindow ?: return
        val live = LiveNode(root)
        LiveAcceptTest.reach(LiveAcceptProbe.Step.READ)
        if (hasText(live, LiveAcceptProbe.CONFIRM_LABEL)) {
            LiveAcceptTest.reach(LiveAcceptProbe.Step.CONFIRMED)
            return
        }
        val config = FleetRepository.effectiveConfig(Settings.engineConfig)
        val ride = JeenyScreenReader(config) { SystemClock.uptimeMillis() }.read(live, resources.displayMetrics.heightPixels) ?: return
        LiveAcceptTest.reach(LiveAcceptProbe.Step.PARSED)
        val accept = ride.acceptNode ?: return
        LiveAcceptTest.reach(LiveAcceptProbe.Step.ACCEPT_FOUND)
        if (LiveAcceptTest.hasDispatched() || !::host.isInitialized) return
        val method = host.clickLadder(accept)
        LiveAcceptTest.ladder(host.lastLadderDetail())
        when (method) {
            "semantic", "semantic_refreshed", "parent" -> LiveAcceptTest.reach(LiveAcceptProbe.Step.DISPATCHED, method = LiveAcceptProbe.Method.SEMANTIC)
            "gesture" -> LiveAcceptTest.reach(LiveAcceptProbe.Step.DISPATCHED, method = LiveAcceptProbe.Method.GESTURE)
            else -> LiveAcceptTest.refuseDispatch()
        }
    }

    private fun hasText(node: LiveNode, label: String): Boolean {
        val queue = ArrayDeque<app.sabbaq.core.engine.UiNode>()
        queue.addLast(node)
        var visited = 0
        while (queue.isNotEmpty() && visited < 400) {
            val n = queue.removeFirst()
            visited++
            if (n.text?.contains(label) == true || n.description?.contains(label) == true) return true
            for (i in 0 until n.childCount) n.child(i)?.let(queue::addLast)
        }
        return false
    }

    private fun fingerprint(ride: ParsedRide): String =
        "${ride.price}|${ride.minutes}|${ride.destination.orEmpty()}|${ride.clickX},${ride.clickY}"

    override fun onInterrupt() {
        TelemetryRepository.trace(TelemetryStage.SERVICE_INTERRUPTED, "interrupted")
    }

    private fun record(stage: DiagnosticStage, nowMs: Long, reason: String? = null, detail: String? = null, latencyMs: Long? = null,
                       telemetryReason: String? = reason, telemetry: Boolean = true) {
        val telemetryStage = when (stage) {
            DiagnosticStage.EVENT_RECEIVED -> TelemetryStage.EVENT_RECEIVED
            DiagnosticStage.PACKAGE_SEEN -> TelemetryStage.PACKAGE_SEEN
            DiagnosticStage.SIGNAL_FOUND -> TelemetryStage.SIGNAL_FOUND
            DiagnosticStage.SIGNAL_MISS -> TelemetryStage.SIGNAL_MISS
            DiagnosticStage.FRAME_INCOMPLETE -> TelemetryStage.FRAME_INCOMPLETE
            DiagnosticStage.FARE_MISSING, DiagnosticStage.OFFER_DETECTED -> TelemetryStage.OFFER_DETECTED
            DiagnosticStage.OFFER_NOT_PARSED -> TelemetryStage.OFFER_NOT_PARSED
            DiagnosticStage.REJECTED -> TelemetryStage.REJECTED
            DiagnosticStage.ACCEPT_NODE_FOUND -> TelemetryStage.ACCEPT_NODE
            DiagnosticStage.CLICK_PATH -> TelemetryStage.CLICK_RESULT
            DiagnosticStage.CONFIRMATION_CONFIRMED -> TelemetryStage.CONFIRMATION_CONFIRMED
            DiagnosticStage.CONFIRMATION_TIMEOUT -> TelemetryStage.CONFIRMATION_TIMEOUT
            DiagnosticStage.STALE -> TelemetryStage.STALE
            DiagnosticStage.WATCHDOG -> TelemetryStage.PAUSED
            DiagnosticStage.GATE_BLOCKED -> TelemetryStage.GATE_BLOCKED
            DiagnosticStage.ROOT_UNAVAILABLE -> TelemetryStage.ROOT_UNAVAILABLE
            DiagnosticStage.TREE_REJECTED -> TelemetryStage.TREE_REJECTED
        }
        if (telemetry) TelemetryRepository.trace(telemetryStage, reasonCode = telemetryReason, detail = detail, provider = provider, latencyMs = latencyMs)
    }

    private var excludeWarning: android.view.View? = null
    private var toneGenerator: android.media.ToneGenerator? = null

    /**
     * The reference's exclude-zone card over the ride app: title, the ride's destination, «إغلاق»;
     * centred, at most 340 dp wide, gone after 15 s, with a 1.2 s alarm tone at full alarm volume
     * (the alarm volume is restored after 1.4 s).
     */
    /** The warning's own handler: its timers end with the service (audit A3-16). */
    private val warningHandler = android.os.Handler(android.os.Looper.getMainLooper())

    fun showExcludeZoneWarning(title: String, text: String) {
        val main = warningHandler
        main.post {
            runCatching {
                removeExcludeWarning()
                val ar = app.sabbaq.LocaleManager.isArabic()
                val density = resources.displayMetrics.density
                fun dp(v: Int) = (v * density).toInt()
                val card = android.widget.LinearLayout(this).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    layoutDirection = if (ar) android.view.View.LAYOUT_DIRECTION_RTL else android.view.View.LAYOUT_DIRECTION_LTR
                    setPadding(dp(20), dp(16), dp(20), dp(12))
                    background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(0xF5B3261E.toInt()) }
                    elevation = dp(8).toFloat()
                    addView(android.widget.TextView(context).apply {
                        this.text = title; setTextColor(android.graphics.Color.WHITE); textSize = 18f; typeface = android.graphics.Typeface.DEFAULT_BOLD
                    })
                    addView(android.widget.TextView(context).apply {
                        this.text = text; setTextColor(android.graphics.Color.WHITE); textSize = 15f; setPadding(0, dp(8), 0, dp(8))
                    })
                    addView(android.widget.Button(context).apply {
                        this.text = if (ar) "إغلاق" else "Dismiss"
                        setOnClickListener { removeExcludeWarning() }
                    })
                }
                val width = minOf(resources.displayMetrics.widthPixels - dp(48), dp(340))
                val lp = android.view.WindowManager.LayoutParams(width, android.view.WindowManager.LayoutParams.WRAP_CONTENT,
                    android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, android.graphics.PixelFormat.TRANSLUCENT,
                ).apply { gravity = android.view.Gravity.CENTER }
                (getSystemService(WINDOW_SERVICE) as android.view.WindowManager).addView(card, lp)
                excludeWarning = card
                main.postDelayed({ if (excludeWarning === card) removeExcludeWarning() }, 15_000L)
                playExcludeWarningTone(main)
            }
        }
    }

    private fun removeExcludeWarning() {
        val view = excludeWarning ?: return
        excludeWarning = null
        runCatching { (getSystemService(WINDOW_SERVICE) as android.view.WindowManager).removeView(view) }
    }

    private fun playExcludeWarningTone(main: android.os.Handler) {
        val stream = android.media.AudioManager.STREAM_ALARM
        AlarmBoost.raise(this, "zone_warning")
        runCatching {
            val tone = toneGenerator ?: android.media.ToneGenerator(stream, 100).also { toneGenerator = it }
            tone.startTone(EXCLUDE_TONE, 1_200)
        }
        main.postDelayed({ AlarmBoost.release(this, "zone_warning") }, 1_400L)
    }

    override fun onDestroy() {
        offerLedger.flush(SystemClock.elapsedRealtime(), all = true, closed = ::offerClosed)
        // Stopped only if it ever started: no session made just to be stopped (audit A3-15).
        if (deviceSetupLazy.isInitialized()) deviceSetup.stop()
        removeExcludeWarning()
        warningHandler.removeCallbacksAndMessages(null)
        // The warning's own hold ends with its timers; an accept tone playing now keeps its own.
        AlarmBoost.releaseAll(this, "zone_warning")
        runCatching { toneGenerator?.release() }
        toneGenerator = null
        // The shared state is this service's only while it is the current one (audit M-08): a new instance bound before
        // this one's end has set its own listeners and is connected, and no «service lost» alert is due.
        val current = instance === this
        if (current) {
            // The policy's listener held this service after it ended (audit A3-16); the next service sets its own.
            app.sabbaq.fleet.EnginePolicyRepository.onChange = null
            LiveAcceptTest.onArmChanged = null
            TelemetryRepository.serviceConnected = false
            DiagnosisRepository.funnel.serviceConnected(false)
            DiagnosisRepository.refresh()
        }
        TelemetryRepository.trace(TelemetryStage.SERVICE_DESTROYED, if (current) "destroyed" else "destroyed_replaced")
        // The reference alerts here at once; a service bound again within the settle time is no loss (audit 32-05).
        if (current && Settings.monitoringWanted) runCatching { A11yBindingMonitor.lostSoon(this) }
        TelemetryRepository.flushNow()
        if (instance === this) instance = null
        if (::host.isInitialized) host.onDestroy()
        super.onDestroy()
    }

    companion object {
        internal const val IDLE_NOTIFICATION_TIMEOUT_MS = 250L
        private val FORBIDDEN_DETAIL = Regex("address|fare|phone|email|token|http")
        /** The connected service, so a changed target app is applied without waiting for an event. */
        @Volatile var instance: SabbaqA11yService? = null

        /** The notification path ([SabbaqNotificationService]) saw an offer: fed to the shared missed-offer watch. */
        fun noteNotificationOffer(nowMs: Long) { instance?.missedOffers("jeeny")?.offerSeen(nowMs) }

        /** The notification path accepted an offer by its action: the shared watch must not count it as missed. */
        fun noteNotificationAccept(nowMs: Long) { instance?.missedOffers("jeeny")?.tapped(nowMs) }

        /** A ride-app window this pipeline can read is on screen: the notification path leaves the offer to it. */
        fun rideWindowInFront(): Boolean = runCatching { instance?.rideWindowShowing() == true }.getOrDefault(false)

        /** The window cycle holds an offer now (EngineHost.windowPipelineBusy): the notification path does not accept beside it. */
        fun windowPipelineBusy(): Boolean = runCatching { instance?.windowBusy() == true }.getOrDefault(false)

        /** A Jeeny trip screen was read in the last 30 s: a trip already on (NotificationAccepts.sent). */
        fun tripScreenRecently(nowMs: Long): Boolean = instance?.lastTripScreenAt?.let { it > 0L && nowMs - it in 0..TRIP_RECENT_MS } == true

        /** This pipeline sent a tap in the last 10 s: the notification path does not accept the same offer again. */
        fun tappedRecently(nowMs: Long): Boolean = instance?.lastA11yTapAt?.let { it > 0L && nowMs - it in 0..10_000L } == true

        /** A Jeeny trip screen read this recently is a trip already on when a notification accept goes out. */
        private const val TRIP_RECENT_MS = 30_000L
        /** The reference's tone id for the exclude-zone warning (ToneGenerator value 92). */
        private const val EXCLUDE_TONE = 92
        private val HELD_REASONS = setOf("post_click_suppressed", "same_ride_cooldown", "global_click_cooldown")
    }
}
