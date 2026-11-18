package app.sabbaq.service.engine

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import app.sabbaq.core.engine.BookedRead
import app.sabbaq.core.engine.Decision
import app.sabbaq.core.engine.DirectionsButton
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.FlowAction
import app.sabbaq.core.engine.JeenyScreenReader
import app.sabbaq.core.engine.RideApp
import app.sabbaq.core.engine.RideApps
import app.sabbaq.core.engine.RootTap
import app.sabbaq.core.engine.OfferFlow
import app.sabbaq.core.engine.PartialFrame
import app.sabbaq.core.engine.FramePlan
import app.sabbaq.core.engine.EngineHooks
import app.sabbaq.core.engine.PostClickRetry
import app.sabbaq.core.engine.ReadFrame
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
        /** A live screen profile's follow-up tap after the accept tap (schema 5, "after_accept"). */
        fun onFollowUpTap(profileId: String, step: Int, method: String) {}
        /** Windows trip mode reads while it runs, empty when it ends. */
        fun onTripModePackages(packages: Set<String>)
        fun onTripModeFinished(other: RideApp, offline: Boolean, stuck: UiNode?)
        /** The confirmed trip's screen showed no known directions control: what to add to the policy. */
        fun onDirectionsMissing(app: RideApp, screen: UiNode)
        /** An event waited [lagMs] for the main thread; [spans] is what held it (BusyRing.summary). */
        fun onMainThreadLate(lagMs: Long, spans: String)
        fun onPendingOutcome(outcome: PendingOutcome)
        fun onIdle(reason: String)
        /**
         * A ride-app window gave no offer: [kind] "miss" (read, no offer) or "failed" (not readable).
         * [screen] and [packageName] are the window that was read, for redacted sampling.
         */
        fun onReadMiss(kind: String, reason: String, detail: String?, screen: UiNode? = null, packageName: String? = null)
    }

    private val main = Handler(Looper.getMainLooper())
    private val zones = app.sabbaq.core.engine.zones.ZoneEngine(app.sabbaq.service.zones.ZoneStore)
    private val flow = OfferFlow({ System.currentTimeMillis() }, zones = zones)

    init {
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
    private var toneGenerator: ToneGenerator? = null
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
        onPackages = { listener.onTripModePackages(it) }, onFinished = { other, offline, stuck -> listener.onTripModeFinished(other, offline, stuck) })

    private class Miss(val reason: String, val detail: String?, val screen: UiNode, val packageName: String?)
    private class BookedResult(
        val root: AccessibilityNodeInfo?, val parsed: ParsedRide?, val startUptime: Long, val elapsedMs: Long, val next: BookedRead.Next,
        val miss: Miss? = null,
        /** The remote package's plan for this frame (FramePlan), when it read it. */
        val plan: Pair<Long?, Boolean?>? = null,
    )

    /** The driver saved settings: forget zone verdicts made with the old lists, follow the location need. */
    fun onConfigSaved() {
        zones.clear()
        locationTracker.update(config())
    }

    fun onConnected() {
        locationTracker.update(config())
        corridorJob?.cancel()
        corridorJob = app.sabbaq.service.zones.ZoneWarmer.corridorLoop(config, allowed)
        runCatching { toneGenerator = ToneGenerator(AudioManager.STREAM_ALARM, 100) }
        warmUpGesture()
        RootShell.checkAsync()
        runCatching { readerPool.execute { runCatching { app.sabbaq.core.engine.ReaderWarmup.run(config()) } } }
    }

    fun onDestroy() {
        locationTracker.stop()
        corridorJob?.cancel()
        corridorJob = null
        tripMode.stop()
        main.removeCallbacksAndMessages(null)
        synchronized(bookingLock) { inFlight.forEach { it.set(true) }; inFlight.clear(); bookedFrame = null }
        readerPool.shutdownNow()
        tapper.shutdownNow()
        main.removeCallbacksAndMessages(null)
        app.sabbaq.service.AlarmBoost.releaseAll(service)
        runCatching { toneGenerator?.release() }
        toneGenerator = null
        flow.reset()
    }

    /** `handleJeenyEvent` (§4). */
    fun onEvent(event: AccessibilityEvent) {
        // Trip mode is working in the other ride app: nothing there is an offer to take.
        if (tripMode.busy) return
        // A package that runs the whole cycle (EngineHooks.HOST) gets the event; without its answer the phone runs it.
        if (RemoteEngine.hosts && allowed() && hostEvent(event)) return
        noteEventLag(event.eventTime)
        val type = event.eventType
        if (type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val now = System.currentTimeMillis()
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
                           builtIn: () -> ParsedRide?): ParsedRide? {
        val remote = RemoteEngine.read(app, profileVersion(app, cfg), height, LiveNode(root), settled, false, cfg,
            RemoteEngine.Frame(0L, 0, 0, flow.pending != null), budgetMs) ?: return builtIn()
        remote.profiles.forEach { (id, what) -> reportProfile(id, what) }
        val why = remote.missReason
        if (remote.ride == null && why != null) onMiss?.invoke(why, remote.missDetail)
        return remote.ride
    }

    private fun runBookedRead(frame: ReadFrame, abort: AbortFlag, cfg: EngineConfig, height: Int) {
        val start = SystemClock.uptimeMillis()
        synchronized(bookingLock) { bookedFrame = null }
        var root: AccessibilityNodeInfo? = null
        var parsed: ParsedRide? = null
        var miss: Miss? = null
        var plan: Pair<Long?, Boolean?>? = null
        if (!abort.get()) {
            // While a tap waits for its confirmation the active window can be another app's (a heads-up, the keyboard,
            // a messenger: 3 of 7 unconfirmed taps, 2026-11-11..13) and the ride app's trip screen sits behind it.
            var fromBackground = false
            root = if (flow.pending != null) rideAppRoot(cfg)?.also { (_, behind) -> fromBackground = behind }?.first
                else runCatching { service.rootInActiveWindow }.getOrNull()
            val app = root?.let { appOf(it.packageName?.toString(), cfg) }
            if (root != null && app != null) {
                val idle = if (frame.abandons < OfferFlow.MAX_BOOKED_READ_ABANDONS) start + cfg.policy.timing.bookedReadIdleBudgetMs else 0L
                val settled = !cfg.policy.switches.partialReread || cfg.policy.timing.rereadDelaysMs.let { d ->
                    PartialFrame.minutesSettled(frame.rereads, d.size, minutesMissingSinceMs, System.currentTimeMillis(), d.sum()) }
                val version = profileVersion(app, cfg)
                // The remote engine reads live when its package is loaded, verified and fast here; any failure or overrun
                // reads the same screen with the built-in engine (RemoteEngine).
                val remote = RemoteEngine.read(app, version, height, LiveNode(root), settled, false, cfg,
                    RemoteEngine.Frame(System.currentTimeMillis() - frame.detectedAtMs, frame.priceHolds, frame.rereads, flow.pending != null))
                if (remote != null) plan = remote.holdMs to remote.reread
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
                main.post { listener.onReadMiss("failed", why, null) }
                root = null
            }
        }
        // A read that reached the end is decided even when a newer booking came meanwhile (BookedRead).
        val next = BookedRead.next(began = root != null, replaced = abort.get(), gaveUp = parsed?.aborted == true)
        synchronized(bookingLock) { inFlight.remove(abort) }
        val result = BookedResult(root, parsed, start, SystemClock.uptimeMillis() - start, next, miss, plan)
        main.post { span('A') { finishBookedRead(frame, result) } }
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
                else PartialFrame.minutesMissingSince(minutesMissingSinceMs, miss?.reason, miss?.detail, System.currentTimeMillis())
            val delays = config().policy.timing.rereadDelaysMs
            // A read while a tap waits only confirms it: no pause or extra read, which wait for no pending tap.
            val waiting = flow.pending != null
            // The package that read the frame plans it; the phone's FramePlan only when it gave no plan.
            val reread = result.plan?.second ?: FramePlan.reread(result.parsed, miss?.reason, miss?.detail, frame.rereads, config(), waiting)
            if (miss != null && !reread) listener.onReadMiss("miss", miss.reason, miss.detail, miss.screen, miss.packageName)
            if (result.startUptime < newestDecidedReadStart) return
            newestDecidedReadStart = result.startUptime
            if (!allowed()) return
            val elapsed = System.currentTimeMillis() - frame.detectedAtMs
            val hold = result.plan?.first ?: FramePlan.holdMs(result.parsed, config(), elapsed, frame.priceHolds, waiting)
            if (hold > 0L) {
                val next = frame.afterPriceHold()
                main.postDelayed({ if (allowed() && flow.pending == null) bookRootRead(next) }, hold)
                return
            }
            // A destination whose place is still being looked up waits for it rather than meeting «reject when unknown».
            val ride = result.parsed
            if (!waiting && ride?.acceptNode != null) {
                val pre = runCatching { app.sabbaq.core.engine.DecisionEngine.decide(ride, config(), ride.provider == "bolt", zones) }.getOrNull()
                val rules = config().policy.decision
                val zoneHold = PartialFrame.zoneHoldMs(pre?.reason, frame.zoneHolds, rules.zoneHoldMs, rules.zoneHolds)
                if (zoneHold > 0L) {
                    val next = frame.afterZoneHold()
                    main.postDelayed({ if (allowed() && flow.pending == null) bookRootRead(next) }, zoneHold)
                    return
                }
            }
            processFrame(frame.detectedAtMs, null, allowAsyncBook = false, booked = result, rereads = frame.rereads)
            if (reread) {
                val next = frame.afterReread()
                main.postDelayed({ if (allowed() && flow.pending == null) bookRootRead(next) }, delays[frame.rereads])
            }
            return
        }
        bookRootRead(frame.afterAbandon())
    }

    /** `processOfferFrame` (§11): read, then let the flow decide, then act. */
    private fun processFrame(detectedAtMs: Long, subtree: AccessibilityNodeInfo?, allowAsyncBook: Boolean, booked: BookedResult?, rereads: Int = 0) {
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
            parsed = readScreen(partApp, subtree, height, cfg, settled = false, budgetMs = cfg.policy.timing.subtreeParseBudgetMs) {
                RideApps.read(partApp, LiveNode(subtree), height, cfg, flow.learnedIds, { SystemClock.uptimeMillis() },
                    hardDeadline = SystemClock.uptimeMillis() + cfg.policy.timing.subtreeParseBudgetMs,
                    appVersion = profileVersion(partApp, cfg), onProfile = ::reportProfile)
            }
            // Jeeny's trip screen confirms a waiting tap only through the whole window's check (RideWindow.partDecides).
            if (parsed?.let { RideWindow.partDecides(it.aborted, it.acceptNode != null, it.isActiveRide, app == RideApp.JEENY, flow.pending != null) } != true) parsed = null
            // Decided by the full read, which holds an offer whose fare has not drawn yet.
            if (parsed?.acceptNode != null && parsed?.price == null && cfg.priceFilterOn && cfg.policy.switches.partialReread) parsed = null
        }
        if (parsed == null && booked == null) {
            if (allowAsyncBook) {
                bookRootRead(ReadFrame(detectedAtMs))
                lastEventProcessedMs = System.currentTimeMillis()
                return
            }
            newestDecidedReadStart = maxOf(newestDecidedReadStart, SystemClock.uptimeMillis())
            val active = runCatching { service.rootInActiveWindow }.getOrNull()
            val activeApp = active?.let { appOf(it.packageName?.toString(), cfg) }
            if (active == null || activeApp == null) {
                listener.onReadMiss("failed", if (active == null) "root_unavailable" else "other_app", null)
                lastEventProcessedMs = System.currentTimeMillis()
                return
            }
            root = active
            app = activeApp
            val onMiss = { r: String, d: String? -> listener.onReadMiss("miss", r, d, LiveNode(active), active.packageName?.toString()) }
            parsed = readScreen(activeApp, active, height, cfg, settled = false, onMiss = onMiss) {
                RideApps.read(activeApp, LiveNode(active), height, cfg, flow.learnedIds, { SystemClock.uptimeMillis() },
                    onMiss = onMiss, appVersion = profileVersion(activeApp, cfg), onProfile = ::reportProfile)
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
        lastEventProcessedMs = System.currentTimeMillis()
        when (action) {
            is FlowAction.Idle -> listener.onIdle(action.reason)
            is FlowAction.Rejected -> listener.onRejected(action.ride, action.decision, action.firstTimeForThisOffer)
            is FlowAction.Tap -> {
                val held = hookSays(EngineHooks.ACTION, cfg, "tap", false) {
                    put("kind", "tap"); put("accept", action.decision.accept); action.decision.reason?.let { put("reason", it) }
                    action.ride.price?.let { put("price", it) }; action.ride.minutes?.let { put("minutes", it) }
                    put("provider", action.ride.provider); put("pending", true)
                }
                if (held) { giveUp(action.pending); listener.onIdle("hook_hold") }
                else scheduleTap(action, detectedAtMs, cfg, height, app == RideApp.JEENY)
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
    private val hostReads = object : LinkedHashMap<String, List<UiNode>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<UiNode>>?) = size > HOST_READS
    }
    private val hostTimers = HashMap<String, Runnable>()
    /** The known map the phone saw in front for the package, and when: the only other app it may bring back. */
    @Volatile private var hostMap: String? = null
    @Volatile private var hostMapAtMs = 0L
    @Volatile private var hostSource: AccessibilityNodeInfo? = null

    private fun hostEvent(event: AccessibilityEvent): Boolean {
        // Only a ride app's events reach the package; another app's window is never handed to it.
        if (RideApps.of(event.packageName?.toString(), app.sabbaq.core.engine.TargetApp.BOTH) == null) return false
        hostSource = event.source
        return hostSend(kotlinx.serialization.json.buildJsonObject {
            put("e", "event"); put("type", event.eventType); put("pkg", event.packageName?.toString()); put("t", System.currentTimeMillis())
            put("src", hostSource != null)
        })
    }

    /** Hands [input] to the package's host and carries out its commands; false when it gave none. */
    private fun hostSend(input: kotlinx.serialization.json.JsonObject): Boolean {
        val cfg = config()
        val answer = RemoteEngine.hook(EngineHooks.HOST, input, cfg) ?: return false
        val cmds = answer["cmds"] as? kotlinx.serialization.json.JsonArray ?: return true
        for (c in cmds) runCatching { hostCommand(c as kotlinx.serialization.json.JsonObject, cfg) }.onFailure {
            TelemetryRepository.trace(TelemetryStage.UPDATE_STATE, "rc_host_cmd_fail", detail = app.sabbaq.ErrorWhere.of(it))
        }
        return true
    }

    /** Posts [input] to the package from any thread, on the main thread where its commands run. */
    private fun hostPost(input: kotlinx.serialization.json.JsonObject) { main.post { if (RemoteEngine.hosts) hostSend(input) } }

    private fun kotlinx.serialization.json.JsonObject.s(k: String) = (this[k] as? kotlinx.serialization.json.JsonPrimitive)?.content
    private fun kotlinx.serialization.json.JsonObject.i(k: String) = s(k)?.toDoubleOrNull()?.toInt()
    private fun kotlinx.serialization.json.JsonObject.o(k: String) = this[k] as? kotlinx.serialization.json.JsonObject
    private fun hostNode(c: kotlinx.serialization.json.JsonObject): UiNode? = c.s("read")?.let { hostReads[it] }?.getOrNull(c.i("node") ?: -1)
    private fun hostApp(name: String?) = RideApp.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }

    private fun hostCommand(c: kotlinx.serialization.json.JsonObject, cfg: EngineConfig) {
        val id = c.s("id") ?: ""
        when (c.s("c")) {
            "read" -> {
                val max = (c.i("max") ?: 2000).coerceIn(50, 4000)
                val window = c.s("window")
                val work = {
                    val root = when (window) {
                        "source" -> hostSource
                        "ride" -> rideAppRoot(cfg)?.first
                        else -> runCatching { service.rootInActiveWindow }.getOrNull()
                    }
                    val pkg = root?.packageName?.toString()
                    // A ride app's window only: of another app the package learns its kind (a known map, the system, other),
                    // never its name or content; a map in front is remembered here, the only app it may bring back.
                    val rideWindow = RideApps.of(pkg, app.sabbaq.core.engine.TargetApp.BOTH) != null
                    val front = when {
                        pkg == null || rideWindow -> null
                        pkg in HOST_MAPS -> "map".also { hostMap = pkg; hostMapAtMs = SystemClock.uptimeMillis() }
                        pkg == "android" || "systemui" in pkg || "launcher" in pkg -> "system"
                        else -> "other"
                    }
                    val encoded = if (!rideWindow) null else root?.let { runCatching { app.sabbaq.core.engine.remote.EngineCode.encodeTree(LiveNode(it), max) }.getOrNull() }
                    if (encoded != null) synchronized(hostReads) { hostReads[id] = encoded.second }
                    kotlinx.serialization.json.buildJsonObject {
                        put("e", "read"); put("id", id); if (rideWindow) put("pkg", pkg); front?.let { put("front", it) }
                        appOf(root?.packageName?.toString(), cfg)?.let { a -> profileVersion(a, cfg)?.let { put("ver", it) } }
                        encoded?.let { put("tree", it.first) }
                    }
                }
                if (c.s("async") == "false") hostSend(work()) else readerPool.execute { hostPost(work()) }
            }
            "tap" -> {
                val node = synchronized(hostReads) { hostNode(c) }
                val x = c.i("x"); val y = c.i("y")
                val point = if (x != null && y != null && x >= 0 && y >= 0) x to y else null
                val method = when (c.s("method")) {
                    "semantic" -> if (node != null && isRideAppNode(node) && cappedClick(node, cfg.policy.timing.semanticCapMs) == TapLadder.Answer.YES) "semantic" else "not_dispatched:semantic"
                    "gesture" -> {
                        val at = point ?: node?.bounds()?.let { TapStyle.visible(it, screenBounds()) }?.let { it.centerX to it.centerY }
                        if (at != null && styledGesture(at.first.toFloat(), at.second.toFloat(), c.i("w") ?: TapStyle.BLIND_WIDTH, c.i("h") ?: TapStyle.BLIND_HEIGHT)) "gesture" else "not_dispatched:gesture"
                    }
                    "root" -> {
                        val at = point ?: node?.bounds()?.let { TapStyle.visible(it, screenBounds()) }?.let { it.centerX to it.centerY }
                        // A written touch lands on whatever is in front: only with the ride app there (RideWindow.mayTapAt).
                        if (at == null || !RootShell.rooted || !rideAppInFront()) { "not_dispatched:root" } else {
                            RootShell.tap(at.first, at.second, c.i("w") ?: TapStyle.BLIND_WIDTH, c.i("h") ?: TapStyle.BLIND_HEIGHT, cfg.turboModeEnabled) { sent ->
                                hostPost(kotlinx.serialization.json.buildJsonObject { put("e", "tapped"); put("id", id); put("method", if (sent) "root" else "not_dispatched:root") })
                            }
                            return
                        }
                    }
                    else -> {
                        hookMethods = (c["methods"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                            ?.filter { it in setOf("semantic", "parent", "gesture") }?.takeIf { it.isNotEmpty() }
                        if (node != null && !isRideAppNode(node)) "not_dispatched:foreign_node" else clickLadder(node, point)
                    }
                }
                hostSend(kotlinx.serialization.json.buildJsonObject { put("e", "tapped"); put("id", id); put("method", method) })
            }
            "refresh" -> {
                val node = synchronized(hostReads) { hostNode(c) }
                val ok = node != null && TapLadderThreads.cappedClick(tapper, cfg.policy.timing.semanticCapMs) { node.refresh() } == TapLadder.Answer.YES
                hostSend(kotlinx.serialization.json.buildJsonObject { put("e", "refreshed"); put("id", id); put("ok", ok) })
            }
            "timer" -> {
                hostTimers.remove(id)?.let(main::removeCallbacks)
                val r = Runnable { hostTimers.remove(id); if (RemoteEngine.hosts) hostSend(kotlinx.serialization.json.buildJsonObject { put("e", "timer"); put("id", id) }) }
                hostTimers[id] = r
                main.postDelayed(r, (c.i("ms") ?: 0).toLong().coerceIn(0L, 120_000L))
            }
            "cancel" -> hostTimers.remove(id)?.let(main::removeCallbacks)
            "forget" -> synchronized(hostReads) { hostReads.remove(c.s("read") ?: id) }
            "zones" -> {
                val nodes = synchronized(hostReads) { c.s("read")?.let { hostReads[it] } }.orEmpty()
                val ride = c.o("ride")?.let { app.sabbaq.core.engine.remote.EngineCode.rideFrom(it, nodes) } ?: return
                val accepted = c.s("accepted") != "false"
                readerPool.execute {
                    val zone = runCatching { zones.evaluate(ride, cfg, accepted, null) }.getOrNull()
                    hostPost(kotlinx.serialization.json.buildJsonObject {
                        put("e", "zones"); put("id", id); zone?.rejectReason?.let { put("reject", it) }; zone?.diagnostic?.let { put("diag", it) }
                    })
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
            "global" -> if (rideAppInFront()) runCatching {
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
            "idle" -> listener.onIdle(c.s("reason") ?: "host")
            "trip_finished" -> hostApp(c.s("app"))?.let { listener.onTripModeFinished(it, c.s("offline") == "true", nodes.firstOrNull()) }
            "directions_missing" -> hostApp(c.s("app"))?.let { a -> nodes.firstOrNull()?.let { listener.onDirectionsMissing(a, it) } }
            "miss" -> listener.onReadMiss(c.s("detail_kind") ?: "miss", c.s("reason") ?: "unknown", c.s("detail"),
                nodes.firstOrNull(), c.s("pkg"))
        }
    }

    /** Tap methods the package chose for the tap being sent (EngineHooks.TAP), else the policy's. */
    @Volatile private var hookMethods: List<String>? = null

    private fun scheduleTap(action: FlowAction.Tap, detectedAtMs: Long, cfg: EngineConfig, height: Int, isJeeny: Boolean) {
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
        main.postDelayed({ watchdog(pending) }, waitMs + delayMs)
        val finish = { method: String ->
            listener.onTap(action.ride, action.decision, pending, method, System.currentTimeMillis() - detectedAtMs, ladderDetail())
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
        main.postDelayed({ afterSmartDelay(pending, target, height, tapNow, finish) }, delayMs)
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
                val root = runCatching { service.rootInActiveWindow }.getOrNull()
                val app = root?.let { appOf(it.packageName?.toString(), cfg) }
                val read = if (root == null || app == null) null else runCatching {
                    readScreen(app, root, height, cfg, settled = true) {
                        RideApps.read(app, LiveNode(root), height, cfg, flow.learnedIds, { SystemClock.uptimeMillis() }, minutesSettled = true,
                            appVersion = profileVersion(app, cfg))
                    }
                }.getOrNull()
                main.post {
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
        main.postDelayed({
            try {
                readerPool.execute {
                    val root = runCatching { service.rootInActiveWindow }.getOrNull()
                    val ok = root != null && appOf(root.packageName?.toString(), config()) != null
                    val node = if (ok) ScreenProfiles.followUp(s, LiveNode(root!!), height, config().policy.tap) else null
                    main.post {
                        if (node != null && allowed() && isRideAppNode(node)) {
                            val method = clickLadder(node)
                            listener.onFollowUpTap(profileId!!, step, method)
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
        main.postDelayed({
            if (flow.pending !== pending || !allowed()) giveUp(pending, retriesOnly = true) else try {
                readerPool.execute {
                    val cfg = config()
                    val root = runCatching { service.rootInActiveWindow }.getOrNull()
                    val app = root?.let { appOf(it.packageName?.toString(), cfg) }
                    val read = if (root == null || app == null) null else runCatching {
                        readScreen(app, root, height, cfg, settled = true) {
                            RideApps.read(app, LiveNode(root), height, cfg, flow.learnedIds, { SystemClock.uptimeMillis() }, minutesSettled = true,
                                appVersion = profileVersion(app, cfg))
                        }
                    }.getOrNull()
                    main.post {
                        val node = read?.acceptNode
                        if (node != null && allowed() && isRideAppNode(node) && PostClickRetry.sameOffer(pending, flow.pending, read)) {
                            val b = TapStyle.visible(node.bounds(), screenBounds())
                            val method = if (PostClickRetry.usesGesture(attempt) && b != null && styledGesture(b.centerX.toFloat(), b.centerY.toFloat(), b.right - b.left, b.bottom - b.top)) "gesture"
                                else clickLadder(node)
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

    /** The ride app's version, read only when the policy has screen profiles that may be limited to versions (schema 5). */
    private fun profileVersion(app: RideApp, cfg: EngineConfig): String? =
        if (cfg.policy.profiles.isEmpty()) null else runCatching { TelemetryRepository.installedVersion(app.name.lowercase()) }.getOrNull()

    /** A screen profile that applied, once per profile and outcome every few seconds (ACCEPT_LEARNED "pf:<what>:<id>"). */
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
    private fun screenBounds(): app.sabbaq.core.Bounds = runCatching {
        val wm = service.getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager
        if (android.os.Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.let { app.sabbaq.core.Bounds(it.left, it.top, it.right, it.bottom) }
        else android.util.DisplayMetrics().also { @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(it) }
            .let { app.sabbaq.core.Bounds(0, 0, it.widthPixels, it.heightPixels) }
    }.getOrElse { service.resources.displayMetrics.let { app.sabbaq.core.Bounds(0, 0, it.widthPixels, it.heightPixels * 2) } }

    fun clickLadder(node: UiNode?, point: Pair<Int, Int>? = null): String {
        val cfg = config()
        val height = service.resources.displayMetrics.heightPixels
        val started = SystemClock.uptimeMillis()
        val out = TapLadder.run(node, point, hookMethods ?: cfg.policy.tap.methods,
            click = { cappedClick(it, cfg.policy.timing.semanticCapMs) },
            parentOk = { ScreenProfiles.parentAllowed(it, cfg.policy.tap.maxTargetShare, height) },
            gesture = { x, y, w, h -> styledGesture(x.toFloat(), y.toFloat(), w, h) },
            refresh = { n -> TapLadderThreads.cappedClick(tapper, cfg.policy.timing.semanticCapMs) { n.refresh() } },
            screen = screenBounds())
        lastLadder = out
        lastLadderMs = SystemClock.uptimeMillis() - started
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

    private val tapper: ExecutorService = Executors.newFixedThreadPool(2) { runnable ->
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
        if (!RootShell.rooted || !cfg.policy.switches.rootTap || (point == null && (b == null || b.isEmpty)) || !rideAppInFront()) { finish(clickLadder(node, point)); return }
        // The button's visible part only; one wholly off the screen is left to the ladder, which sends no touch there.
        val shown = b?.let { TapStyle.visible(it, screenBounds()) }
        if (point == null && shown == null) { finish(clickLadder(node, point)); return }
        val x = point?.first ?: shown!!.centerX
        val y = point?.second ?: shown!!.centerY
        val w = if (point == null && shown != null) shown.right - shown.left else TapStyle.BLIND_WIDTH
        val h = if (point == null && shown != null) shown.bottom - shown.top else TapStyle.BLIND_HEIGHT
        app.sabbaq.fleet.FloatingBubble.letTouchesThrough()
        RootShell.tap(x, y, w, h, cfg.turboModeEnabled) { sent ->
            main.post { finish(RootTap.afterShell(sent, allowed(), flow.pending === pending) ?: clickLadder(node, point)) }
        }
    }

    /** The reference's gesture: a plain 40 ms point, or with stealth gestures a jittered human-length tap (TapStyle). */
    private fun styledGesture(x: Float, y: Float, width: Int, height: Int): Boolean {
        val cfg = config()
        val t = TapStyle.tap(x, y, width, height, cfg.stealthGesturesEnabled, cfg.turboModeEnabled,
            gauss = { random.nextGaussian() }, uniform = { Math.random() }, plainHoldMs = cfg.policy.timing.minTapHoldMs)
        return gestureAt(t.x, t.y, t.holdMs)
    }
    private val random = java.util.Random()

    /** Turbo's instant tap: the saved point, 40 ms hold, then the late capture fills the report. */
    private fun turboTap(pending: PendingRide, cfg: EngineConfig, packageName: String?) {
        main.postDelayed({ watchdog(pending) }, cfg.policy.timing.watchdogMs)
        val finish = { method: String ->
            val ride = ParsedRide(clickX = pending.tapX, clickY = pending.tapY, provider = pending.provider)
            listener.onTap(ride, Decision(true, true, true, true, null), pending, method, System.currentTimeMillis() - pending.detectedAtMs)
            // A touch the system refused: the offer is then read and tapped at its button (OfferFlow.onNotDispatched).
            if (method.startsWith(PostClickRetry.NOT_DISPATCHED)) giveUp(pending)
            else if (RideApps.of(packageName, cfg.targetApp) == RideApp.JEENY) lateCapture(pending, cfg, service.resources.displayMetrics.heightPixels)
        }
        val gesture = {
            if (styledGesture(pending.tapX.toFloat(), pending.tapY.toFloat(), TapStyle.BLIND_WIDTH, TapStyle.BLIND_HEIGHT)) "turbo" else "not_dispatched:gesture_refused"
        }
        // Rooted: the reference's turbo writes the touch into the screen first (A11y 816), the gesture only if that fails.
        if (!RootShell.rooted || !cfg.policy.switches.rootTap || !rideAppInFront()) { finish(gesture()); return }
        RootShell.tap(pending.tapX, pending.tapY, TapStyle.BLIND_WIDTH, TapStyle.BLIND_HEIGHT, turbo = true) { sent ->
            main.post { finish(RootTap.afterShell(sent, allowed(), flow.pending === pending) ?: gesture()) }
        }
    }

    /**
     * Screen coordinates are touched only while the ride app's window is in front (RideWindow.mayTapAt), or Sabbaq's own
     * (the live accept test): never another app's.
     */
    private fun rideAppInFront(): Boolean = RideWindow.mayTapAt(
        runCatching { service.rootInActiveWindow?.packageName?.toString() }.getOrNull()) { appOf(it, config()) != null || it == service.packageName }

    private fun gestureAt(x: Float, y: Float, holdMs: Long = config().policy.timing.minTapHoldMs): Boolean {
        if (!rideAppInFront()) return false
        app.sabbaq.fleet.FloatingBubble.letTouchesThrough()
        // A stroke at a negative point, or with no duration, throws on the main thread: clamped, and built inside the guard.
        val (px, py) = TapStyle.onScreen(x, y)
        return runCatching {
            val path = Path().apply { moveTo(px, py) }
            val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, holdMs.coerceAtLeast(1L))).build()
            service.dispatchGesture(gesture, null, null)
        }.getOrDefault(false)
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
        main.postDelayed({
            try {
                readerPool.execute {
                    val root = runCatching { service.rootInActiveWindow }.getOrNull()
                        ?.takeIf { appOf(it.packageName?.toString(), cfg) == RideApp.JEENY } ?: return@execute
                    val deadline = SystemClock.uptimeMillis() + cfg.policy.timing.lateCaptureBudgetMs
                    val late = runCatching {
                        JeenyScreenReader(cfg) { SystemClock.uptimeMillis() }.read(LiveNode(root), height, collectAddresses = true, hardDeadline = deadline)
                    }.getOrNull() ?: return@execute
                    if (pending.latePrice == null) pending.latePrice = late.price
                    if (pending.lateMinutes == null) pending.lateMinutes = late.minutes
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
        app?.let { RemoteEngine.verify(it, profileVersion(it, cfg), LiveNode(root), cfg) }
            ?: PostAcceptVerifier.verify(LiveNode(root), cfg.policy, app, app?.let { profileVersion(it, cfg) })
    }.getOrDefault(PostAcceptOutcome.Inconclusive)

    /** The driver's option: taps the confirmed trip's directions once; stops if the ride app is left. */
    private fun openDirections(attempt: Int, accepted: RideApp?) {
        if (attempt >= DirectionsButton.DELAYS_MS.size) { startTripMode(accepted); return }
        main.postDelayed({
            try {
                readerPool.execute {
                    val root = runCatching { service.rootInActiveWindow }.getOrNull()
                    val app = root?.let { appOf(it.packageName?.toString(), config()) }
                    // The other ride app's window in front for a moment: the next try finds the accepted app's.
                    val mine = DirectionsButton.searches(app, accepted)
                    val button = if (root == null || app == null || !mine) null else runCatching { DirectionsButton.find(LiveNode(root), app, config().policy) }.getOrNull()
                    main.post {
                        when {
                            app == null -> startTripMode(accepted)
                            button != null -> { clickLadder(button); startTripMode(accepted) }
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
        if (accepted != null && config().tripModeEnabled && config().policy.switches.tripMode) tripMode.start(accepted, config().policy)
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

    /** The reference engine's accept tone: alarm stream raised to max for the tone, then restored. */
    private fun playAcceptTone() {
        app.sabbaq.service.AlarmBoost.raise(service)
        runCatching {
            val tone = toneGenerator ?: ToneGenerator(AudioManager.STREAM_ALARM, 100).also { toneGenerator = it }
            tone.startTone(ACCEPT_TONE, 800)
        }
        main.postDelayed(::restoreAlarmVolume, 1000)
    }

    private fun restoreAlarmVolume() = app.sabbaq.service.AlarmBoost.release(service)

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

    private companion object {
        /** The reference engine's accept tone id (A11y 1103: startTone(86, 800)). */
        const val ACCEPT_TONE = 86
        const val PROFILE_REPORT_GAP_MS = 5_000L
        const val FOLLOW_UP_POLL_MS = 120L
        /** The longest a confirmation read looks through the screen's windows for the ride app's. */
        const val WINDOW_SEARCH_MS = 40L
        val NOISE_WIDGETS = listOf("scrollbar", "edittext", "progressbar", "seekbar", "switch", "toast")
        /** Screens read for the package's host kept for its taps. */
        const val HOST_READS = 8
        /** How long the map seen in front may be brought back by the package (trip mode lasts seconds). */
        const val HOST_FRONT_MS = 5 * 60_000L
        /** The navigation apps a driver opens after an accept: the only other apps whose kind the package learns. */
        val HOST_MAPS = setOf("com.google.android.apps.maps", "com.waze", "com.here.app.maps", "com.sygic.aura", "net.osmand",
            "app.organicmaps", "com.mapswithme.maps.pro", "com.huawei.maps.app", "ru.yandex.yandexnavi", "ru.yandex.yandexmaps")
        /** The package's telemetry: a reason prefixed "host_" and a detail in the server's own shape, no free text. */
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
