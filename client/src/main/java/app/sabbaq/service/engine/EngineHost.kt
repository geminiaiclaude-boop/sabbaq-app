package app.sabbaq.service.engine

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import app.sabbaq.core.engine.BookedRead
import app.sabbaq.core.engine.Decision
import app.sabbaq.core.engine.DirectionsButton
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.FlowAction

import app.sabbaq.core.engine.RideApp
import app.sabbaq.core.engine.RideApps
import app.sabbaq.core.engine.RootTap
import app.sabbaq.core.engine.OfferFlow
import app.sabbaq.core.engine.PartialFrame
import app.sabbaq.core.engine.FramePlan
import app.sabbaq.core.engine.EngineHooks
import app.sabbaq.core.engine.PostClickRetry
import app.sabbaq.core.engine.ReadFrame
import app.sabbaq.core.engine.TouchAim
import app.sabbaq.fleet.EnginePolicyRepository
import app.sabbaq.fleet.RemoteEngine
import app.sabbaq.core.engine.TapStyle
import app.sabbaq.core.engine.ParsedRide
import app.sabbaq.core.engine.PendingOutcome
import app.sabbaq.core.engine.PendingRide
import app.sabbaq.core.engine.PostAcceptOutcome
import app.sabbaq.core.engine.PostAcceptVerifier
import app.sabbaq.core.engine.UiNode
import app.sabbaq.core.engine.ScreenProfiles
import app.sabbaq.core.engine.TapLadder
import app.sabbaq.core.engine.TapLadderThreads
import app.sabbaq.core.engine.RideWindow
import app.sabbaq.core.TelemetryStage
import app.sabbaq.telemetry.TelemetryRepository
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import app.sabbaq.core.AbortFlag
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put

/**
 * The reference engine's accessibility pipeline for Jeeny (reference engine notes):
 * content events are coalesced into one root read on a background reader, a cheap keyword probe
 * gates the throttled ones, a subtree is read within 15 ms when that is enough, and the decided
 * tap goes to the very node that was read — accessibility click, then its parent, then a 40 ms
 * gesture at its centre. Everything here runs on the main thread except the booked read.
 */
