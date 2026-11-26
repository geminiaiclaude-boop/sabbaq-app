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
    private val service: AccessibilityService,
    private val config: () -> EngineConfig,
    private val allowed: () -> Boolean,
    private val listener: Listener,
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

    private val main = Handler(Looper.getMainLooper())
    private val zones = app.sabbaq.core.engine.zones.ZoneEngine(app.sabbaq.service.zones.ZoneStore,
        app.sabbaq.service.zones.ZoneStore.lookups) { System.nanoTime() }
    // The flow and every frame time run on the elapsed clock: a wall-clock correction while an offer was handled
    // stretched turbo's blind hold and the same-ride cooldown, or ended a pending tap early. Wall time only in reports.
    private val flow = OfferFlow({ SystemClock.elapsedRealtime() }, zones = zones)

    /**
     * The read a destination's lookup is waited for (zone hold): read at once when its lookup ends, the hold's delay being
     * only the longest wait (audit 09 P1-5: the wait was the whole 250 ms, up to three times, whenever the answer came).
     */
    private class ZoneWake(val key: String, val before: ReadFrame, val sinceMs: Long)
    @Volatile private var zoneWake: ZoneWake? = null

    init {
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
    private val readerPool: ExecutorService = Executors.newFixedThreadPool(2) { runnable ->
        Thread({ Process.setThreadPriority(-4); runnable.run() }, "sabbaq-reader").apply { isDaemon = true }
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

    fun onConnected() {
        main.removeCallbacks(locationCheck)
        locationCheck.run()
        corridorJob?.cancel()
        corridorJob = app.sabbaq.service.zones.ZoneWarmer.corridorLoop(config, allowed)
        app.sabbaq.service.AcceptFeedback.attach(service)
        app.sabbaq.service.AcceptFeedback.warmUp()
        warmUpGesture()
        RootShell.checkAsync()
        runCatching { readerPool.execute { runCatching { app.sabbaq.core.engine.ReaderWarmup.run(config()) } } }
    }

    /** Set first thing in [onDestroy]: a read or root answer that lands after it does nothing (audit A3-07). */
    @Volatile private var destroyed = false

    fun onDestroy() {
        destroyed = true
        app.sabbaq.service.zones.ZoneStore.onSettled = null
        locationTracker.stop()
        corridorJob?.cancel()
        corridorJob = null
        tripMode.stop()
        main.removeCallbacksAndMessages(null)
        synchronized(bookingLock) { inFlight.forEach { it.set(true) }; inFlight.clear(); bookedFrame = null }
        readerPool.shutdownNow()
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
        val hosts = RemoteEngine.hosts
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
        val type = event.eventType
        if (type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val now = SystemClock.elapsedRealtime()
        val contentChange = type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        if (contentChange && flow.pending == null && synchronized(bookingLock) { bookedFrame != null }) return
        if (contentChange && flow.pending == null && !flow.lastRootReadWasActiveRide) {
            if (!allowed()) return
            if (!config().instantTurbo) {
                bookRootRead(ReadFrame(now))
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
                put("x", cfg.clickX ?: 0); put("y", cfg.clickY ?: 0); put("provider", turboApp?.name?.lowercase() ?: "jeeny"); put("seen", seen)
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
        try {
            readerPool.execute { runBookedRead(frame, abort, cfg, height) }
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
        EnginePolicyRepository.readerFailed()
        null
    }

    private fun runBookedRead(frame: ReadFrame, abort: AbortFlag, cfg: EngineConfig, height: Int) {
        val start = SystemClock.uptimeMillis()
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
            root = if (flow.pending != null) rideAppRoot(cfg)?.also { (_, behind) -> fromBackground = behind }?.first
                else activeOrFrontRideRoot(cfg)
            val app = root?.let { appOf(it.packageName?.toString(), cfg) }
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
                            appVersion = version, onProfile = ::reportProfile)
                    }.onFailure { EnginePolicyRepository.readerFailed() }.getOrNull()
                    // In shadow the remote engine reads the same screen afterwards, off this thread, and only compares.
                    if (parsed?.aborted != true) RemoteEngine.shadow(app, version, height, LiveNode(root), settled, parsed, cfg)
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
    private fun postSafe(where: String, delayMs: Long = 0L, work: () -> Unit) { main.postDelayed(safe(where, work), delayMs) }

    /** [work] as a main-thread Runnable whose throw is reported instead of killing the process (postSafe). */
    private fun safe(where: String, work: () -> Unit) = Runnable {
        if (destroyed) return@Runnable
        try { work() } catch (e: Throwable) {
            TelemetryRepository.trace(TelemetryStage.TREE_REJECTED, "engine_throw:$where".take(48), detail = app.sabbaq.ErrorWhere.of(e))
            EnginePolicyRepository.readerFailed()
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
            if (!waiting && ride?.acceptNode != null) {
                val pre = runCatching { app.sabbaq.core.engine.DecisionEngine.decide(ride, config(), ride.provider == "bolt", zones) }.getOrNull()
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
                waits = frame.waits.arrived(result.parsed, elapsed))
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
                             waits: app.sabbaq.core.engine.WaitLog = app.sabbaq.core.engine.WaitLog()) {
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
            if (parsed?.acceptNode != null && parsed?.price == null && app.sabbaq.core.engine.FramePlan.fareMatters(cfg) && cfg.policy.switches.partialReread) parsed = null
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
                else scheduleTap(action, detectedAtMs, cfg, height, app == RideApp.JEENY, waits.detail(parseMs, action.pending.delayMs))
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
    private val hostReadAt = HashMap<String, Long>()
    /** The reads of [hostReads] taken of the ride app's window behind another app's. */
    private val hostBehind = HashSet<String>()
    private val hostReads = object : LinkedHashMap<String, List<UiNode>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<UiNode>>?) = size > HOST_READS
    }
    private val hostTimers = HashMap<String, Runnable>()

    /**
     * The package's screens (up to [HOST_READS] trees of live nodes) and the last event's node are let go once no event
     * came for [HOST_IDLE_RELEASE_MS] and no timer of the package waits (audit M-03: they were kept until the service
     * ended, through every stop of monitoring), or at once when the gate closed on the package's waits.
     */
    private fun releaseHostScreens() {
        hostSource = null
        synchronized(hostReads) { hostReads.clear(); hostReadAt.clear(); hostBehind.clear() }
    }

    private val releaseIdleHost: Runnable = object : Runnable {
        override fun run() {
            if (hostTimers.isEmpty()) releaseHostScreens() else main.postDelayed(this, HOST_IDLE_RELEASE_MS)
        }
    }

    /** Drops every pending timer of the package (main thread). */
    private fun clearHostTimers() {
        hostTimers.values.forEach(main::removeCallbacks)
        hostTimers.clear()
    }
    /** The known map the phone saw in front for the package, and when: the only other app it may bring back. */
    @Volatile private var hostMap: String? = null
    @Volatile private var hostMapAtMs = 0L
    @Volatile private var hostSource: AccessibilityNodeInfo? = null

    private fun hostEvent(event: AccessibilityEvent) {
        // Only a ride app's events reach the package; another app's window is never handed to it.
        if (RideApps.of(event.packageName?.toString(), app.sabbaq.core.engine.TargetApp.BOTH) == null) return
        hostSource = event.source
        main.removeCallbacks(releaseIdleHost)
        main.postDelayed(releaseIdleHost, HOST_IDLE_RELEASE_MS)
        val cfg = config()
        // The event's time on the elapsed clock the package runs on (eventTime is the uptime clock's).
        val eventAt = SystemClock.elapsedRealtime() - (SystemClock.uptimeMillis() - event.eventTime).coerceAtLeast(0L)
        // Turbo's instant tap is decided in the package: it is told what the phone's own turbo looks at (audit 10 UPG-05).
        val turbo = cfg.instantTurbo && screenInUse()
        val seen = turbo && hostSource?.let { runCatching { quickScan(it, 0) }.getOrDefault(false) } == true
        hostSend(kotlinx.serialization.json.buildJsonObject {
            put("e", "event"); put("type", event.eventType); put("pkg", event.packageName?.toString()); put("t", System.currentTimeMillis())
            put("tm", eventAt); put("src", hostSource != null)
            // A rooted phone writes the touch first, as the phone's own taps do (RootTap; audit 10 UPG-05).
            put("root", RootShell.rooted && cfg.policy.switches.rootTap)
            if (cfg.instantTurbo) { put("lit", turbo); put("seen", seen) }
        })
    }

    /** [input] with the phone's elapsed clock: the package's waits run on it, not on the wall clock (audit 10 UPG-07). */
    private fun stamped(input: kotlinx.serialization.json.JsonObject): kotlinx.serialization.json.JsonObject =
        kotlinx.serialization.json.JsonObject(input + ("mono" to kotlinx.serialization.json.JsonPrimitive(SystemClock.elapsedRealtime())))

    /**
     * Hands [input] to the package's host and carries out its commands, in the order the package gave them (HostOrder).
     * An input the package could not take yet waits behind the ones before it (HostBacklog) and is sent again; one that
     * was sent and got no answer is not (the package may have acted on it).
     */
    private fun hostSend(input: kotlinx.serialization.json.JsonObject) {
        // A command's answer (a tap's result, a refusal) goes back to the package at once, inside the same call; a
        // package looping on them would nest without end on the main thread. Past [HOST_MAX_DEPTH] the answer goes on the
        // next turn of the main thread instead (audit A3-04).
        if (hostDepth >= HOST_MAX_DEPTH) { postSafe("host") { if (RemoteEngine.hosts) hostSend(input) }; return }
        val stampedInput = stamped(input)
        if (!hostBacklog.isEmpty) { hostBacklog.add(stampedInput); return }
        if (!hostCall(stampedInput)) { hostBacklog.add(stampedInput); main.removeCallbacks(hostDrain); main.postDelayed(hostDrain, HOST_RETRY_MS) }
    }

    /** One call on the main thread; false when the package could not take it yet. */
    private fun hostCall(input: kotlinx.serialization.json.JsonObject): Boolean {
        val cfg = config()
        hostDepth++
        try {
            return when (val r = RemoteEngine.host(input, cfg)) {
                is RemoteEngine.HostCall.Answer -> { hostApply(r.json, cfg); true }
                RemoteEngine.HostCall.Busy -> false
                RemoteEngine.HostCall.Lost -> true
            }
        } finally {
            hostDepth--
        }
    }

    /** The inputs that waited, sent again in order while the package takes them. */
    private val hostDrain: Runnable = object : Runnable {
        override fun run() {
            if (destroyed) return
            if (!RemoteEngine.hosts) { hostBacklog.clear(); return }
            while (true) {
                val next = hostBacklog.first() ?: break
                if (!hostCall(next)) { main.postDelayed(this, HOST_RETRY_MS); break }
                hostBacklog.removeFirst()
            }
        }
    }

    /** An answer of the package: run now in its order, or held until the answer before it comes (HostOrder). */
    private fun hostApply(answer: kotlinx.serialization.json.JsonObject, cfg: EngineConfig) {
        val ready = hostOrder.offer(answer)
        ready.forEach { hostRun(it, cfg) }
        if (hostOrder.waiting) { main.removeCallbacks(hostFlush); main.postDelayed(hostFlush, RemoteEngine.READ_TIMEOUT_MS) }
        else main.removeCallbacks(hostFlush)
    }

    /** The answer the held ones waited for did not come within a read's time: it was lost, and they run as they are. */
    private val hostFlush: Runnable = Runnable {
        if (destroyed || !RemoteEngine.hosts) { hostOrder.clear(); return@Runnable }
        val cfg = config()
        hostOrder.flush().forEach { hostRun(it, cfg) }
    }
    private val hostOrder = HostOrder()
    private val hostBacklog = HostBacklog()
    private var hostDepth = 0

    private fun hostRun(answer: kotlinx.serialization.json.JsonObject, cfg: EngineConfig) {
        val all = answer["cmds"] as? kotlinx.serialization.json.JsonArray ?: return
        // A package answering with hundreds of commands holds the main thread: the first [HOST_MAX_CMDS] run (audit A2-05).
        if (all.size > HOST_MAX_CMDS) TelemetryRepository.trace(TelemetryStage.UPDATE_STATE, "rc_host_cmds_cut", detail = "n=${all.size}")
        val cmds = all.take(HOST_MAX_CMDS)
        for (c in cmds) runCatching { hostCommand(c as kotlinx.serialization.json.JsonObject, cfg) }.onFailure {
            TelemetryRepository.trace(TelemetryStage.UPDATE_STATE, "rc_host_cmd_fail", detail = app.sabbaq.ErrorWhere.of(it))
        }
    }

    /**
     * A screen read handed to the package off the main thread (audit A2-01): decoding up to 2000 nodes takes longer than
     * the main thread's hook budget, so it gets a read's budget on the read thread; its commands run on the main thread.
     */
    private fun hostDeliverRead(input: kotlinx.serialization.json.JsonObject) {
        if (!RemoteEngine.hosts) return
        val cfg = config()
        val answer = (RemoteEngine.host(stamped(input), cfg, RemoteEngine.READ_TIMEOUT_MS, onMain = false) as? RemoteEngine.HostCall.Answer)?.json ?: return
        postSafe("host") {
            if (!RemoteEngine.hosts) return@postSafe
            hostApply(answer, cfg)
            // The main thread's inputs that waited behind this read go now.
            if (!hostBacklog.isEmpty) { main.removeCallbacks(hostDrain); main.post(hostDrain) }
        }
    }

    /** Posts [input] to the package from any thread, on the main thread where its commands run. */
    private fun hostPost(input: kotlinx.serialization.json.JsonObject) { postSafe("host") { if (RemoteEngine.hosts) hostSend(input) } }

    private fun kotlinx.serialization.json.JsonObject.s(k: String) = (this[k] as? kotlinx.serialization.json.JsonPrimitive)?.content
    private fun kotlinx.serialization.json.JsonObject.i(k: String) = s(k)?.toDoubleOrNull()?.toInt()
    private fun kotlinx.serialization.json.JsonObject.o(k: String) = this[k] as? kotlinx.serialization.json.JsonObject
    private fun hostNode(c: kotlinx.serialization.json.JsonObject): UiNode? = c.s("read")?.let { hostReads[it] }?.getOrNull(c.i("node") ?: -1)
    private fun hostApp(name: String?) = RideApp.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }

    private fun hostCommand(c: kotlinx.serialization.json.JsonObject, cfg: EngineConfig) {
        val id = c.s("id") ?: ""
        // An acting command runs only while the gate is open, as the phone's own taps (HostGate).
        val endsWatch = c.s("c") == "watch" && (c["pkgs"] as? kotlinx.serialization.json.JsonArray).isNullOrEmpty()
        if (!HostGate.mayRun(c.s("c"), allowed(), endsWatch)) {
            HostGate.refusal(c.s("c"), id)?.let { hostSend(it) }
            return
        }
        when (c.s("c")) {
            "read" -> {
                val max = (c.i("max") ?: 2000).coerceIn(50, 4000)
                val window = c.s("window")
                // Taken on the main thread when the command arrives: the reader thread never reads the field the next
                // event replaces (audit M-03).
                val source = hostSource
                val work = {
                    var behind = false
                    val root = when (window) {
                        "source" -> source
                        "ride" -> rideAppRoot(cfg)?.also { behind = it.second }?.first
                        else -> activeOrFrontRideRoot(cfg)
                    }
                    val pkg = root?.packageName?.toString()
                    // A ride app's window only: of another app the package learns its kind (a known map, the system, other),
                    // never its name or content; a map in front is remembered here, the only app it may bring back.
                    val rideWindow = RideApps.of(pkg, app.sabbaq.core.engine.TargetApp.BOTH) != null
                    val front = when {
                        pkg == null || rideWindow -> null
                        MapApps.isMap(service, pkg) -> "map".also { hostMap = pkg; hostMapAtMs = SystemClock.uptimeMillis() }
                        MapApps.isSystem(service, pkg) -> "system"
                        else -> "other"
                    }
                    val encoded = if (!rideWindow) null else root?.let { runCatching { app.sabbaq.core.engine.remote.EngineCode.encodeTree(LiveNode(it), max) }.getOrNull() }
                    if (encoded != null) synchronized(hostReads) {
                        hostReads[id] = encoded.second
                        hostReadAt[id] = SystemClock.elapsedRealtime()
                        hostReadAt.keys.retainAll(hostReads.keys)
                        if (behind) hostBehind += id else hostBehind -= id
                        hostBehind.retainAll(hostReads.keys)
                    }
                    kotlinx.serialization.json.buildJsonObject {
                        put("e", "read"); put("id", id); if (rideWindow) put("pkg", pkg); front?.let { put("front", it) }
                        // Behind another app's window: it may only confirm a trip (RideWindow.usable; audit 10 UPG-05).
                        if (behind) put("bg", true)
                        appOf(root?.packageName?.toString(), cfg)?.let { a -> profileVersion(a, cfg, root)?.let { put("ver", it) } }
                        // As an array inside the input, not a string inside it (audit 10 UPG-06): the package reads it once.
                        encoded?.let { put("tree", @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class) kotlinx.serialization.json.JsonUnquotedLiteral(it.first)) }
                    }
                }
                // The pool shut with the service: no read, and no false «command failed» report (audit F-08).
                if (c.s("async") == "false") hostSend(work()) else try { readerPool.execute { hostDeliverRead(work()) } } catch (_: RejectedExecutionException) {}
            }
            "tap" -> {
                val node = synchronized(hostReads) { hostNode(c) }
                val x = c.i("x"); val y = c.i("y")
                val point = if (x != null && y != null && x >= 0 && y >= 0) x to y else null
                // The package's offer for this tap (its identity and how long ago it was decided): the coordinate touch is
                // aimed at that offer, as the phone's own (audit A3-06: with no flow here every touch passed as fresh).
                // Never fresher than the phone's own read it names (audit 09 P2-3: a package answering «age» 0 passed every
                // touch as fresh); a tap that names no read keeps the package's age.
                hostOffer = c.i("identity")?.let { identity ->
                    val told = SystemClock.elapsedRealtime() - (c.s("age")?.toLongOrNull()?.coerceAtLeast(0L) ?: Long.MAX_VALUE / 2)
                    val read = c.s("read")?.let { synchronized(hostReads) { hostReadAt[it] } }
                    HostOffer(identity, if (read != null) minOf(read, told) else told)
                }
                // A node of a window behind another app's is never tapped, whatever the package says (RideWindow.usable;
                // audit 10 UPG-05: a package not aware of it would tap an offer under a messenger or a map).
                if (node != null && c.s("read")?.let { synchronized(hostReads) { it in hostBehind } } == true) {
                    hostOffer = null
                    hostSend(kotlinx.serialization.json.buildJsonObject { put("e", "tapped"); put("id", id); put("method", "not_dispatched:background") })
                    return
                }
                // A node the package names is a ride app's for every method, not only the click (audit A3-06).
                if (node != null && !hostRideAppNode(node, cfg)) {
                    hostOffer = null
                    hostSend(kotlinx.serialization.json.buildJsonObject { put("e", "tapped"); put("id", id); put("method", "not_dispatched:foreign_node") })
                    return
                }
                val method = try { when (c.s("method")) {
                    "semantic" -> when (if (node != null && hostRideAppNode(node, cfg)) cappedClick(node, cfg.policy.timing.semanticCapMs) else TapLadder.Answer.NO) {
                        TapLadder.Answer.YES -> "semantic"
                        // Held by the ride app past the cap, it may still land: the package waits for it as the phone does.
                        TapLadder.Answer.LATE -> app.sabbaq.core.engine.remote.AcceptHost.SEMANTIC_LATE
                        TapLadder.Answer.NO -> "not_dispatched:semantic"
                    }
                    "gesture" -> {
                        val at = point ?: node?.bounds()?.let { TapStyle.visible(it, screenBounds()) }?.let { it.centerX to it.centerY }
                        when {
                            // A gesture still held is not cancelled by the next one: the button is clicked instead (P1-3).
                            node != null && SystemClock.uptimeMillis() < gestureHeldUntil -> clickLadder(node, fromPlan = true)
                            at != null && styledGesture(at.first.toFloat(), at.second.toFloat(), c.i("w") ?: TapStyle.BLIND_WIDTH, c.i("h") ?: TapStyle.BLIND_HEIGHT) -> "gesture"
                            else -> "not_dispatched:gesture"
                        }
                    }
                    "root" -> {
                        val at = point ?: node?.bounds()?.let { TapStyle.visible(it, screenBounds()) }?.let { it.centerX to it.centerY }
                        // A written touch lands on whatever is in front: only with the ride app there (RideWindow.mayTapAt).
                        val aimed = at?.let { aimOfferTouch(it.first, it.second) }
                        if (aimed == null || !RootShell.rooted || !rideAppInFront()) { "not_dispatched:root" } else {
                            RootShell.tap(aimed.first, aimed.second, c.i("w") ?: TapStyle.BLIND_WIDTH, c.i("h") ?: TapStyle.BLIND_HEIGHT, cfg.turboModeEnabled, rootDisplay()) { sent ->
                                hostPost(kotlinx.serialization.json.buildJsonObject { put("e", "tapped"); put("id", id); put("method", if (sent) "root" else "not_dispatched:root") })
                            }
                            return
                        }
                    }
                    else -> {
                        // This command's own methods, for this tap only (audit A2-19: they were left for every later tap).
                        val methods = (c["methods"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                            ?.filter { it in setOf("semantic", "parent", "gesture") }?.takeIf { it.isNotEmpty() }
                        if (node != null && !hostRideAppNode(node, cfg)) "not_dispatched:foreign_node" else clickLadder(node, point, methods = methods)
                    }
                } } finally { hostOffer = null }
                hostSend(kotlinx.serialization.json.buildJsonObject { put("e", "tapped"); put("id", id); put("method", method) })
            }
            "refresh" -> {
                val node = synchronized(hostReads) { hostNode(c) }
                val ok = node != null && TapLadderThreads.cappedClick(tapper, cfg.policy.timing.semanticCapMs) { node.refresh() } == TapLadder.Answer.YES
                hostSend(kotlinx.serialization.json.buildJsonObject { put("e", "refreshed"); put("id", id); put("ok", ok) })
            }
            "timer" -> {
                hostTimers.remove(id)?.let(main::removeCallbacks)
                // At most [HOST_MAX_TIMERS] waiting at once: a package that sets timers without end does not fill the
                // main thread's queue (audit A2-05).
                if (hostTimers.size >= HOST_MAX_TIMERS) {
                    TelemetryRepository.trace(TelemetryStage.UPDATE_STATE, "rc_host_timers_full")
                    return
                }
                val r = Runnable {
                    hostTimers.remove(id)
                    // The gate closed meanwhile (stop, licence, a notification accept): the package's waits end here.
                    if (!HostGate.timerFires(allowed())) {
                        clearHostTimers()
                        releaseHostScreens()
                        // Told, so the package does not wait for these timers for ever (audit A2-01).
                        if (RemoteEngine.hosts) hostSend(kotlinx.serialization.json.buildJsonObject { put("e", "reset") })
                        return@Runnable
                    }
                    if (RemoteEngine.hosts) hostSend(kotlinx.serialization.json.buildJsonObject { put("e", "timer"); put("id", id) })
                }
                hostTimers[id] = r
                main.postDelayed(r, (c.i("ms") ?: 0).toLong().coerceIn(0L, 120_000L))
            }
            "cancel" -> hostTimers.remove(id)?.let(main::removeCallbacks)
            "forget" -> synchronized(hostReads) { hostReads.remove(c.s("read") ?: id) }
            "zones" -> {
                val nodes = synchronized(hostReads) { c.s("read")?.let { hostReads[it] } }.orEmpty()
                val ride = c.o("ride")?.let { app.sabbaq.core.engine.remote.EngineCode.rideFrom(it, nodes) } ?: return
                val accepted = c.s("accepted") != "false"
                try {
                    readerPool.execute {
                        val zone = runCatching { zones.evaluate(ride, cfg, accepted, null) }.getOrNull()
                        hostPost(kotlinx.serialization.json.buildJsonObject {
                            put("e", "zones"); put("id", id); zone?.rejectReason?.let { put("reject", it) }; zone?.diagnostic?.let { put("diag", it) }
                        })
                    }
                } catch (_: RejectedExecutionException) {
                }
            }
            "report" -> hostReport(c)
            "telemetry" -> {
                val reason = c.s("reason")?.takeIf { HOST_REASON.matches(it) } ?: "host_bad_reason"
                val detail = c.s("detail")?.takeIf { HOST_DETAIL.matches(it) }
                TelemetryRepository.trace(TelemetryStage.entries.firstOrNull { it.name == c.s("stage") } ?: TelemetryStage.UPDATE_STATE, reason, detail = detail)
            }
            "directions" -> openDirections(0, hostApp(c.s("app")))
            "trip_mode" -> startTripMode(hostApp(c.s("app")))
            // Raw steps for the package's own after-accept: open an app, press back or home, watch another app's windows.
            "launch" -> {
                val pkgs = (c["pkgs"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.orEmpty()
                val flags = if (c.s("front") == "reorder") android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    else android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
                // Ride apps by name; a map only as {"map": true}, the one the phone itself saw in front for this trip.
                val map = hostMap?.takeIf { c.s("map") == "true" && SystemClock.uptimeMillis() - hostMapAtMs < HOST_FRONT_MS }
                val allowed = pkgs.filter { RideApps.of(it, app.sabbaq.core.engine.TargetApp.BOTH) != null } + listOfNotNull(map)
                val intent = allowed.firstNotNullOfOrNull { runCatching { service.packageManager.getLaunchIntentForPackage(it) }.getOrNull() }
                val ok = intent != null && runCatching { service.startActivity(intent.addFlags(flags)) }.isSuccess
                hostSend(kotlinx.serialization.json.buildJsonObject { put("e", "launched"); put("id", id); put("ok", ok) })
            }
            // Back or home only with a ride app in front: the package never presses keys in another app.
            "global" -> if (rideAppInFront(allowSelf = false) || (cfg.tripModeEnabled && hostRideAppNode(service.rootInActiveWindow?.let(::LiveNode), cfg))) runCatching {
                service.performGlobalAction(if (c.s("action") == "home") AccessibilityService.GLOBAL_ACTION_HOME else AccessibilityService.GLOBAL_ACTION_BACK)
            }
            "watch" -> listener.onTripModePackages((c["pkgs"] as? kotlinx.serialization.json.JsonArray)
                ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                ?.filter { RideApps.of(it, app.sabbaq.core.engine.TargetApp.BOTH) != null }?.toSet().orEmpty())
        }
    }

    /** The package's account of the cycle, through the same listener as the phone's own (statistics, telemetry, sound). */
    private fun hostReport(c: kotlinx.serialization.json.JsonObject) {
        val nodes = synchronized(hostReads) { c.s("read")?.let { hostReads[it] } }.orEmpty()
        val ride = c.o("ride")?.let { app.sabbaq.core.engine.remote.EngineCode.rideFrom(it, nodes) }
        val decision = c.o("decision")?.let { app.sabbaq.core.engine.remote.EngineCode.decisionFrom(it) }
        val pending = c.o("pending")?.let { app.sabbaq.core.engine.remote.EngineCode.pendingFrom(it) }
        when (c.s("kind")) {
            "offer" -> ride?.let { listener.onOffer(it, c.s("source") ?: "host") }
            "rejected" -> if (ride != null && decision != null) listener.onRejected(ride, decision, c.s("first") != "false")
            "tap" -> if (ride != null && decision != null && pending != null)
                listener.onTap(ride, decision, pending, c.s("method") ?: "host", (c.i("latency") ?: 0).toLong(), c.s("ladder"))
            "retry" -> pending?.let { listener.onClickRetried(it, c.s("method") ?: "host", c.s("first") == "true") }
            "outcome" -> pending?.let { p ->
                // The package runs its own after-accept (directions, trip mode): the phone plays the tone and reports only.
                hostOutcome(when (c.s("outcome")) {
                    "confirmed" -> PendingOutcome.Confirmed(p, late = c.s("late") == "true")
                    "new_offer" -> PendingOutcome.NewOfferAppeared(p)
                    "timeout" -> PendingOutcome.ConfirmationTimeout(p, (c.i("elapsed") ?: 0).toLong())
                    else -> PendingOutcome.Disappeared(p)
                })
            }
            "idle" -> {
                if (c.s("reason") == "active_ride") listener.onTripScreen(hostApp(c.s("app")))
                listener.onIdle(c.s("reason") ?: "host")
            }
            "trip_finished" -> hostApp(c.s("app"))?.let { listener.onTripModeFinished(it, c.s("offline") == "true", nodes.firstOrNull()) }
            "directions_missing" -> hostApp(c.s("app"))?.let { a -> nodes.firstOrNull()?.let { listener.onDirectionsMissing(a, it) } }
            // The package's after-accept taps of a live screen profile, reported as the phone's own (followUp).
            "follow_up" -> c.s("profile")?.let { reportFollowUp(it, c.i("step") ?: 0, c.s("method") ?: "host") }
            "follow_up_missed" -> c.s("profile")?.let { reportProfile(it, "differ:step${c.i("step") ?: 0}") }
            "miss" -> listener.onReadMiss(c.s("detail_kind") ?: "miss", c.s("reason") ?: "unknown", c.s("detail"),
                nodes.firstOrNull(), c.s("pkg"))
        }
    }

    /** Tap methods the package chose for the tap being sent (EngineHooks.TAP), else the policy's. */
    @Volatile private var hookMethods: List<String>? = null

    private fun scheduleTap(action: FlowAction.Tap, detectedAtMs: Long, cfg: EngineConfig, height: Int, isJeeny: Boolean, waits: String? = null) {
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
        hookMethods = (plan?.get("methods") as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
            ?.filter { it in setOf("semantic", "parent", "gesture") }?.takeIf { it.isNotEmpty() }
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
            listener.onTap(action.ride, action.decision, pending, method, SystemClock.elapsedRealtime() - detectedAtMs,
                waits?.let { app.sabbaq.core.engine.WaitLog.join(ladderDetail(), it) } ?: ladderDetail())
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
                    unsent = pending
                    unsentProfile = action.ride.profileId
                    unsentHeld = held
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
     * The pending tap none of whose taps was sent yet while its retries may still send one, its screen profile, and
     * whether a click the ride app still holds may land (that one waits for its confirmation like a sent tap).
     */
    private var unsent: PendingRide? = null
    private var unsentProfile: String? = null
    private var unsentHeld = false

    /**
     * No tap of [pending] was sent and none will be: it waits for no confirmation (OfferFlow.onNotDispatched).
     * [retriesOnly]: called where the retries end, which for a tap that was sent is the usual end and gives up nothing.
     */
    private fun giveUp(pending: PendingRide, retriesOnly: Boolean = false) {
        val mine = unsent === pending
        if (retriesOnly && !mine) return
        val held = mine && unsentHeld
        if (mine) { unsent = null; unsentProfile = null; unsentHeld = false }
        if (!held) flow.onNotDispatched(pending, config().policy.timing.sameRideCooldownMs)
    }

    /** The confirmation window ended: one last read decides it (OfferFlow.onWatchdog); a tap never sent is only given up. */
    private fun watchdog(pending: PendingRide) {
        if (unsent === pending && !unsentHeld) giveUp(pending) else flow.onWatchdog(pending, ::verifyActiveWindow)?.let(::handleOutcome)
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
    private fun followUp(profileId: String?, step: Int, since: Long, height: Int) {
        val cfg = config()
        val steps = cfg.policy.profiles.firstOrNull { it.id == profileId && it.mode == app.sabbaq.core.engine.ScreenProfile.Mode.LIVE }?.afterAccept ?: return
        val s = steps.getOrNull(step) ?: return
        if (SystemClock.uptimeMillis() - since > s.withinMs || !allowed()) {
            if (step < steps.size) reportProfile(profileId!!, "differ:step$step")
            return
        }
        main.postDelayed(safe("follow_up") {
            try {
                readerPool.execute {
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
                            val first = unsent === pending && !method.startsWith(PostClickRetry.NOT_DISPATCHED)
                            if (first) {
                                val profile = unsentProfile
                                unsent = null
                                unsentProfile = null
                                unsentHeld = false
                                followUp(profile, 0, SystemClock.uptimeMillis(), height)
                            }
                            listener.onClickRetried(pending, method, first)
                            retryClick(pending, attempt + 1, tappedAt, height)
                        }
                        // The card is still being rebuilt (no button read): a tap not sent yet tries the next read.
                        else if (unsent === pending && read?.acceptNode == null && flow.pending === pending) retryClick(pending, attempt + 1, tappedAt, height)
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
    private fun profileVersion(app: RideApp, cfg: EngineConfig, window: AccessibilityNodeInfo?): String? =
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
    private fun reportFollowUp(id: String, step: Int, method: String) =
        reportProfile(id, "follow:s$step.${method.lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }.take(24)}")

    private fun reportProfile(id: String, what: String) {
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
    private fun rootDisplay(): RootDisplay {
        val b = screenBounds()
        val rotation = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 30) service.display?.rotation
            else @Suppress("DEPRECATION") (service.getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay.rotation
        }.getOrNull() ?: 0
        return RootDisplay(b.right - b.left, b.bottom - b.top, rotation)
    }

    private fun screenBounds(): app.sabbaq.core.Bounds = runCatching {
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
        val out = TapLadder.run(node, point, methods ?: hookMethods.takeIf { fromPlan } ?: cfg.policy.tap.methods,
            click = { cappedClick(it, cfg.policy.timing.semanticCapMs) },
            parentOk = { ScreenProfiles.parentAllowed(it, cfg.policy.tap.maxTargetShare, height) },
            gesture = { x, y, w, h -> styledGesture(x.toFloat(), y.toFloat(), w, h, offerTouch) },
            refresh = { n -> TapLadderThreads.cappedClick(tapper, cfg.policy.timing.semanticCapMs) { n.refresh() } },
            screen = screenBounds())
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
    private val tapper: ExecutorService = java.util.concurrent.ThreadPoolExecutor(2, 6, 30L, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.SynchronousQueue()) { runnable ->
        Thread({ Process.setThreadPriority(-4); runnable.run() }, "sabbaq-tap").apply { isDaemon = true }
    }

    /** One accessibility click that holds the main thread at most [capMs]; a click still running is left to the ride app. */
    private fun cappedClick(node: UiNode, capMs: Long): TapLadder.Answer =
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
        RootShell.tap(x, y, w, h, cfg.turboModeEnabled, rootDisplay()) { sent ->
            postSafe("root_tap") { finish(RootTap.afterShell(sent, allowed(), flow.pending === pending) ?: clickLadder(node, point, fromPlan = true)) }
        }
    }

    /** The reference's gesture: a plain 40 ms point, or with stealth gestures a jittered human-length tap (TapStyle). */
    private fun styledGesture(x: Float, y: Float, width: Int, height: Int, offerTouch: Boolean = true): Boolean {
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
        RootShell.tap(aimed.first, aimed.second, TapStyle.BLIND_WIDTH, TapStyle.BLIND_HEIGHT, turbo = true, display = rootDisplay()) { sent ->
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
    private fun rideAppInFront(allowSelf: Boolean = app.sabbaq.service.LiveAcceptTest.isArmed()): Boolean = RideWindow.mayTapAt(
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
    private fun activeOrFrontRideRoot(cfg: EngineConfig): AccessibilityNodeInfo? {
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
        val roots = ArrayList<AccessibilityNodeInfo?>()
        val seen = ArrayList<RideWindow.Win>()
        for (w in windows) {
            if (SystemClock.uptimeMillis() > deadline) break
            val root = runCatching { w.root }.getOrNull()
            roots += root
            seen += RideWindow.Win(root?.packageName?.toString(), runCatching { w.type }.getOrNull() == AccessibilityWindowInfo.TYPE_APPLICATION)
        }
        val i = RideWindow.front(seen, { appOf(it, cfg) != null }, { it == service.packageName }) ?: return null
        return roots[i]
    }

    private fun gestureAt(x: Float, y: Float, holdMs: Long = config().policy.timing.minTapHoldMs, offerTouch: Boolean = true): Boolean {
        if (!rideAppInFront()) return false
        // An offer's touch lands on its accept control as read now, or nowhere (TouchAim).
        val aimed = if (offerTouch) aimOfferTouch(x.toInt(), y.toInt()) ?: return false else null
        // The gate (monitoring on, disclosure accepted, licence, no forced update) again at the last moment: the aim
        // above reads the screen, and the driver may have stopped or the licence ended since the tap was decided.
        if (offerTouch && !allowed()) return false
        app.sabbaq.fleet.FloatingBubble.letTouchesThrough()
        // A stroke at a negative point, or with no duration, throws on the main thread: clamped, and built inside the guard.
        val (px, py) = TapStyle.onScreen(aimed?.first?.toFloat() ?: x, aimed?.second?.toFloat() ?: y)
        return runCatching {
            val path = Path().apply { moveTo(px, py) }
            val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, holdMs.coerceAtLeast(1L))).build()
            service.dispatchGesture(gesture, null, null).also { if (it) gestureHeldUntil = SystemClock.uptimeMillis() + holdMs.coerceAtLeast(1L) }
        }.getOrDefault(false)
    }

    /**
     * Until when the last gesture holds its finger down: a new gesture before then cancels it on Android, so its tap never
     * lifts (audit 09 P1-3: a «finger-like» hold of up to 250 ms against retries 70 ms apart).
     */
    private var gestureHeldUntil = 0L

    /**
     * Reads the screen now and aims a coordinate touch at the decided offer's accept control (TouchAim): the point itself
     * when it is on it, the control's visible centre when the card moved, null when no accept control of that offer is on
     * screen. Sabbaq's own window (the live accept test's card) is touched where asked.
     */
    /** The package's offer while its tap command runs (main thread), for [aimOfferTouch]. */
    private class HostOffer(val identity: Int, val decidedAtMs: Long)
    private var hostOffer: HostOffer? = null

    private fun aimOfferTouch(x: Int, y: Int): Pair<Int, Int>? {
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
        val height = service.resources.displayMetrics.heightPixels
        val readStarted = SystemClock.elapsedRealtimeNanos()
        val read = safeRead("aim") {
            RideApps.read(app, LiveNode(root), height, cfg, flow.learnedIds, { SystemClock.uptimeMillis() }, minutesSettled = true,
                appVersion = profileVersion(app, cfg, root))
        }
        val readMs = (SystemClock.elapsedRealtimeNanos() - readStarted) / 1_000_000L
        TelemetryRepository.trace(TelemetryStage.DEVICE_INFO, TouchAim.readReason(readMs), detail = "ms=$readMs", provider = app.name.lowercase())
        val accept = read?.acceptNode?.let { runCatching { it.bounds() }.getOrNull() }
        return TouchAim.aim(x, y, accept, read?.isActiveRide == true, pending?.identity ?: offer?.identity ?: 0,
            read?.identity ?: 0, screenBounds())
    }

    private fun screenInUse(): Boolean = runCatching {
        (service.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager).isInteractive &&
            !(service.getSystemService(android.content.Context.KEYGUARD_SERVICE) as android.app.KeyguardManager).isKeyguardLocked
    }.getOrDefault(true)

    /** `quickScanForOfferSignal`: an offer word within depth 4, 8 children per node, no time budget. */
    private fun quickScan(node: AccessibilityNodeInfo, depth: Int): Boolean {
        if (depth > 4) return false
        val label = (node.text?.toString() ?: node.contentDescription?.toString() ?: "").lowercase()
        if (label.isNotBlank() && probeWords().any { it in label }) return true
        for (i in 0 until minOf(node.childCount, 8)) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            if (quickScan(child, depth + 1)) return true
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
                readerPool.execute {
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
    private fun rideAppRoot(cfg: EngineConfig): Pair<AccessibilityNodeInfo, Boolean>? {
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
    private fun openDirections(attempt: Int, accepted: RideApp?) {
        if (attempt >= DirectionsButton.DELAYS_MS.size) { startTripMode(accepted); return }
        main.postDelayed(safe("directions") {
            try {
                readerPool.execute {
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

    private fun startTripMode(accepted: RideApp?) {
        if (accepted != null && allowed() && config().tripModeEnabled && config().policy.switches.tripMode) tripMode.start(accepted, config().policy)
    }

    private fun handleOutcome(outcome: PendingOutcome) {
        if (outcome is PendingOutcome.Confirmed) {
            playAcceptTone()
            val accepted = RideApp.entries.firstOrNull { it.name.equals(outcome.pending.provider, ignoreCase = true) }
            if (config().autoOpenMaps) openDirections(0, accepted) else startTripMode(accepted)
        }
        listener.onPendingOutcome(outcome)
    }

    private fun hostOutcome(outcome: PendingOutcome) {
        if (outcome is PendingOutcome.Confirmed) playAcceptTone()
        listener.onPendingOutcome(outcome)
    }

    /** The accept tone and buzz, shared with the notification accept (AcceptFeedback). */
    private fun playAcceptTone() = app.sabbaq.service.AcceptFeedback.play(service)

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
    private fun appOf(packageName: String?, cfg: EngineConfig): RideApp? = RideApps.of(packageName, cfg.targetApp)

    private fun isRideAppNode(node: UiNode): Boolean =
        (node as? LiveNode)?.let { appOf(it.packageName, config()) != null } ?: true

    /**
     * A node the package may act on: of a ride app the driver works on, and with trip mode on of any ride app, since trip
     * mode works in the other one (audit A2-05: with one app chosen, every step of trip mode in the other was refused).
     */
    private fun hostRideAppNode(node: UiNode?, cfg: EngineConfig): Boolean {
        val live = node as? LiveNode ?: return node != null
        val target = if (cfg.tripModeEnabled) app.sabbaq.core.engine.TargetApp.BOTH else cfg.targetApp
        return RideApps.of(live.packageName, target) != null
    }

    private companion object {
        /** A decision this recent is the offer still on screen; an older one is checked by a full read (TouchAim). */
        const val FRESH_DECISION_MS = 1_500L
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