class EngineHost(
    internal val service: AccessibilityService,
    internal val config: () -> EngineConfig,
    internal val allowed: () -> Boolean,
    internal val listener: Listener,
) {
    interface Listener {
        fun onOffer(ride: ParsedRide, source: String)
        fun onRejected(ride: ParsedRide, decision: Decision, firstTime: Boolean)
        /** [ladder] how the tap went: the first click's answer, the read again, the time the ladder held (TapLadder). */
        fun onTap(ride: ParsedRide, decision: Decision, pending: PendingRide, method: String, latencyMs: Long, ladder: String? = null)
        /** A further tap of the offer already reported by [onTap]; it is no new decision. [first]: no tap of it was sent before. */
        fun onClickRetried(pending: PendingRide, method: String, first: Boolean = false)
        /** Windows trip mode reads while it runs, empty when it ends. */
        fun onTripModePackages(packages: Set<String>)
        fun onTripModeFinished(other: RideApp, offline: Boolean, stuck: UiNode?)
        /** The confirmed trip's screen showed no known directions control: what to add to the policy. */
        fun onDirectionsMissing(app: RideApp, screen: UiNode)
        /** An event waited [lagMs] for the main thread; [spans] is what held it (BusyRing.summary). */
        fun onMainThreadLate(lagMs: Long, spans: String)
        /** Android cancelled a tap's stroke before it lifted (audit 32-01). */
        fun onGestureCancelled() {}
        /** A coordinate touch was held back: another window covered the accept button (audit 33-19). */
        fun onTouchOccluded() {}
        fun onPendingOutcome(outcome: PendingOutcome)
        fun onIdle(reason: String)
        /** A trip screen of [app] was read (the window cycle's "active_ride"; null when the package did not say whose). */
        fun onTripScreen(app: RideApp?) {}
        /**
         * A ride-app window gave no offer: [kind] "miss" (read, no offer) or "failed" (not readable).
         * [screen] and [packageName] are the window that was read, for redacted sampling.
         */
        fun onReadMiss(kind: String, reason: String, detail: String?, screen: UiNode? = null, packageName: String? = null)
    }

    internal val main = Handler(Looper.getMainLooper())
    internal val zones = app.sabbaq.core.engine.zones.ZoneEngine(app.sabbaq.service.zones.ZoneStore,
        app.sabbaq.service.zones.ZoneStore.lookups) { System.nanoTime() }
    // The flow and every frame time run on the elapsed clock: a wall-clock correction while an offer was handled
    // stretched turbo's blind hold and the same-ride cooldown, or ended a pending tap early. Wall time only in reports.
    internal val flow = OfferFlow({ SystemClock.elapsedRealtime() }, zones = zones)

    /**
     * The read a destination's lookup is waited for (zone hold): read at once when its lookup ends, the hold's delay being
     * only the longest wait (audit 09 P1-5: the wait was the whole 250 ms, up to three times, whenever the answer came).
     */
    private class ZoneWake(val key: String, val before: ReadFrame, val sinceMs: Long)
    @Volatile private var zoneWake: ZoneWake? = null

    init {
        // This phone's learned tap order, as its last taps left it (AdaptiveTapOrder).
        app.sabbaq.core.engine.AdaptiveTapOrder.import(app.sabbaq.Settings.adaptiveTapCounts)
        app.sabbaq.service.zones.ZoneStore.onSettled = { text ->
            postSafe("zone_settled") {
                val w = zoneWake
                if (w != null && w.key == app.sabbaq.core.engine.DecisionEngine.fold(text)) {
                    zoneWake = null
                    // The time it really waited, for the tap's wait log (zh), not the hold's longest.
                    val waited = (SystemClock.elapsedRealtime() - w.sinceMs).coerceAtLeast(0L)
                    if (allowed() && flow.pending == null) bookRootRead(w.before.afterZoneHold(waited))
                }
            }
        }
        // An offer the flow holds back as already handled is the remote package's to lift (EngineHooks.REPEAT).
        flow.repeatHook = { reason, ride, since ->
            hookSays(EngineHooks.REPEAT, config(), "tap", true) {
                put("reason", reason); put("identity", ride.identity); ride.price?.let { put("price", it) }
                ride.minutes?.let { put("minutes", it) }; put("provider", ride.provider); put("since", since)
            }
        }
    }
    private val locationTracker = app.sabbaq.service.zones.DriverLocationTracker(service)
    private var corridorJob: kotlinx.coroutines.Job? = null
    internal val readerPool: ExecutorService = Executors.newFixedThreadPool(2) { runnable ->
        Thread({ urgentPriority(); runnable.run() }, "sabbaq-reader").apply { isDaemon = true }
    }
    /**
     * The work after or beside an offer's read (audit 09 P1-1): warm-up, the late capture, follow-up taps, the
     * directions button. On their own threads at the normal priority, so a slow one never
     * holds the two reader threads an offer's read, its click retries and the smart delay's read are waiting for.
     */
    internal val auxPool: ExecutorService = Executors.newFixedThreadPool(2) { runnable ->
        // Below the default (audit 33-04): warm-up and follow-up work never competes with an offer's read or tap.
        Thread({ runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }; runnable.run() }, "sabbaq-aux").apply { isDaemon = true }
    }
    /**
     * The read and tap threads at the display's priority (audit 33-04: -8, the system's own for drawing), or the -4
     * they had where a phone refuses it; an offer's read races the ride app's other drivers.
     */
    private fun urgentPriority() {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY) }
            .onFailure { runCatching { Process.setThreadPriority(-4) } }
    }
    private val bookingLock = Any()
    private var bookedFrame: ReadFrame? = null
    private val inFlight = ArrayList<AbortFlag>()
    private var newestDecidedReadStart = 0L
    /** Since when the card on screen shows its accept and fare but no minutes number (PartialFrame.minutesSettled). */
    @Volatile private var minutesMissingSinceMs = 0L
    private var lastEventProcessedMs = 0L
    private val busy = app.sabbaq.core.engine.BusyRing()
    private var lastBusyReportMs = 0L

    /** Runs [work] on the main thread and records how long it held it (BusyRing). */
    private inline fun <T> span(kind: Char, work: () -> T): T {
        val start = SystemClock.uptimeMillis()
        try { return work() } finally { busy.record(kind, start, SystemClock.uptimeMillis() - start) }
    }

    /** An event reached the engine late: report which main-thread work came before it, at most every 10 minutes. */
    private fun noteEventLag(eventTimeMs: Long) {
        val now = SystemClock.uptimeMillis()
        val lag = now - eventTimeMs
        if (eventTimeMs <= 0L || lag < app.sabbaq.core.engine.BusyRing.LATE_MS || now - lastBusyReportMs < app.sabbaq.core.engine.BusyRing.REPORT_GAP_MS) return
        lastBusyReportMs = now
        listener.onMainThreadLate(lag, busy.summary(now, lag + 50L))
    }

    private val tripMode = TripModeRunner(service, main,
        onPackages = { listener.onTripModePackages(it) }, onFinished = { other, offline, stuck -> listener.onTripModeFinished(other, offline, stuck) },
        allowed = { allowed() })

    private class Miss(val reason: String, val detail: String?, val screen: UiNode, val packageName: String?)
    private class BookedResult(
        val root: AccessibilityNodeInfo?, val parsed: ParsedRide?, val startUptime: Long, val elapsedMs: Long, val next: BookedRead.Next,
        val miss: Miss? = null,
        /** The remote package's plan for this frame (FramePlan), when it read it. */
        val plan: Pair<Long?, Boolean?>? = null,
        /** The fare's and the destination's parts of the package's hold, when it sent them (EngineCode.Answer). */
        val planParts: Pair<Long?, Long?>? = null,
    )

    /** The driver saved settings: forget zone verdicts made with the old lists, follow the location need. */
    fun onConfigSaved() {
        zones.clear()
        locationTracker.update(config(), allowed())
    }

    /**
     * The location need asked again every [LOCATION_CHECK_MS] (audit M-05): monitoring started or stopped, or the
     * location permission granted after the service connected, without a settings save. The check reads memory only.
     */
    private val locationCheck: Runnable = object : Runnable {
        override fun run() {
            if (destroyed) return
            runCatching { locationTracker.update(config(), allowed()) }
            main.postDelayed(this, LOCATION_CHECK_MS)
        }
    }

    // The foreground offer probe (Gemini 279 #42): the ride app's last event and whether its window was in front at the
    // last read; a probe frame is told apart in the telemetry by its time (OFFER_DETECTED src=probe).
    @Volatile private var lastRideEventMs = 0L
    @Volatile private var rideInFront = false
    @Volatile private var probeFrameAt = -1L
    private val probeTick = object : Runnable {
        override fun run() {
            if (destroyed) return
            val iv = app.sabbaq.core.engine.ForegroundOfferProbe.interval(config().policy.timing.probeIntervalMs)
            if (iv > 0L && allowed() && !hosting()) {
                val now = SystemClock.elapsedRealtime()
                val busy = synchronized(bookingLock) { bookedFrame != null || inFlight.isNotEmpty() }
                if (app.sabbaq.core.engine.ForegroundOfferProbe.due(iv, now, lastRideEventMs, rideInFront, busy, flow.pending != null)) {
                    probeFrameAt = now
                    bookRootRead(ReadFrame(now))
                }
            }
            main.postDelayed(this, if (iv > 0L) iv else app.sabbaq.core.engine.ForegroundOfferProbe.OFF_RECHECK_MS)
        }
    }

    fun onConnected() {
        main.removeCallbacks(probeTick)
        main.post(probeTick)
        main.removeCallbacks(locationCheck)
        locationCheck.run()
        corridorJob?.cancel()
        corridorJob = app.sabbaq.service.zones.ZoneWarmer.corridorLoop(config, allowed)
        // A shift's change waits for a sent tap's answer (Gemini 279 #270).
        app.sabbaq.fleet.FleetRepository.tapPending = { flow.pending != null }
        app.sabbaq.service.AcceptFeedback.attach(service)
        app.sabbaq.service.AcceptFeedback.warmUp()
        RootShell.checkAsync()
        rewarm(gesture = true)
        main.removeCallbacks(rewarmTick)
        main.postDelayed(rewarmTick, app.sabbaq.core.engine.ReWarm.CHECK_MS)
        if (!unlockWatched) unlockWatched = runCatching {
            val filter = android.content.IntentFilter(android.content.Intent.ACTION_USER_PRESENT)
            if (android.os.Build.VERSION.SDK_INT >= 33) service.registerReceiver(unlockReceiver, filter, android.content.Context.RECEIVER_NOT_EXPORTED)
            else service.registerReceiver(unlockReceiver, filter)
        }.isSuccess
    }

    // The first accept after a quiet spell pays the cold paths again (Gemini 279 #35): the readers' code and the gesture
    // path are warmed again after the policy's idle time with no ride-app event, and when the phone is unlocked. The
    // warm-up touch goes only where the corner is the system's status bar, so it never lands on an app.
    @Volatile private var lastWarmMs = 0L
    private var unlockWatched = false
    private val rewarmTick = object : Runnable {
        override fun run() {
            if (destroyed) return
            val idle = config().policy.timing.rewarmIdleMs
            if (allowed() && app.sabbaq.core.engine.ReWarm.idleDue(SystemClock.elapsedRealtime(), lastRideEventMs, lastWarmMs, idle) && screenInUse()) rewarm(gesture = cornerIsStatusBar())
            main.postDelayed(this, app.sabbaq.core.engine.ReWarm.CHECK_MS)
        }
    }
    private val unlockReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
            if (destroyed || intent.action != android.content.Intent.ACTION_USER_PRESENT || !allowed()) return
            if (app.sabbaq.core.engine.ReWarm.unlockDue(SystemClock.elapsedRealtime(), lastWarmMs, config().policy.timing.rewarmIdleMs)) rewarm(gesture = cornerIsStatusBar())
        }
    }

    private fun rewarm(gesture: Boolean) {
        lastWarmMs = SystemClock.elapsedRealtime()
        if (gesture) warmUpGesture()
        runCatching { auxPool.execute { runCatching { app.sabbaq.core.engine.ReaderWarmup.run(config()) } } }
    }

    /** The screen's top-left corner is the status bar's (a system window), not an app's in full screen. */
    private fun cornerIsStatusBar(): Boolean = runCatching {
        val r = android.graphics.Rect()
        service.windows.any { w -> w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM && run { w.getBoundsInScreen(r); r.contains(1, 1) } }
    }.getOrDefault(false)

    // Until the policy turns the id path on (Gemini 279 #39), each Bolt or Petra offer is read by its ids as well, off
    // this thread and once per offer, and the agreement reported (DEVICE_INFO dip.*): the field samples that decide it.
    @Volatile private var directIdShadowed = 0
    private fun directIdShadow(rideApp: RideApp, root: AccessibilityNodeInfo, parsed: ParsedRide?, cfg: EngineConfig, height: Int) {
        if (parsed == null || parsed.isActiveRide || parsed.acceptNode == null || cfg.policy.switches.directIdPath) return
        if (rideApp != RideApp.BOLT && rideApp != RideApp.PETRA) return
        val identity = parsed.identity
        if (identity == directIdShadowed) return
        directIdShadowed = identity
        val pkg = root.packageName?.toString() ?: return
        runCatching { auxPool.execute {
            val fast = runCatching { app.sabbaq.core.engine.DirectIdRead.read(rideApp, LiveNode(root), pkg, height, cfg, decide = false) }.getOrNull()
            TelemetryRepository.trace(TelemetryStage.DEVICE_INFO, "dip." + app.sabbaq.core.engine.DirectIdRead.compare(parsed, fast),
                provider = rideApp.name.lowercase())
        } }
    }

    /** Set first thing in [onDestroy]: a read or root answer that lands after it does nothing (audit A3-07). */
    @Volatile private var destroyed = false

    fun onDestroy() {
        destroyed = true
        if (unlockWatched) runCatching { service.unregisterReceiver(unlockReceiver) }
        unlockWatched = false
        app.sabbaq.fleet.FleetRepository.tapPending = { false }
        app.sabbaq.service.zones.ZoneStore.onSettled = null
        locationTracker.stop()
        corridorJob?.cancel()
        corridorJob = null
        tripMode.close()
        main.removeCallbacksAndMessages(null)
        synchronized(bookingLock) { inFlight.forEach { it.set(true) }; inFlight.clear(); bookedFrame = null }
        readerPool.shutdownNow()
        auxPool.shutdownNow()
        tapper.shutdownNow()
        main.removeCallbacksAndMessages(null)
        app.sabbaq.service.AcceptFeedback.release()
        flow.reset()
        // The package's screens and the last event's node are let go with the service (audit A3-05).
        hostSource = null
        synchronized(hostReads) { hostReads.clear(); hostReadAt.clear() }
        clearHostTimers()
    }

    /** `handleJeenyEvent` (§4). */
    /**
     * An event of the other ride app trip mode watches, outside the driver's chosen app (audit H-08): only the package
     * that asked for it ("watch") sees it; the phone's own cycle never reads it as an offer.
     */
    fun onWatchedEvent(event: AccessibilityEvent) {
        if (destroyed || tripMode.busy) return
        if (hosting() && allowed()) hostEvent(event)
    }

    /**
     * Whether the package runs the accept cycle for this event (EngineHooks.HOST), switching the phone's own cycle off or
     * back on as the package comes and goes (audit 10 UPG-03): one cycle at a time, never both on the same offer. A tap
     * of the phone's own still waiting for its confirmation is finished by the phone first.
     */
    private fun hosting(): Boolean {
        val hosts = cycleHosted()
        if (hosts && !hostMode && flow.pending == null) {
            hostMode = true
            synchronized(bookingLock) { inFlight.forEach { it.set(true) }; inFlight.clear(); bookedFrame = null }
            flow.reset()
            hostOrder.clear()
            hostBacklog.clear()
            // Whatever the package kept from an earlier time it hosted is dropped: its timers did not survive.
            hostSend(kotlinx.serialization.json.buildJsonObject { put("e", "reset") })
        } else if (!hosts && hostMode) {
            hostMode = false
            clearHostTimers()
            releaseHostScreens()
            hostOrder.clear()
            hostBacklog.clear()
            main.removeCallbacks(hostDrain)
            // Trip mode's watch of the other ride app ends with the package that asked for it.
            listener.onTripModePackages(emptySet())
            TelemetryRepository.trace(TelemetryStage.UPDATE_STATE, "rc_host_off")
        }
        return hostMode
    }
    @Volatile private var hostMode = false
    /** The accept cycle's machine run on the phone itself (tap.cycle = "machine", audit 10 UPG-13). */
    internal val localCycle by lazy { app.sabbaq.core.engine.remote.AcceptHost({ config() }) }
    /** Whether a machine runs the cycle: the remote package's, or the phone's own when the policy says so. */
    internal fun cycleHosted(): Boolean = RemoteEngine.hosts || config().policy.tap.cycle == app.sabbaq.core.engine.TapRules.CYCLE_MACHINE

    private var lastWindowsChangeMs = 0L

    /**
     * The set of windows changed (audit 32-03): a ride app's floating offer can appear over another app without an event
     * of its own. Read like any frame, only with the gate open, nothing pending or booked, the phone's own cycle in
     * charge, and at most once per the policy's event throttle; whose window is read is the frame read's own rule
     * (RideWindow.front: the ride app's window in front, never one under another app).
     */
    fun onWindowsChanged() {
        if (hosting() || !allowed()) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastWindowsChangeMs < flow.eventThrottleMs || flow.pending != null) return
        if (synchronized(bookingLock) { bookedFrame != null }) return
        lastWindowsChangeMs = now
        bookRootRead(ReadFrame(now))
    }

    fun onEvent(event: AccessibilityEvent) {
        if (destroyed) return
        // Trip mode is working in the other ride app: nothing there is an offer to take.
        if (tripMode.busy) return
        // A package that runs the whole cycle (EngineHooks.HOST) gets the event, answered or not: an event it could not
        // take yet is sent again in order, never read by the phone's own cycle beside it (audit 10 UPG-03).
        if (hosting()) {
            noteEventLag(event.eventTime)
            if (allowed()) hostEvent(event)
            return
        }
        noteEventLag(event.eventTime)
        lastRideEventMs = SystemClock.elapsedRealtime()
        val type = event.eventType
        if (type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val now = SystemClock.elapsedRealtime()
        val contentChange = type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        if (contentChange && flow.pending == null && synchronized(bookingLock) { bookedFrame != null }) return
        if (contentChange && flow.pending == null && !flow.lastRootReadWasActiveRide) {
            if (!allowed()) return
            if (!config().instantTurbo) {
                // The event's age when the engine took it (Gemini 279 #25 `el`): the main thread's own lateness.
                bookRootRead(ReadFrame(now, waits = app.sabbaq.core.engine.WaitLog().eventLag(SystemClock.uptimeMillis() - event.eventTime)))
                return
            }
        }
        var probe: Probe? = null
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && now - lastEventProcessedMs < flow.eventThrottleMs) {
            event.source?.let { src ->
                probe = span('P') { probeOfferSignal(src) }
                if (probe == Probe.NO_SIGNAL) return
            }
        }
        lastEventProcessedMs = now
        if (!allowed()) return
        val cfg = config()
        // A blind turbo tap needs the ride app on a lit, unlocked screen: never on the lock screen.
        if (cfg.instantTurbo && flow.pending == null && screenInUse()) {
            val src = event.source
            val turboApp = RideApps.of(event.packageName?.toString(), cfg.targetApp)
            val seen = src != null && quickScan(src, 0)
            // The package may fire turbo though no offer word was seen, or hold it back (EngineHooks.TURBO).
            val said = if (src == null) null else hookAnswer(EngineHooks.TURBO, cfg) {
                val point = cfg.turboPoint(turboApp?.name?.lowercase() ?: "jeeny")
                put("x", point?.first ?: 0); put("y", point?.second ?: 0); put("provider", turboApp?.name?.lowercase() ?: "jeeny"); put("seen", seen)
            }?.let { (it["tap"] as? kotlinx.serialization.json.JsonPrimitive)?.content }
            if (src != null && (said == "true" || (said != "false" && seen))) {
                val pending = flow.onTurboSignal(cfg, now, turboApp?.name?.lowercase() ?: "jeeny")
                if (pending != null) {
                    turboTap(pending, cfg, event.packageName?.toString())
                    return
                }
            }
        }
        var subtree: AccessibilityNodeInfo? = null
        if (contentChange && flow.pending == null) {
            val src = event.source
            if (src != null) {
                val cls = src.className?.toString()?.lowercase().orEmpty()
                if (NOISE_WIDGETS.any { it in cls }) return
                if (src.text == null && src.contentDescription == null && src.childCount == 0) return
                val signal = probe ?: probeOfferSignal(src)
                if (signal == Probe.HAS_SIGNAL && !config().needsFullTree) subtree = src
            }
        }
        // While a tap waits, its confirmation is read on the reader pool too: a root read here delayed the click retries.
        span(if (subtree != null) 'S' else 'R') {
            processFrame(now, subtree, allowAsyncBook = (contentChange && flow.pending == null) || flow.pending != null, booked = null)
        }
    }

    private enum class Probe { HAS_SIGNAL, NO_SIGNAL, UNKNOWN }

    /** `probeOfferSignal` (§6): offer words within depth 4, 8 children per node, 10 ms. */
    private fun probeOfferSignal(node: AccessibilityNodeInfo): Probe {
        val deadline = SystemClock.uptimeMillis() + config().policy.timing.probeBudgetMs
        var timedOut = false
        fun scan(n: AccessibilityNodeInfo, depth: Int): Boolean {
            if (depth > 4) return false
            if (SystemClock.uptimeMillis() > deadline) { timedOut = true; return false }
            val label = (n.text?.toString() ?: n.contentDescription?.toString() ?: "").lowercase()
            if (label.isNotBlank() && probeWords().any { it in label }) return true
            for (i in 0 until minOf(n.childCount, 8)) {
                if (timedOut) return false
                val child = runCatching { n.getChild(i) }.getOrNull() ?: continue
                if (scan(child, depth + 1)) return true
            }
            return false
        }
        return when {
            scan(node, 0) -> Probe.HAS_SIGNAL
            timedOut -> Probe.UNKNOWN
            else -> Probe.NO_SIGNAL
        }
    }

    /** `bookRootRead` (§7): one pending frame; a newer booking aborts reads in flight. */
    private fun bookRootRead(frame: ReadFrame) {
        val abort = AbortFlag(false)
        val cfg = config()
        val height = service.resources.displayMetrics.heightPixels
        synchronized(bookingLock) {
            if (bookedFrame != null) return
            bookedFrame = frame
            inFlight.forEach { it.set(true) }
            inFlight.add(abort)
        }
        val booked = frame.copy(bookedAtUptime = SystemClock.uptimeMillis())
        try {
            readerPool.execute { runBookedRead(booked, abort, cfg, height) }
        } catch (_: RejectedExecutionException) {
            synchronized(bookingLock) { bookedFrame = null; inFlight.remove(abort) }
        }
    }

    /**
     * One screen read by the remote package when it reads live, else by [builtIn]: every read of the accept cycle goes
     * through here or through [runBookedRead], so a fix sent in a package reaches each of them.
     */
    private fun readScreen(app: RideApp, root: AccessibilityNodeInfo, height: Int, cfg: EngineConfig, settled: Boolean,
                           budgetMs: Long = RemoteEngine.READ_TIMEOUT_MS, onMiss: ((String, String?) -> Unit)? = null,
                           collectAddresses: Boolean = false, path: String, builtIn: () -> ParsedRide?): ParsedRide? {
        // The late capture wants every address, as its built-in read does (audit A2-07: the live package read none).
        val remote = RemoteEngine.read(app, profileVersion(app, cfg, root), height, LiveNode(root), settled, collectAddresses, cfg,
            RemoteEngine.Frame(0L, 0, 0, flow.pending != null), budgetMs) ?: return safeRead(path, builtIn)
        remote.profiles.forEach { (id, what) -> reportProfile(id, what) }
        val why = remote.missReason
        if (remote.ride == null && why != null) onMiss?.invoke(why, remote.missDetail)
        return remote.ride
    }

    /**
     * A built-in read off the booked path ([path]: subtree, root, retry, delay, late, follow_up, aim): a throw is traced
     * and counts against the live policy like the booked read's, so a policy that breaks any reader path falls back.
     */
    private fun <T> safeRead(path: String, read: () -> T?): T? = try { read() } catch (e: Throwable) {
        TelemetryRepository.trace(TelemetryStage.TREE_REJECTED, "reader_throw:$path", detail = app.sabbaq.ErrorWhere.of(e))
        EnginePolicyRepository.readerFailed(e)
        null
    }

    private fun runBookedRead(booked: ReadFrame, abort: AbortFlag, cfg: EngineConfig, height: Int) {
        val start = SystemClock.uptimeMillis()
        // Its wait for the reader thread (`qw`) and, below, getting the window's root (`rm`).
        var frame = if (booked.bookedAtUptime >= 0) booked.copy(waits = booked.waits.queued(start - booked.bookedAtUptime)) else booked
        synchronized(bookingLock) { bookedFrame = null }
        var root: AccessibilityNodeInfo? = null
        var parsed: ParsedRide? = null
        var miss: Miss? = null
        var plan: Pair<Long?, Boolean?>? = null
        var planParts: Pair<Long?, Long?>? = null
        if (!abort.get()) {
            // While a tap waits for its confirmation the active window can be another app's (a heads-up, the keyboard,
            // a messenger: 3 of 7 unconfirmed taps, 2026-11-11..13) and the ride app's trip screen sits behind it.
            var fromBackground = false
            val rootStart = SystemClock.uptimeMillis()
            root = if (flow.pending != null) rideAppRoot(cfg)?.also { (_, behind) -> fromBackground = behind }?.first
                else activeOrFrontRideRoot(cfg)
            frame = frame.copy(waits = frame.waits.root(SystemClock.uptimeMillis() - rootStart))
            val app = root?.let { appOf(it.packageName?.toString(), cfg) }
            rideInFront = root != null && app != null
            if (root != null && app != null) {
                val idle = if (frame.abandons < OfferFlow.MAX_BOOKED_READ_ABANDONS) start + cfg.policy.timing.bookedReadIdleBudgetMs else 0L
                val settled = !cfg.policy.switches.partialReread || cfg.policy.timing.rereadDelaysMs.let { d ->
                    PartialFrame.minutesSettled(frame.rereads, d.size, minutesMissingSinceMs, SystemClock.elapsedRealtime(), d.sum()) }
                val version = profileVersion(app, cfg, root)
                // The remote engine reads live when its package is loaded, verified and fast here; any failure or overrun
                // reads the same screen with the built-in engine (RemoteEngine).
                val remote = RemoteEngine.read(app, version, height, LiveNode(root), settled, false, cfg,
                    RemoteEngine.Frame(SystemClock.elapsedRealtime() - frame.detectedAtMs, frame.priceHolds, frame.rereads, flow.pending != null))
                if (remote != null) { plan = remote.holdMs to remote.reread; planParts = remote.priceHoldMs to remote.destinationHoldMs }
                if (remote != null) {
                    parsed = remote.ride
                    val why = remote.missReason
                    if (remote.ride == null && why != null && !abort.get())
                        miss = Miss(why, remote.missDetail, LiveNode(root), root.packageName?.toString())
                    remote.profiles.forEach { (id, what) -> reportProfile(id, what) }
                } else {
                    parsed = runCatching {
                        RideApps.read(app, LiveNode(root), height, cfg, flow.learnedIds, { SystemClock.uptimeMillis() },
                            idleDeadline = idle, abort = abort, minutesSettled = settled,
                            onMiss = { r, d -> if (!abort.get()) miss = Miss(r, d, LiveNode(root), root.packageName?.toString()) },
                            appVersion = version, onProfile = ::reportProfile, packageName = root.packageName?.toString())
                    }.onFailure { EnginePolicyRepository.readerFailed(it) }.getOrNull()
                    // In shadow the remote engine reads the same screen afterwards, off this thread, and only compares.
                    if (parsed?.aborted != true) RemoteEngine.shadow(app, version, height, LiveNode(root), settled, parsed, cfg)
                    directIdShadow(app, root, parsed, cfg, height)
                }
                // A window behind another app's only confirms a trip: no offer read there is decided, sampled or tapped.
                if (!RideWindow.usable(fromBackground, parsed?.isActiveRide == true)) { parsed = null; miss = null }
            } else {
                val why = if (root == null) "root_unavailable" else "other_app"
                postSafe("miss") { listener.onReadMiss("failed", why, null) }
                root = null
            }
        }
        // A read that reached the end is decided even when a newer booking came meanwhile (BookedRead).
        val next = BookedRead.next(began = root != null, replaced = abort.get(), gaveUp = parsed?.aborted == true)
        synchronized(bookingLock) { inFlight.remove(abort) }
        val result = BookedResult(root, parsed, start, SystemClock.uptimeMillis() - start, next, miss, plan, planParts)
        postSafe("booked") { span('A') { finishBookedRead(frame, result) } }
    }

    /**
     * Posts engine work to the main thread so that a throw in it is reported, not fatal: CrashLog hands an uncaught
     * throw to the platform, which kills the process (and the engine with it). A throw counts against the live policy
     * like a reader's (EnginePolicyRepository.readerFailed), so a policy that breaks the cycle falls back.
     */
    internal fun postSafe(where: String, delayMs: Long = 0L, work: () -> Unit) { main.postDelayed(safe(where, work), delayMs) }

    /** [work] as a main-thread Runnable whose throw is reported instead of killing the process (postSafe). */
    private fun safe(where: String, work: () -> Unit) = Runnable {
        if (destroyed) return@Runnable
        try { work() } catch (e: Throwable) {
            TelemetryRepository.trace(TelemetryStage.TREE_REJECTED, "engine_throw:$where".take(48), detail = app.sabbaq.ErrorWhere.of(e))
            EnginePolicyRepository.readerFailed(e)
        }
    }

    /**
     * `finishBookedRead` (§7): drop stale and replaced reads, book once more the one that gave up on its idle budget,
     * else decide (BookedRead). A half-read offer is read again after a short pause (PartialFrame) and reported as a
     * miss only when no further read follows.
     */
    private fun finishBookedRead(frame: ReadFrame, result: BookedResult) {
        if (result.root == null || result.next == BookedRead.Next.DROP) return
        if (result.next == BookedRead.Next.DECIDE) {
            val miss = result.miss
            // A new frame per redraw must not restart the wait for a minutes number that the card never draws.
            minutesMissingSinceMs = if (result.parsed != null) 0L
                else PartialFrame.minutesMissingSince(minutesMissingSinceMs, miss?.reason, miss?.detail, SystemClock.elapsedRealtime())
            val delays = config().policy.timing.rereadDelaysMs
            // A read while a tap waits only confirms it: no pause or extra read, which wait for no pending tap.
            val waiting = flow.pending != null
            // The package that read the frame plans it; the phone's FramePlan only when it gave no plan.
            // Bounded (RemotePlan): a package's reread past the list threw on the main thread.
            val reread = RemotePlan.reread(result.plan?.second,
                { FramePlan.reread(result.parsed, miss?.reason, miss?.detail, frame.rereads, config(), waiting) }, frame.rereads, delays.size)
            if (miss != null && !reread) listener.onReadMiss("miss", miss.reason, miss.detail, miss.screen, miss.packageName)
            if (result.startUptime < newestDecidedReadStart) return
            newestDecidedReadStart = result.startUptime
            if (!allowed()) return
            val elapsed = SystemClock.elapsedRealtime() - frame.detectedAtMs
            val (priceHold, destinationHold) = FramePlan.holdParts(result.parsed, config(), elapsed, frame.priceHolds, waiting)
            val hold = RemotePlan.hold(result.plan?.first, maxOf(priceHold, destinationHold))
            if (hold > 0L) {
                // What the pause waited for: the package's own parts, else the phone's plan says (RemotePlan.parts).
                val (pricePart, destinationPart) = RemotePlan.parts(hold, result.planParts?.first, result.planParts?.second, priceHold, destinationHold)
                val next = frame.afterPriceHold(pricePart, destinationPart)
                postSafe("hold", hold) { if (allowed() && flow.pending == null) bookRootRead(next) }
                return
            }
            // A destination whose place is still being looked up waits for it rather than meeting «reject when unknown».
            val ride = result.parsed
            var decided: app.sabbaq.core.engine.PreDecision? = null
            if (!waiting && ride?.acceptNode != null) {
                val decideCfg = config()
                val pre = runCatching { app.sabbaq.core.engine.DecisionEngine.decide(ride, decideCfg, ride.provider == "bolt", zones) }.getOrNull()
                decided = pre?.let { app.sabbaq.core.engine.PreDecision(ride, decideCfg, ride.provider == "bolt", it) }
                val rules = config().policy.decision
                val zoneHold = PartialFrame.zoneHoldMs(pre?.reason, frame.zoneHolds, rules.zoneHoldMs, rules.zoneHolds)
                if (zoneHold > 0L) {
                    val next = frame.afterZoneHold(zoneHold)
                    val wake = ride.destination?.let { ZoneWake(app.sabbaq.core.engine.DecisionEngine.fold(it), frame, SystemClock.elapsedRealtime()) }
                    zoneWake = wake
                    postSafe("zone_hold", zoneHold) {
                        // Read already when the lookup ended (ZoneWake): this one is not read twice.
                        if (wake != null && zoneWake !== wake) return@postSafe
                        zoneWake = null
                        if (allowed() && flow.pending == null) bookRootRead(next)
                    }
                    return
                }
            }
            processFrame(frame.detectedAtMs, null, allowAsyncBook = false, booked = result, rereads = frame.rereads,
                waits = frame.waits.arrived(result.parsed, elapsed), decided = decided)
            if (reread) {
                val next = frame.afterReread(delays[frame.rereads])
                postSafe("reread", delays[frame.rereads]) { if (allowed() && flow.pending == null) bookRootRead(next) }
            }
            return
        }
        bookRootRead(frame.afterAbandon())
    }

    /** `processOfferFrame` (§11): read, then let the flow decide, then act. */
    private fun processFrame(detectedAtMs: Long, subtree: AccessibilityNodeInfo?, allowAsyncBook: Boolean, booked: BookedResult?, rereads: Int = 0,
                             waits: app.sabbaq.core.engine.WaitLog = app.sabbaq.core.engine.WaitLog(),
                             decided: app.sabbaq.core.engine.PreDecision? = null) {
        val cfg = config()
        val height = service.resources.displayMetrics.heightPixels
        val started = SystemClock.uptimeMillis()
        var app: RideApp? = null
        var root: AccessibilityNodeInfo? = null
        var parsed: ParsedRide? = null
        var source = "root"
        if (booked != null) {
            root = booked.root
            parsed = booked.parsed
            app = root?.let { appOf(it.packageName?.toString(), cfg) }
        } else if (subtree != null) {
            source = "subtree"
            val partApp = appOf(subtree.packageName?.toString(), cfg) ?: return
            app = partApp
            parsed = readScreen(partApp, subtree, height, cfg, settled = false, budgetMs = cfg.policy.timing.subtreeParseBudgetMs, path = "subtree") {
                RideApps.read(partApp, LiveNode(subtree), height, cfg, flow.learnedIds, { SystemClock.uptimeMillis() },
                    hardDeadline = SystemClock.uptimeMillis() + cfg.policy.timing.subtreeParseBudgetMs,
                    appVersion = profileVersion(partApp, cfg, subtree), onProfile = ::reportProfile)
            }
            // Jeeny's trip screen confirms a waiting tap only through the whole window's check (RideWindow.partDecides).
            if (parsed?.let { RideWindow.partDecides(it.aborted, it.acceptNode != null, it.isActiveRide, app == RideApp.JEENY, flow.pending != null) } != true) parsed = null
            // Decided by the full read, which holds an offer whose fare has not drawn yet.
            if (parsed?.acceptNode != null && parsed?.price == null && FramePlan.fareMatters(cfg) && cfg.policy.switches.partialReread) parsed = null
        }
        if (parsed == null && booked == null) {
            if (allowAsyncBook) {
                bookRootRead(ReadFrame(detectedAtMs))
                lastEventProcessedMs = SystemClock.elapsedRealtime()
                return
            }
            newestDecidedReadStart = maxOf(newestDecidedReadStart, SystemClock.uptimeMillis())
            // The lock screen's offer: Jeeny's floating activity in front of a window that is not its own (RideWindow.front).
            val active = activeOrFrontRideRoot(cfg)
            val activeApp = active?.let { appOf(it.packageName?.toString(), cfg) }
            if (active == null || activeApp == null) {
                listener.onReadMiss("failed", if (active == null) "root_unavailable" else "other_app", null)
                lastEventProcessedMs = SystemClock.elapsedRealtime()
                return
            }
            root = active
            app = activeApp
            val onMiss = { r: String, d: String? -> listener.onReadMiss("miss", r, d, LiveNode(active), active.packageName?.toString()) }
            parsed = readScreen(activeApp, active, height, cfg, settled = false, onMiss = onMiss, path = "root") {
                RideApps.read(activeApp, LiveNode(active), height, cfg, flow.learnedIds, { SystemClock.uptimeMillis() },
                    onMiss = onMiss, appVersion = profileVersion(activeApp, cfg, active), onProfile = ::reportProfile)
            }
        }
        if (parsed?.fromFastIds == true) source = "fast_ids"
        // Measures what the extra reads of half-read offers catch (OFFER_DETECTED src=reread).
        if (rereads > 0 && source == "root") source = "reread"
        // A frame the foreground probe read, no event behind it (Gemini 279 #42).
        if (detectedAtMs == probeFrameAt && source == "root") source = "probe"
        val parseMs = booked?.elapsedMs ?: (SystemClock.uptimeMillis() - started)
        if (parsed != null && parsed.acceptNode != null) listener.onOffer(parsed, source)
        val verifyRoot = root
        val verifyApp = app
        val action = flow.onFrame(
            parsed = parsed, config = cfg, fromRoot = verifyRoot != null, isJeeny = app == RideApp.JEENY, parseMs = parseMs,
            frameDetectedMs = detectedAtMs,
            verify = { verifyRoot?.let { verifyOn(it, verifyApp) } ?: PostAcceptOutcome.Inconclusive },
            isBolt = app == RideApp.BOLT,
            onPendingOutcome = ::handleOutcome,
            decided = decided,
        )
        lastEventProcessedMs = SystemClock.elapsedRealtime()
        when (action) {
            is FlowAction.Idle -> {
                if (action.reason == "active_ride") listener.onTripScreen(app)
                listener.onIdle(action.reason)
            }
            is FlowAction.Rejected -> listener.onRejected(action.ride, action.decision, action.firstTimeForThisOffer)
            is FlowAction.Tap -> {
                val held = hookSays(EngineHooks.ACTION, cfg, "tap", false) {
                    put("kind", "tap"); put("accept", action.decision.accept); action.decision.reason?.let { put("reason", it) }
                    action.ride.price?.let { put("price", it) }; action.ride.minutes?.let { put("minutes", it) }
                    put("provider", action.ride.provider); put("pending", true)
                }
                if (held) { giveUp(action.pending); listener.onIdle("hook_hold") }
                else scheduleTap(action, detectedAtMs, cfg, height, app == RideApp.JEENY, waits.detail(parseMs, action.pending.delayMs), waits.eventLagMs)
            }
        }
    }

    /**
     * Whether the remote package answers [key] = [value] at hook [point] (EngineHooks), given the facts [facts] writes;
     * false when it is not live, gives no answer in time or keeps the phone's decision.
     */
    private fun hookSays(point: String, cfg: EngineConfig, key: String, value: Boolean,
                         facts: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): Boolean {
        if (!RemoteEngine.live) return false
        val answer = RemoteEngine.hook(point, kotlinx.serialization.json.buildJsonObject(facts), cfg) ?: return false
        return (answer[key] as? kotlinx.serialization.json.JsonPrimitive)?.content == value.toString()
    }

    /** The package's answer at hook [point], or null to keep the phone's decision. */
    private fun hookAnswer(point: String, cfg: EngineConfig, facts: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) =
        if (!RemoteEngine.live) null else RemoteEngine.hook(point, kotlinx.serialization.json.buildJsonObject(facts), cfg)

    // ---- The package's host (EngineHooks.HOST): the phone reads, taps, waits and reports as the package commands.

    /** Nodes of the screens read for the package, by read id; the oldest go when more than [HOST_READS] are kept. */
    /** When the phone read each of [hostReads] (elapsed clock), kept to the same ids. */
    internal val hostReadAt = HashMap<String, Long>()
    /** The reads of [hostReads] taken of the ride app's window behind another app's. */
    internal val hostBehind = HashSet<String>()
    internal val hostReads = LinkedHashMap<String, List<UiNode>>(16, 0.75f, true)
    /** The read the package's planned tap will use («pin», Gemini 279 #122): never the one dropped past [HOST_READS]. */
    @Volatile internal var hostPinned: String? = null

    /** The oldest reads past [HOST_READS] let go, the pinned one kept; called under the [hostReads] lock. */
    internal fun trimHostReads() {
        while (hostReads.size > HOST_READS) {
            val drop = hostReads.keys.firstOrNull { it != hostPinned } ?: break
            hostReads.remove(drop)
        }
    }
    internal val hostTimers = HashMap<String, Runnable>()

    /**
     * The package's screens (up to [HOST_READS] trees of live nodes) and the last event's node are let go once no event
     * came for [HOST_IDLE_RELEASE_MS] and no timer of the package waits (audit M-03: they were kept until the service
     * ended, through every stop of monitoring), or at once when the gate closed on the package's waits.
     */
    internal fun releaseHostScreens() {
        hostSource = null
        synchronized(hostReads) { hostReads.clear(); hostReadAt.clear(); hostBehind.clear() }
    }

    internal val releaseIdleHost: Runnable = object : Runnable {
        override fun run() {
            if (hostTimers.isEmpty()) releaseHostScreens() else main.postDelayed(this, HOST_IDLE_RELEASE_MS)
        }
    }

    /** Drops every pending timer of the package (main thread). */
    internal fun clearHostTimers() {
        hostTimers.values.forEach(main::removeCallbacks)
        hostTimers.clear()
    }
    /** The known map the phone saw in front for the package, and when: the only other app it may bring back. */
    @Volatile internal var hostMap: String? = null
    @Volatile internal var hostMapAtMs = 0L
    @Volatile internal var hostSource: AccessibilityNodeInfo? = null

    /** The inputs that waited, sent again in order while the package takes them. */
    internal val hostDrain: Runnable = object : Runnable {
        override fun run() {
            if (destroyed) return
            if (!cycleHosted()) { hostBacklog.clear(); return }
            while (true) {
                val next = hostBacklog.first() ?: break
                if (!hostCall(next)) { main.postDelayed(this, HOST_RETRY_MS); break }
                hostBacklog.removeFirst()
            }
        }
    }

    /** The answer the held ones waited for did not come within a read's time: it was lost, and they run as they are. */
    internal val hostFlush: Runnable = Runnable {
        if (destroyed || !cycleHosted()) { hostOrder.clear(); return@Runnable }
        val cfg = config()
        hostOrder.flush().forEach { hostRun(it, cfg) }
    }
    internal val hostOrder = HostOrder()
    internal val hostBacklog = HostBacklog()
    internal var hostDepth = 0

    internal fun kotlinx.serialization.json.JsonObject.s(k: String) = (this[k] as? kotlinx.serialization.json.JsonPrimitive)?.content
    internal fun kotlinx.serialization.json.JsonObject.i(k: String) = s(k)?.toDoubleOrNull()?.toInt()
    internal fun kotlinx.serialization.json.JsonObject.o(k: String) = this[k] as? kotlinx.serialization.json.JsonObject
    /** The tap being sent, its package-chosen methods and whether it went out yet: one state (TapSession, audit 09 P2-1). */
    private val tapSession = app.sabbaq.core.engine.TapSession()

    private fun scheduleTap(action: FlowAction.Tap, detectedAtMs: Long, cfg: EngineConfig, height: Int, isJeeny: Boolean, waits: String? = null,
                            eventLagMs: Long = -1L) {
        lastAimMs = -1L
        val pending = action.pending
        val target = action.ride.acceptNode
        if (target == null && !cfg.hasBlindCoords) { giveUp(pending); return }
        // The package may set the tap's methods, delay and point (EngineHooks.TAP) and the confirmation wait (WATCHDOG).
        val b = target?.let { runCatching { it.bounds() }.getOrNull() }
        val plan = hookAnswer(EngineHooks.TAP, cfg) {
            put("methods", kotlinx.serialization.json.buildJsonArray { cfg.policy.tap.methods.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
            put("delay", pending.delayMs); put("turbo", cfg.turboModeEnabled); put("provider", action.ride.provider)
            if (b != null) put("button", kotlinx.serialization.json.buildJsonArray { listOf(b.left, b.top, b.right, b.bottom).forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
            screenBounds().let { s -> put("screen", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(s.right)); add(kotlinx.serialization.json.JsonPrimitive(s.bottom)) }) }
        }
        tapSession.start(pending, (plan?.get("methods") as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
            ?.filter { it in setOf("semantic", "parent", "gesture") }?.takeIf { it.isNotEmpty() }, action.ride.profileId)
        val delayMs = (plan?.get("delay") as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull()?.coerceIn(0L, 2000L) ?: pending.delayMs
        val hookPoint = (plan?.get("point") as? kotlinx.serialization.json.JsonArray)?.let { a ->
            val x = (a.getOrNull(0) as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
            val y = (a.getOrNull(1) as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
            if (x != null && y != null && x >= 0 && y >= 0) x to y else null
        }
        val waitMs = hookAnswer(EngineHooks.WATCHDOG, cfg) { put("ms", cfg.policy.timing.watchdogMs); put("provider", action.ride.provider) }
            ?.let { (it["ms"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull()?.coerceIn(500L, 30_000L) }
            ?: cfg.policy.timing.watchdogMs
        main.postDelayed(safe("watchdog") { watchdog(pending) }, waitMs + delayMs)
        // A card that may not change after a tap that did not take sends no event: it is read when a retake is due
        // (OfferFlow taps the same offer again if its card is still in front).
        val retake = cfg.policy.timing.retakeAfterMs
        if (retake > 0L) main.postDelayed(safe("retake") { if (flow.pending === pending && allowed()) bookRootRead(ReadFrame(SystemClock.elapsedRealtime())) }, retake + delayMs + 10L)
        val finish = { method: String ->
            tappedBy = pending to method
            val aimed = lastAimMs.takeIf { it >= 0 }?.let { ",am=${it.coerceAtMost(99_999L)}" }.orEmpty()
            val sinceFrame = SystemClock.elapsedRealtime() - detectedAtMs
            listener.onTap(action.ride, action.decision, pending, method, sinceFrame,
                waits?.let { app.sabbaq.core.engine.WaitLog.join(ladderDetail(), app.sabbaq.core.engine.WaitLog.endToEnd(eventLagMs, sinceFrame) + it + aimed) }
                    ?: ladderDetail())
            if (isJeeny && action.ride.destination == null) lateCapture(pending, cfg, height)
            val held = lastLadder?.first == TapLadder.Answer.LATE
            val next = PostClickRetry.afterTap(method, pending, target != null, held, cfg.policy.switches.postClickRetry)
            val chosen = hookAnswer(EngineHooks.AFTER_TAP, cfg) { put("method", method); put("held", held); put("next", next.name) }
                ?.let { a -> (a["next"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.let { n -> PostClickRetry.AfterTap.entries.firstOrNull { it.name == n } } }
                ?: next
            when (chosen) {
                PostClickRetry.AfterTap.RETRY -> {
                    retryClick(pending, 0, SystemClock.uptimeMillis(), height)
                    followUp(action.ride.profileId, 0, SystemClock.uptimeMillis(), height)
                }
                // The card was rebuilt or moved under the tap: read the window now and tap the same offer there.
                PostClickRetry.AfterTap.RETRY_NOW -> {
                    tapSession.notSentYet(pending, held)
                    retryClick(pending, 0, SystemClock.uptimeMillis() - cfg.policy.timing.clickRetryGapMs, height)
                }
                PostClickRetry.AfterTap.WAIT -> Unit
                PostClickRetry.AfterTap.RELEASE -> giveUp(pending)
            }
        }
        val tapNow = { node: UiNode? ->
            lastLadder = null
            // The saved turbo point is for an offer whose button was not read; a read button is tapped where it is.
            val point = hookPoint ?: if (node == null && cfg.hasBlindCoords) pending.tapX to pending.tapY else null
            when {
                !allowed() -> finish("not_dispatched:gate")
                node != null && !isRideAppNode(node) -> finish("not_dispatched:foreign_node")
                else -> rootThenLadder(node, point, cfg, pending, finish)
            }
        }
        if (delayMs <= 0) { tapNow(target); return }
        main.postDelayed(safe("smart_delay") { afterSmartDelay(pending, target, height, tapNow, finish) }, delayMs)
    }

    /**
     * No tap of [pending] was sent and none will be: it waits for no confirmation (OfferFlow.onNotDispatched).
     * [retriesOnly]: called where the retries end, which for a tap that was sent is the usual end and gives up nothing.
     */
    private fun giveUp(pending: PendingRide, retriesOnly: Boolean = false) {
        if (tapSession.giveUp(pending, retriesOnly)) flow.onNotDispatched(pending, config().policy.timing.sameRideCooldownMs)
    }

    /** The confirmation window ended: one last read decides it (OfferFlow.onWatchdog); a tap never sent is only given up. */
    private fun watchdog(pending: PendingRide) {
        if (tapSession.unsentNotHeld(pending)) giveUp(pending) else flow.onWatchdog(pending, ::verifyActiveWindow)?.let(::handleOutcome)
    }

    /**
     * The smart delay passed: the card read before it may have changed or moved, so the window is read again off the
     * main thread and only the same offer is tapped, at its button as read now; another offer is left alone.
     */
    private fun afterSmartDelay(pending: PendingRide, target: UiNode?, height: Int, tapNow: (UiNode?) -> Unit, finish: (String) -> Unit) {
        // A tap without a read button, or an offer with nothing to compare, cannot be checked again.
        if (PostClickRetry.afterDelay(pending, flow.pending, null, target != null) == PostClickRetry.AfterDelay.TAP_AS_READ) { tapNow(target); return }
        try {
            readerPool.execute {
                val cfg = config()
                val root = activeOrFrontRideRoot(cfg)
                val app = root?.let { appOf(it.packageName?.toString(), cfg) }
                val read = if (root == null || app == null) null else runCatching {
                    readScreen(app, root, height, cfg, settled = true, path = "delay") {
                        RideApps.read(app, LiveNode(root), height, cfg, flow.learnedIds, { SystemClock.uptimeMillis() }, minutesSettled = true,
                            appVersion = profileVersion(app, cfg, root))
                    }
                }.getOrNull()
                postSafe("smart_delay_read") {
                    if (PostClickRetry.afterDelay(pending, flow.pending, read, true) == PostClickRetry.AfterDelay.TAP_READ_AGAIN) tapNow(read!!.acceptNode)
                    else if (flow.pending === pending) {
                        // No ladder ran for this tap: the one of an earlier tap says nothing about it.
                        lastLadder = null
                        finish("not_dispatched:changed")
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            giveUp(pending)
        }
    }

    /**
     * A live screen profile's taps after the accept tap (schema 5, "after_accept"): each step waits for its control up to
     * its window, polling the ride app's window off the main thread, and taps it; a step that never shows ends the chain.
     */
    internal fun followUp(profileId: String?, step: Int, since: Long, height: Int) {
        val cfg = config()
        val steps = cfg.policy.profiles.firstOrNull { it.id == profileId && it.mode == app.sabbaq.core.engine.ScreenProfile.Mode.LIVE }?.afterAccept ?: return
        val s = steps.getOrNull(step) ?: return
        if (SystemClock.uptimeMillis() - since > s.withinMs || !allowed()) {
            if (step < steps.size) reportProfile(profileId!!, "differ:step$step")
            return
        }
        main.postDelayed(safe("follow_up") {
            try {
                auxPool.execute {
                    val root = activeOrFrontRideRoot(config())
                    val ok = root != null && appOf(root.packageName?.toString(), config()) != null
                    val node = if (ok) safeRead("follow_up") { ScreenProfiles.followUp(s, LiveNode(root!!), height, config().policy.tap) } else null
                    postSafe("follow_up_read") {
                        if (node != null && allowed() && isRideAppNode(node)) {
                            val method = clickLadder(node, offerTouch = false)
                            reportFollowUp(profileId!!, step, method)
                            followUp(profileId, step + 1, SystemClock.uptimeMillis(), height)
                        } else followUp(profileId, step, since, height)
                    }
                }
            } catch (_: RejectedExecutionException) {
            }
        }, FOLLOW_UP_POLL_MS)
    }

    /** Taps again while the decided offer is still on screen (PostClickRetry); the read happens off the main thread. */
    private fun retryClick(pending: PendingRide, attempt: Int, tappedAt: Long, height: Int) {
        val delays = PostClickRetry.delays(pending.provider, config().policy.timing)
        if (attempt >= delays.size || !config().policy.switches.postClickRetry) { giveUp(pending, retriesOnly = true); return }
        val wait = (tappedAt + delays[attempt] - SystemClock.uptimeMillis()).coerceAtLeast(0L)
        main.postDelayed(safe("retry") {
            if (flow.pending !== pending || !allowed()) giveUp(pending, retriesOnly = true) else try {
                readerPool.execute {
                    val cfg = config()
                    val root = activeOrFrontRideRoot(cfg)
                    val app = root?.let { appOf(it.packageName?.toString(), cfg) }
                    val read = if (root == null || app == null) null else runCatching {
                        readScreen(app, root, height, cfg, settled = true, path = "retry") {
                            RideApps.read(app, LiveNode(root), height, cfg, flow.learnedIds, { SystemClock.uptimeMillis() }, minutesSettled = true,
                                appVersion = profileVersion(app, cfg, root))
                        }
                    }.getOrNull()
                    postSafe("retry_read") {
                        val node = read?.acceptNode
                        if (node != null && allowed() && isRideAppNode(node) && PostClickRetry.sameOffer(pending, flow.pending, read)) {
                            val b = TapStyle.visible(node.bounds(), screenBounds())
                            // A gesture still held is not cancelled by the next one: the retry clicks instead (P1-3).
                            val gestureFree = SystemClock.uptimeMillis() >= gestureHeldUntil
                            val method = if (PostClickRetry.usesGesture(attempt) && gestureFree && b != null && styledGesture(b.centerX.toFloat(), b.centerY.toFloat(), b.right - b.left, b.bottom - b.top)) "gesture"
                                else clickLadder(node, fromPlan = true)
                            // The first tap of this offer that was sent: from here on it is a tap like any other.
                            val (first, profile) = if (method.startsWith(PostClickRetry.NOT_DISPATCHED)) false to null else tapSession.firstSent(pending)
                            if (first) followUp(profile, 0, SystemClock.uptimeMillis(), height)
                            listener.onClickRetried(pending, method, first)
                            retryClick(pending, attempt + 1, tappedAt, height)
                        }
                        // The card is still being rebuilt (no button read): a tap not sent yet tries the next read.
                        else if (tapSession.isUnsent(pending) && read?.acceptNode == null && flow.pending === pending) retryClick(pending, attempt + 1, tappedAt, height)
                        else giveUp(pending, retriesOnly = true)
                    }
                }
            } catch (_: RejectedExecutionException) {
                giveUp(pending, retriesOnly = true)
            }
        }, wait)
    }

    /**
     * The ride app's version, read only when the policy has screen profiles that may be limited to versions (schema 5):
     * that of the package whose [window] was read (WindowVersion), else the installed one.
     */
    internal fun profileVersion(app: RideApp, cfg: EngineConfig, window: AccessibilityNodeInfo?): String? =
        if (cfg.policy.profiles.isEmpty()) null else windowVersion.of(runCatching { window?.packageName?.toString() }.getOrNull(),
            SystemClock.elapsedRealtime()) { runCatching { TelemetryRepository.installedVersion(app.name.lowercase()) }.getOrNull() }

    private val windowVersion = WindowVersion { pkg ->
        @Suppress("DEPRECATION")
        service.packageManager.getPackageInfo(pkg, 0).versionName
    }

    /** A screen profile that applied, once per profile and outcome every few seconds (ACCEPT_LEARNED "pf:<what>:<id>"). */
    /**
     * A live screen profile's follow-up tap after the accept (schema 5, "after_accept"), reported as pf:follow (audit
     * D-08: handed to a listener method nothing implemented, every follow-up tap went unseen).
     */
    internal fun reportFollowUp(id: String, step: Int, method: String) =
        reportProfile(id, "follow:s$step.${method.lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }.take(24)}")

    internal fun reportProfile(id: String, what: String) {
        val kind = what.substringBefore(':')
        val key = "$kind:$id"
        val now = SystemClock.elapsedRealtime()
        synchronized(profileReports) {
            if (now - (profileReports[key] ?: Long.MIN_VALUE / 2) < PROFILE_REPORT_GAP_MS) return
            profileReports[key] = now
        }
        TelemetryRepository.trace(TelemetryStage.ACCEPT_LEARNED, "pf:$kind:$id".take(48),
            detail = what.substringAfter(':', "").takeIf { it.isNotEmpty() }?.let { "f=$it" })
    }
    private val profileReports = HashMap<String, Long>()

    /**
     * `executeFallbackClicks` (§8) through [TapLadder]: click, parent click, then a gesture at the node's centre, in the
     * order the policy gives (schema 5); the click holds the main thread at most the policy's "semantic_cap_ms" (schema
     * 7), a refused or late click reads the node again and clicks once more, and the gesture uses the bounds read last.
     */
    /** The whole physical screen, navigation bar included (displayMetrics leaves it out): where a touch can land. */
    /** The screen a root touch is written for: rotation changes the panel's axes, so it is read per tap. */
    internal fun rootDisplay(): RootDisplay {
        val b = screenBounds()
        val rotation = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 30) service.display?.rotation
            else @Suppress("DEPRECATION") (service.getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay.rotation
        }.getOrNull() ?: 0
        return RootDisplay(b.right - b.left, b.bottom - b.top, rotation)
    }

    internal fun screenBounds(): app.sabbaq.core.Bounds = runCatching {
        val wm = service.getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager
        if (android.os.Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.let { app.sabbaq.core.Bounds(it.left, it.top, it.right, it.bottom) }
        else android.util.DisplayMetrics().also { @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(it) }
            .let { app.sabbaq.core.Bounds(0, 0, it.widthPixels, it.heightPixels) }
    }.getOrElse {
        // displayMetrics leaves the navigation bar out: the screen is at least this, and no point below it is on screen.
        service.resources.displayMetrics.let { app.sabbaq.core.Bounds(0, 0, it.widthPixels, it.heightPixels) }
    }

    /**
     * [offerTouch]: an offer's accept tap, whose coordinate touch is aimed (TouchAim); false for a follow-up or trip-mode
     * control. [methods] the caller's own order; [fromPlan] the decided offer's tap, which takes the package's order for
     * it (EngineHooks.TAP). Any other tap takes the policy's.
     */
    fun clickLadder(node: UiNode?, point: Pair<Int, Int>? = null, offerTouch: Boolean = true, methods: List<String>? = null,
                    fromPlan: Boolean = false): String {
        val cfg = config()
        val height = service.resources.displayMetrics.heightPixels
        val started = SystemClock.uptimeMillis()
        // The built-in order as this phone's confirmations ranked it (AdaptiveTapOrder); a policy's own order is its word.
        val order = cfg.policy.tap.methods.let { m ->
            if (cfg.policy.switches.adaptiveTapOrder && m == app.sabbaq.core.engine.TapRules.DEFAULT_METHODS) app.sabbaq.core.engine.AdaptiveTapOrder.order(m) else m
        }
        val out = TapLadder.run(node, point, methods ?: tapSession.currentMethods.takeIf { fromPlan } ?: order,
            click = { cappedClick(it, cfg.policy.timing.semanticCapMs) },
            parentOk = { ScreenProfiles.parentAllowed(it, cfg.policy.tap.maxTargetShare, height) },
            gesture = { x, y, w, h -> styledGesture(x.toFloat(), y.toFloat(), w, h, offerTouch) },
            refresh = { n -> TapLadderThreads.cappedClick(tapper, cfg.policy.timing.semanticCapMs) { n.refresh() } },
            screen = screenBounds(),
            swipe = { s -> swipeAt(s, offerTouch) },
            rtl = service.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL ||
                app.sabbaq.LocaleManager.isArabic())
        // The offer's own taps only: a follow-up or directions tap no longer overwrites what the offer's report reads
        // (audit A3-07).
        if (offerTouch) {
            lastLadder = out
            lastLadderMs = SystemClock.uptimeMillis() - started
        }
        return out.method
    }

    @Volatile private var lastLadder: TapLadder.Outcome? = null
    @Volatile private var lastLadderMs = 0L

    /** The last ladder for the live accept test's result line. */
    fun lastLadderDetail(): String? = ladderDetail()

    /** The last ladder for telemetry: "a=<first click: yes|no|late>,r=<read again 0|1>,ck=<ms the ladder held>". */
    private fun ladderDetail(): String? = lastLadder?.let { o ->
        "a=${o.first?.name?.lowercase() ?: "none"},r=${if (o.refreshed) 1 else 0},ck=${lastLadderMs.coerceIn(0L, 99_999L)}"
    }

    // Two threads, up to six while a frozen ride app holds some in a click that cannot be cut (audit A3-07: two held
    // calls left every later tap waiting its cap for a thread); a seventh at once is refused (TapLadderThreads: NO).
    internal val tapper: ExecutorService = java.util.concurrent.ThreadPoolExecutor(2, 6, 30L, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.SynchronousQueue()) { runnable ->
        Thread({ urgentPriority(); runnable.run() }, "sabbaq-tap").apply { isDaemon = true }
    }

    /** One accessibility click that holds the main thread at most [capMs]; a click still running is left to the ride app. */
    internal fun cappedClick(node: UiNode, capMs: Long): TapLadder.Answer =
        TapLadderThreads.cappedClick(tapper, capMs) { node.click() }

    /**
     * On a rooted phone the reference first writes the touch into the screen (RootTap), and climbs the ladder only if that
     * fails. The shell answers later than it was asked: the ladder then runs only as RootTap.afterShell allows.
     */
    private fun rootThenLadder(node: UiNode?, point: Pair<Int, Int>?, cfg: EngineConfig, pending: PendingRide, finish: (String) -> Unit) {
        val b = node?.bounds()
        if (!RootShell.rooted || !cfg.policy.switches.rootTap || (point == null && (b == null || b.isEmpty)) || !rideAppInFront()) { finish(clickLadder(node, point, fromPlan = true)); return }
        // The button's visible part only; one wholly off the screen is left to the ladder, which sends no touch there.
        val shown = b?.let { TapStyle.visible(it, screenBounds()) }
        if (point == null && shown == null) { finish(clickLadder(node, point, fromPlan = true)); return }
        // A written touch lands on whatever is there now: aimed at the decided offer's accept control as read now (TouchAim).
        val aimed = aimOfferTouch(point?.first ?: shown!!.centerX, point?.second ?: shown!!.centerY)
        if (aimed == null) { finish(if (node != null) clickLadder(node, fromPlan = true) else "not_dispatched:off_target"); return }
        val (x, y) = aimed
        val w = if (point == null && shown != null) shown.right - shown.left else TapStyle.BLIND_WIDTH
        val h = if (point == null && shown != null) shown.bottom - shown.top else TapStyle.BLIND_HEIGHT
        app.sabbaq.fleet.FloatingBubble.letTouchesThrough()
        RootShell.tap(x, y, w, h, cfg.turboModeEnabled, rootDisplay(), cfg.policy.tap.rootWrite) { sent ->
            postSafe("root_tap") { finish(RootTap.afterShell(sent, allowed(), flow.pending === pending) ?: clickLadder(node, point, fromPlan = true)) }
        }
    }

    /** The reference's gesture: a plain 40 ms point, or with stealth gestures a jittered human-length tap (TapStyle). */
    /**
     * A slide across an accept control (audit 32-02): only with the ride app in front, its start point aimed at the decided
     * offer's control as any coordinate touch is (TouchAim), the gate checked again, and not over a held stroke.
     */
    private fun swipeAt(s: app.sabbaq.core.engine.SwipePlan.Swipe, offerTouch: Boolean): Boolean {
        if (!rideAppInFront()) return false
        if (offerTouch && aimOfferTouch(s.x1, s.y1) == null) return false
        if (offerTouch && !allowed()) return false
        app.sabbaq.fleet.FloatingBubble.letTouchesThrough()
        return runCatching {
            val (x1, y1) = TapStyle.onScreen(s.x1.toFloat(), s.y1.toFloat())
            val (x2, y2) = TapStyle.onScreen(s.x2.toFloat(), s.y2.toFloat())
            val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
            val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, s.durationMs)).build()
            val held = SystemClock.uptimeMillis() + s.durationMs
            service.dispatchGesture(gesture, object : android.accessibilityservice.AccessibilityService.GestureResultCallback() {
                override fun onCancelled(description: GestureDescription?) {
                    if (gestureHeldUntil == held) gestureHeldUntil = 0L
                    listener.onGestureCancelled()
                }
            }, main).also { if (it) gestureHeldUntil = held }
        }.getOrDefault(false)
    }

    internal fun styledGesture(x: Float, y: Float, width: Int, height: Int, offerTouch: Boolean = true): Boolean {
        val cfg = config()
        val t = TapStyle.tap(x, y, width, height, cfg.stealthGesturesEnabled, cfg.turboModeEnabled,
            gauss = { random.nextGaussian() }, uniform = { Math.random() }, plainHoldMs = cfg.policy.timing.minTapHoldMs)
        return gestureAt(t.x, t.y, t.holdMs, offerTouch)
    }
    private val random = java.util.Random()

    /** Turbo's instant tap: the saved point, 40 ms hold, then the late capture fills the report. */
    private fun turboTap(pending: PendingRide, cfg: EngineConfig, packageName: String?) {
        main.postDelayed(safe("watchdog") { watchdog(pending) }, cfg.policy.timing.watchdogMs)
        val finish = { method: String ->
            val ride = ParsedRide(clickX = pending.tapX, clickY = pending.tapY, provider = pending.provider)
            listener.onTap(ride, Decision(true, true, true, true, null), pending, method, SystemClock.elapsedRealtime() - pending.detectedAtMs)
            // A touch the system refused: the offer is then read and tapped at its button (OfferFlow.onNotDispatched).
            if (method.startsWith(PostClickRetry.NOT_DISPATCHED)) giveUp(pending)
            else if (RideApps.of(packageName, cfg.targetApp) == RideApp.JEENY) lateCapture(pending, cfg, service.resources.displayMetrics.heightPixels)
        }
        val gesture = {
            if (styledGesture(pending.tapX.toFloat(), pending.tapY.toFloat(), TapStyle.BLIND_WIDTH, TapStyle.BLIND_HEIGHT)) "turbo" else "not_dispatched:gesture_refused"
        }
        // Rooted: the reference's turbo writes the touch into the screen first (A11y 816), the gesture only if that fails.
        if (!RootShell.rooted || !cfg.policy.switches.rootTap || !rideAppInFront()) { finish(gesture()); return }
        // The saved point is touched only where an offer's accept control is now (TouchAim); else the offer is read first.
        val aimed = aimOfferTouch(pending.tapX, pending.tapY) ?: run { finish("not_dispatched:off_target"); return }
        RootShell.tap(aimed.first, aimed.second, TapStyle.BLIND_WIDTH, TapStyle.BLIND_HEIGHT, turbo = true, display = rootDisplay(), write = cfg.policy.tap.rootWrite) { sent ->
            postSafe("root_turbo") { finish(RootTap.afterShell(sent, allowed(), flow.pending === pending) ?: gesture()) }
        }
    }

    /**
     * Screen coordinates are touched only while the ride app's window is in front (RideWindow.mayTapAt), or Sabbaq's own
     * (the live accept test): never another app's.
     */
    /** Coordinates land on the ride app: its window (or Sabbaq's) is the active one, or the app window in front of all. */
    // Sabbaq's own window only while the live accept test is armed (audit H-04: a coordinate touch or a key could land on
    // Sabbaq's own screens, its settings or account deletion, whenever the driver switched to them during a tap).
    internal fun rideAppInFront(allowSelf: Boolean = app.sabbaq.service.LiveAcceptTest.isArmed()): Boolean = RideWindow.mayTapAt(
        runCatching { service.rootInActiveWindow?.packageName?.toString() }.getOrNull()) { appOf(it, config()) != null || (allowSelf && it == service.packageName) } ||
        frontRideRoot(config()) != null

    /**
     * Whether a ride-app window this pipeline can read is on screen: the active window or the app window in front. The
     * notification path (SabbaqNotificationService) leaves the offer to this pipeline then, since the window shows the
     * destination and the notification does not.
     */
    fun rideWindowInFront(): Boolean = runCatching {
        val cfg = config()
        appOf(service.rootInActiveWindow?.packageName?.toString(), cfg) != null || frontRideRoot(cfg) != null
    }.getOrDefault(false)

    /**
     * The window a learning or support sample is taken of: the one the cycle reads (the ride app's in front over the lock
     * screen or another app), and for a confirmation sample ([confirmation]) the ride app's window even behind another
     * app's, which is what the confirmation read looked at. The active window alone was the keyguard or nothing.
     */
    fun sampleRoot(confirmation: Boolean = false): AccessibilityNodeInfo? = runCatching {
        val cfg = config()
        (if (confirmation) rideAppRoot(cfg)?.first else null) ?: activeOrFrontRideRoot(cfg)
    }.getOrNull()

    /** The accept tone and buzz for an accept another path confirmed (the notification path). Main thread. */

    /** The active window's root, or — when that is not the ride app's — the ride app's window in front (lock screen, overlay). */
    internal fun activeOrFrontRideRoot(cfg: EngineConfig): AccessibilityNodeInfo? {
        val active = runCatching { service.rootInActiveWindow }.getOrNull()
        if (active != null && appOf(active.packageName?.toString(), cfg) != null) return active
        return frontRideRoot(cfg) ?: active
    }

    /**
     * The ride app's window when it is the topmost app window on screen though not the active one (RideWindow.front):
     * Jeeny's `RideBackgroundActivity` above the lock screen or above another app. Windows go topmost first by layer;
     * the search stops after [WINDOW_SEARCH_MS].
     */
    private fun frontRideRoot(cfg: EngineConfig): AccessibilityNodeInfo? {
        val deadline = SystemClock.uptimeMillis() + WINDOW_SEARCH_MS
        val windows = runCatching { service.windows }.getOrNull().orEmpty().sortedByDescending { runCatching { it.layer }.getOrDefault(0) }
        // Window by window from the top, decided as soon as RideWindow.front can decide (audit 33-03): each root is a
        // call into the system, and the windows under the first app in front were read for nothing. A system-type
        // window is still read, as a ride app's overlay can be one.
        val seen = ArrayList<RideWindow.Win>()
        for (w in windows) {
            if (SystemClock.uptimeMillis() > deadline) break
            val root = runCatching { w.root }.getOrNull()
            seen += RideWindow.Win(root?.packageName?.toString(), runCatching { w.type }.getOrNull() == AccessibilityWindowInfo.TYPE_APPLICATION)
            val last = seen.size - 1
            val isRide = { pkg: String? -> appOf(pkg, cfg) != null }
            val isSelf = { pkg: String? -> pkg == service.packageName }
            if (seen[last].pkg != null && isRide(seen[last].pkg)) return if (RideWindow.front(seen, isRide, isSelf) == last) root else null
            if (seen[last].application && !isSelf(seen[last].pkg)) return null
        }
        return null
    }

    private fun gestureAt(x: Float, y: Float, holdMs: Long = config().policy.timing.minTapHoldMs, offerTouch: Boolean = true): Boolean {
        if (!rideAppInFront()) return false
        // A touch still held is never cut by a new one (Gemini 279 #115: Android cancels the stroke under way, so the first
        // finger never completed); the ladder goes on to its next step.
        if (SystemClock.uptimeMillis() < gestureHeldUntil) return false
        // An offer's touch lands on its accept control as read now, or nowhere (TouchAim).
        val aimed = if (offerTouch) aimOfferTouch(x.toInt(), y.toInt()) ?: return false else null
        // The gate (monitoring on, disclosure accepted, licence, no forced update) again at the last moment: the aim
        // above reads the screen, and the driver may have stopped or the licence ended since the tap was decided.
        if (offerTouch && !allowed()) return false
        // A heads-up, a call or another app's bubble over the accept button would take the touch (audit 33-19): no touch
        // then; the ladder goes on to its next step, and an accessibility click reaches the button under any window.
        val (ax, ay) = aimed ?: (x.toInt() to y.toInt())
        if (offerTouch && occludedAt(ax, ay)) {
            listener.onTouchOccluded()
            return false
        }
        app.sabbaq.fleet.FloatingBubble.letTouchesThrough()
        // A stroke at a negative point, or with no duration, throws on the main thread: clamped, and built inside the guard.
        val (px, py) = TapStyle.onScreen(aimed?.first?.toFloat() ?: x, aimed?.second?.toFloat() ?: y)
        return runCatching {
            val path = Path().apply { moveTo(px, py) }
            val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, holdMs.coerceAtLeast(1L))).build()
            // Android cancelling the stroke (another window, a touch of the driver) frees the hold at once (audit 32-01):
            // the next retry no longer waits for a finger that was never down, and the cause is recorded.
            val held = SystemClock.uptimeMillis() + holdMs.coerceAtLeast(1L)
            service.dispatchGesture(gesture, object : android.accessibilityservice.AccessibilityService.GestureResultCallback() {
                override fun onCancelled(description: GestureDescription?) {
                    if (gestureHeldUntil == held) gestureHeldUntil = 0L
                    listener.onGestureCancelled()
                }
            }, main).also { if (it) gestureHeldUntil = held }
        }.getOrDefault(false)
    }

    /**
     * Whether a window above the ride app's covers ([x], [y]) (audit 33-19): any window layered over the ride app's own
     * window whose bounds hold the point, except Sabbaq's bubble, which lets touches through before each touch.
     */
    private fun occludedAt(x: Int, y: Int): Boolean = runCatching {
        val windows = service.windows
        val ride = windows.firstOrNull { w -> appOf(runCatching { w.root?.packageName?.toString() }.getOrNull(), config()) != null } ?: return false
        val rect = android.graphics.Rect()
        windows.any { w ->
            if (w.layer <= ride.layer || w.id == ride.id) return@any false
            if (runCatching { w.root?.packageName?.toString() }.getOrNull() == service.packageName) return@any false
            w.getBoundsInScreen(rect)
            rect.contains(x, y)
        }
    }.getOrDefault(false)

    /**
     * Until when the last gesture holds its finger down: a new gesture before then cancels it on Android, so its tap never
     * lifts (audit 09 P1-3: a «finger-like» hold of up to 250 ms against retries 70 ms apart).
     */
    internal var gestureHeldUntil = 0L

    /**
     * Reads the screen now and aims a coordinate touch at the decided offer's accept control (TouchAim): the point itself
     * when it is on it, the control's visible centre when the card moved, null when no accept control of that offer is on
     * screen. Sabbaq's own window (the live accept test's card) is touched where asked.
     */
    /** The package's offer while its tap command runs (main thread), for [aimOfferTouch]. */
    internal class HostOffer(val identity: Int, val decidedAtMs: Long)
    internal var hostOffer: HostOffer? = null

    /** The last touch's aim check in ms (`am`, Gemini 279 #25), sent with its tap; -1 before any. */
    @Volatile private var lastAimMs = -1L

    internal fun aimOfferTouch(x: Int, y: Int): Pair<Int, Int>? {
        val started = SystemClock.uptimeMillis()
        try { return aimOfferTouchNow(x, y) } finally { lastAimMs = SystemClock.uptimeMillis() - started }
    }

    private fun aimOfferTouchNow(x: Int, y: Int): Pair<Int, Int>? {
        val cfg = config()
        val root = activeOrFrontRideRoot(cfg) ?: return null
        val pkg = root.packageName?.toString()
        if (pkg == service.packageName) return if (app.sabbaq.service.LiveAcceptTest.isArmed()) x to y else null
        val app = appOf(pkg, cfg) ?: return null
        // Fast: the point is on the accept control and the decision is fresh (the offer cannot have changed meanwhile).
        val pending = flow.pending
        val offer = if (pending == null) hostOffer else null
        // Without a decided offer (a package that names none) nothing is fresh: the screen is read before the touch.
        val decidedMsAgo = pending?.let { SystemClock.elapsedRealtime() - it.detectedAtMs }
            ?: offer?.let { SystemClock.elapsedRealtime() - it.decidedAtMs } ?: Long.MAX_VALUE
        if (decidedMsAgo < FRESH_DECISION_MS && TouchAim.acceptAt(LiveNode(root), x, y, cfg.policy)) return x to y
        val decided = pending?.identity ?: offer?.identity ?: 0
        aimMemo.get(x, y, decided, SystemClock.elapsedRealtime(), cfg.policy.timing.aimMemoMs)?.let { return it }
        val height = service.resources.displayMetrics.heightPixels
        val readStarted = SystemClock.elapsedRealtimeNanos()
        val read = safeRead("aim") {
            // Bounded as the live read is (audit 09 P0-5): a touch waits on this read, never past the policy's parse budget.
            RideApps.read(app, LiveNode(root), height, cfg, flow.learnedIds, { SystemClock.uptimeMillis() },
                hardDeadline = SystemClock.uptimeMillis() + cfg.policy.timing.subtreeParseBudgetMs, minutesSettled = true,
                appVersion = profileVersion(app, cfg, root))
        }
        val readMs = (SystemClock.elapsedRealtimeNanos() - readStarted) / 1_000_000L
        TelemetryRepository.trace(TelemetryStage.DEVICE_INFO, TouchAim.readReason(readMs), detail = "ms=$readMs", provider = app.name.lowercase())
        val accept = read?.acceptNode?.let { runCatching { it.bounds() }.getOrNull() }
        return TouchAim.aim(x, y, accept, read?.isActiveRide == true, decided, read?.identity ?: 0, screenBounds())
            .also { aimMemo.put(x, y, decided, SystemClock.elapsedRealtime(), it) }
    }

    private val aimMemo = TouchAim.Memo()

    internal fun screenInUse(): Boolean = runCatching {
        (service.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager).isInteractive &&
            !(service.getSystemService(android.content.Context.KEYGUARD_SERVICE) as android.app.KeyguardManager).isKeyguardLocked
    }.getOrDefault(true)

    /** `quickScanForOfferSignal`: an offer word within depth 4, 8 children per node, no time budget. */
    internal fun quickScan(node: AccessibilityNodeInfo, depth: Int, budget: IntArray = intArrayOf(QUICK_SCAN_NODES)): Boolean {
        // On the main thread: depth 4 and 8 children allowed 4,681 nodes; a node budget bounds it (audit 02 M-04).
        if (depth > 4 || budget[0]-- <= 0) return false
        val label = runCatching { (node.text?.toString() ?: node.contentDescription?.toString() ?: "").lowercase() }.getOrDefault("")
        if (label.isNotBlank() && probeWords().any { it in label }) return true
        for (i in 0 until minOf(runCatching { node.childCount }.getOrDefault(0), 8)) {
            if (budget[0] <= 0) return false
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            if (quickScan(child, depth + 1, budget)) return true
        }
        return false
    }

    /**
     * Late capture (§10): 60 ms after the tap, a bounded re-read fills the destination for the report. The root read and
     * the walk run on the reader pool, so the main thread stays free for the click retries (the late fields are volatile).
     */
    private fun lateCapture(pending: PendingRide, cfg: EngineConfig, height: Int) {
        main.postDelayed(safe("late_capture") {
            try {
                auxPool.execute {
                    val root = activeOrFrontRideRoot(cfg)
                        ?.takeIf { appOf(it.packageName?.toString(), cfg) == RideApp.JEENY } ?: return@execute
                    val deadline = SystemClock.uptimeMillis() + cfg.policy.timing.lateCaptureBudgetMs
                    // Through the live package and the screen profiles like every read of the cycle: a version fixed only
                    // by a live profile still fills the destination the exclude-zone alert needs.
                    val late = readScreen(RideApp.JEENY, root, height, cfg, settled = true, budgetMs = cfg.policy.timing.lateCaptureBudgetMs,
                        collectAddresses = true, path = "late") {
                        RideApps.read(RideApp.JEENY, LiveNode(root), height, cfg, flow.learnedIds, { SystemClock.uptimeMillis() },
                            hardDeadline = deadline, collectAddresses = true, minutesSettled = true,
                            appVersion = profileVersion(RideApp.JEENY, cfg, root), onProfile = ::reportProfile)
                    } ?: return@execute
                    if (pending.latePrice == null) pending.latePrice = late.price
                    if (pending.lateDestination == null) pending.lateDestination = late.destination
                }
            } catch (_: RejectedExecutionException) {
            }
        }, cfg.policy.timing.lateCaptureDelayMs)
    }

    /**
     * One final reading of the active window when the watchdog fires: the trip screen means the tap
     * was accepted even if no full-window frame confirmed it in time (common without root, where the
     * accept tap jumps straight to the trip screen). Returns Inconclusive when the window cannot be
     * read or is not the ride app, so a tap that never took is never counted as accepted.
     */
    private fun verifyActiveWindow(): PostAcceptOutcome {
        val cfg = config()
        val root = rideAppRoot(cfg)?.first ?: return PostAcceptOutcome.Inconclusive
        val app = appOf(root.packageName?.toString(), cfg) ?: return PostAcceptOutcome.Inconclusive
        return verifyOn(root, app)
    }

    /**
     * The ride app's window: the active one when it is the ride app's, else the first of the screen's windows that is
     * (RideWindow.pick, exact packages only), looked for at most [WINDOW_SEARCH_MS]; null when none is on screen. The
     * flag says the window is behind another app's: such a read may only confirm a trip (RideWindow.usable).
     */
    internal fun rideAppRoot(cfg: EngineConfig): Pair<AccessibilityNodeInfo, Boolean>? {
        val active = runCatching { service.rootInActiveWindow }.getOrNull()
        val deadline = SystemClock.uptimeMillis() + WINDOW_SEARCH_MS
        val roots = ArrayList<AccessibilityNodeInfo?>()
        if (active == null || appOf(active.packageName?.toString(), cfg) == null) {
            for (w in runCatching { service.windows }.getOrNull().orEmpty()) {
                if (SystemClock.uptimeMillis() > deadline) break
                roots += runCatching { w.root }.getOrNull()
            }
        }
        return when (val i = app.sabbaq.core.engine.RideWindow.pick(active?.packageName?.toString(),
            roots.map { it?.packageName?.toString() }) { appOf(it, cfg) != null }) {
            null -> null
            RideWindow.ACTIVE -> active?.let { it to false }
            else -> roots[i]?.let { it to true }
        }
    }

    /** A screen profile's after-tap signals apply only to its own ride app and versions, so both are passed (schema 5). */
    private fun verifyOn(root: AccessibilityNodeInfo, app: RideApp?): PostAcceptOutcome = runCatching {
        val cfg = config()
        app?.let { RemoteEngine.verify(it, profileVersion(it, cfg, root), LiveNode(root), cfg) }
            ?: PostAcceptVerifier.verify(LiveNode(root), cfg.policy, app, app?.let { profileVersion(it, cfg, root) })
    }.getOrDefault(PostAcceptOutcome.Inconclusive)

    /** The driver's option: taps the confirmed trip's directions once; stops if the ride app is left. */
    internal fun openDirections(attempt: Int, accepted: RideApp?) {
        if (attempt >= DirectionsButton.DELAYS_MS.size) { startTripMode(accepted); return }
        main.postDelayed(safe("directions") {
            try {
                auxPool.execute {
                    val root = activeOrFrontRideRoot(config())
                    val app = root?.let { appOf(it.packageName?.toString(), config()) }
                    // The other ride app's window in front for a moment: the next try finds the accepted app's.
                    val mine = DirectionsButton.searches(app, accepted)
                    val button = if (root == null || app == null || !mine) null else runCatching { DirectionsButton.find(LiveNode(root), app, config().policy) }.getOrNull()
                    postSafe("directions_read") {
                        when {
                            // The gate shut since the accept (audit H-08): no tap, and no trip mode after it.
                            !allowed() -> Unit
                            app == null -> startTripMode(accepted)
                            button != null -> { clickLadder(button, offerTouch = false); startTripMode(accepted) }
                            attempt + 1 >= DirectionsButton.DELAYS_MS.size -> {
                                if (mine) root?.let { listener.onDirectionsMissing(app, LiveNode(it)) }
                                startTripMode(accepted)
                            }
                            else -> openDirections(attempt + 1, accepted)
                        }
                    }
                }
            } catch (_: RejectedExecutionException) {
            }
        }, DirectionsButton.DELAYS_MS[attempt])
    }

    internal fun startTripMode(accepted: RideApp?) {
        if (accepted != null && allowed() && config().tripModeEnabled && config().policy.switches.tripMode) tripMode.start(accepted, config().policy)
    }

    /** The method that sent the pending tap, for the learned order (AdaptiveTapOrder). */
    @Volatile private var tappedBy: Pair<PendingRide, String>? = null

    private fun handleOutcome(outcome: PendingOutcome) {
        // Only a tap the ride app confirmed or plainly let go counts; a new offer over it says nothing of the method.
        tappedBy?.takeIf { it.first === outcome.pending }?.let { (_, method) ->
            tappedBy = null
            val confirmed = when (outcome) {
                is PendingOutcome.Confirmed -> true
                is PendingOutcome.Disappeared, is PendingOutcome.ConfirmationTimeout -> false
                is PendingOutcome.NewOfferAppeared -> null
            }
            if (confirmed != null) {
                app.sabbaq.core.engine.AdaptiveTapOrder.record(method, confirmed)
                app.sabbaq.Settings.adaptiveTapCounts = app.sabbaq.core.engine.AdaptiveTapOrder.export()
            }
        }
        if (outcome is PendingOutcome.Confirmed) {
            playAcceptTone()
            val accepted = RideApp.entries.firstOrNull { it.name.equals(outcome.pending.provider, ignoreCase = true) }
            if (config().autoOpenMaps) openDirections(0, accepted) else startTripMode(accepted)
        }
        listener.onPendingOutcome(outcome)
    }

    /** The accept tone and buzz, shared with the notification accept (AcceptFeedback). */
    internal fun playAcceptTone() = app.sabbaq.service.AcceptFeedback.play(service)

    /**
     * The reference's warm-up when the service connects: one 1 ms stroke in the screen's corner, so that the first
     * accept gesture does not pay the gesture path's first use. It is the one touch sent whatever window is in front
     * (RideWindow.mayTapAt guards the others): the corner is the status bar's, where a touch does nothing.
     */
    private fun warmUpGesture() {
        val gesture = runCatching {
            GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(1f, 1f) }, 0L, 1L)).build()
        }.getOrNull() ?: return
        main.post { runCatching { service.dispatchGesture(gesture, null, null) } }
    }

    /** Only the watched ride apps' own windows are read or tapped (the reference engine's routing, §5). */
    internal fun appOf(packageName: String?, cfg: EngineConfig): RideApp? = RideApps.of(packageName, cfg.targetApp)

    private fun isRideAppNode(node: UiNode): Boolean =
        (node as? LiveNode)?.let { appOf(it.packageName, config()) != null } ?: true

    internal companion object {
        /** A decision this recent is the offer still on screen; an older one is checked by a full read (TouchAim). */
        const val FRESH_DECISION_MS = 1_500L
        /** The most nodes a main-thread offer probe walks (quickScan, the paused reminder's check). */
        const val QUICK_SCAN_NODES = 80
        const val PROFILE_REPORT_GAP_MS = 5_000L
        const val FOLLOW_UP_POLL_MS = 120L
        /** The longest a confirmation read looks through the screen's windows for the ride app's. */
        const val WINDOW_SEARCH_MS = 40L
        val NOISE_WIDGETS = listOf("scrollbar", "edittext", "progressbar", "seekbar", "switch", "toast")
        /** Screens read for the package's host kept for its taps. */
        const val HOST_READS = 8
        /** How long the map seen in front may be brought back by the package (trip mode lasts seconds). */
        const val HOST_FRONT_MS = 5 * 60_000L
        /** The package's telemetry: a reason prefixed "host_" and a detail in the server's own shape, no free text. */
        /** How deep the package's answers may nest in one main-thread call before the rest wait a turn (audit A3-04). */
        const val HOST_MAX_DEPTH = 4
        /** Commands one answer may carry, and the package's timers waiting at once (a frame uses a handful of each). */
        const val HOST_MAX_CMDS = 32
        const val HOST_MAX_TIMERS = 16
        const val HOST_IDLE_RELEASE_MS = 30_000L
        /** How soon an input the package could not take yet is sent again: one turn of a read on the isolate. */
        const val HOST_RETRY_MS = 5L
        const val LOCATION_CHECK_MS = 15_000L
        val HOST_REASON = Regex("^host_[a-z0-9_.:-]{1,43}$")
        val HOST_DETAIL = Regex("^[a-z0-9_.:=,-]{1,96}$")
    }

    // The offer-signal words of the live policy ("host.offer_signal"), lower-cased once per policy.
    @Volatile private var probeCache: Pair<app.sabbaq.core.engine.EnginePolicy, List<String>>? = null
    private fun probeWords(): List<String> {
        val policy = config().policy
        probeCache?.let { (p, words) -> if (p === policy) return words }
        return policy.list("host.offer_signal").map { it.lowercase() }.also { probeCache = policy to it }
    }
}
