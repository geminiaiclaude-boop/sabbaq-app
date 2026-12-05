package app.sabbaq.service.engine
import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.RideApp
import app.sabbaq.core.engine.RideApps
import app.sabbaq.core.engine.RootTap
import app.sabbaq.core.engine.EngineHooks
import app.sabbaq.fleet.RemoteEngine
import app.sabbaq.core.engine.TapStyle
import app.sabbaq.core.engine.PendingOutcome
import app.sabbaq.core.engine.UiNode
import app.sabbaq.core.engine.TapLadder
import app.sabbaq.core.engine.TapLadderThreads
import app.sabbaq.core.engine.RideWindow
import app.sabbaq.core.TelemetryStage
import app.sabbaq.telemetry.TelemetryRepository
import java.util.concurrent.RejectedExecutionException
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import app.sabbaq.service.engine.EngineHost.Companion.HOST_DETAIL
import app.sabbaq.service.engine.EngineHost.Companion.HOST_FRONT_MS
import app.sabbaq.service.engine.EngineHost.Companion.HOST_IDLE_RELEASE_MS
import app.sabbaq.service.engine.EngineHost.Companion.HOST_MAX_CMDS
import app.sabbaq.service.engine.EngineHost.Companion.HOST_MAX_DEPTH
import app.sabbaq.service.engine.EngineHost.Companion.HOST_MAX_TIMERS
import app.sabbaq.service.engine.EngineHost.Companion.HOST_REASON
import app.sabbaq.service.engine.EngineHost.Companion.HOST_RETRY_MS
import app.sabbaq.service.engine.EngineHost.HostOffer

// The remote engine's host protocol (EngineHooks.HOST), apart from the built-in accept cycle (audit 02 I-04).

internal fun EngineHost.hostEvent(event: AccessibilityEvent) {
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
internal fun EngineHost.stamped(input: kotlinx.serialization.json.JsonObject): kotlinx.serialization.json.JsonObject =
    kotlinx.serialization.json.JsonObject(input + ("mono" to kotlinx.serialization.json.JsonPrimitive(SystemClock.elapsedRealtime())))

/**
 * Hands [input] to the package's host and carries out its commands, in the order the package gave them (HostOrder).
 * An input the package could not take yet waits behind the ones before it (HostBacklog) and is sent again; one that
 * was sent and got no answer is not (the package may have acted on it).
 */
internal fun EngineHost.hostSend(input: kotlinx.serialization.json.JsonObject) {
    // A command's answer (a tap's result, a refusal) goes back to the package at once, inside the same call; a
    // package looping on them would nest without end on the main thread. Past [HOST_MAX_DEPTH] the answer goes on the
    // next turn of the main thread instead (audit A3-04).
    if (hostDepth >= HOST_MAX_DEPTH) { postSafe("host") { if (cycleHosted()) hostSend(input) }; return }
    val stampedInput = stamped(input)
    if (!hostBacklog.isEmpty) { hostBacklog.add(stampedInput); return }
    if (!hostCall(stampedInput)) { hostBacklog.add(stampedInput); main.removeCallbacks(hostDrain); main.postDelayed(hostDrain, HOST_RETRY_MS) }
}

/**
 * One input to the accept cycle's machine (audit 10 UPG-13): the remote package's when it runs the cycle, else, with
 * tap.cycle = "machine", the same machine (AcceptHost) on the phone itself, so the built-in path and the remote one are
 * one code. The phone's machine answers at once; it is called by one thread at a time, as the package's isolate is.
 */
internal fun EngineHost.cycleCall(input: kotlinx.serialization.json.JsonObject, cfg: EngineConfig,
                                  timeoutMs: Long = RemoteEngine.HOOK_TIMEOUT_MS, onMain: Boolean = true): RemoteEngine.HostCall = when {
    RemoteEngine.hosts -> RemoteEngine.host(input, cfg, timeoutMs, onMain)
    cfg.policy.tap.cycle == app.sabbaq.core.engine.TapRules.CYCLE_MACHINE ->
        runCatching { RemoteEngine.HostCall.Answer(synchronized(localCycle) { localCycle.handle(input) }) }.getOrElse {
            TelemetryRepository.trace(TelemetryStage.UPDATE_STATE, "rc_machine_fail", detail = app.sabbaq.ErrorWhere.of(it))
            RemoteEngine.HostCall.Lost
        }
    else -> RemoteEngine.HostCall.Lost
}

/** One call on the main thread; false when the package could not take it yet. */
internal fun EngineHost.hostCall(input: kotlinx.serialization.json.JsonObject): Boolean {
    val cfg = config()
    hostDepth++
    try {
        return when (val r = cycleCall(input, cfg)) {
            is RemoteEngine.HostCall.Answer -> { hostApply(r.json, cfg); true }
            RemoteEngine.HostCall.Busy -> false
            RemoteEngine.HostCall.Lost -> true
        }
    } finally {
        hostDepth--
    }
}

/** An answer of the package: run now in its order, or held until the answer before it comes (HostOrder). */
internal fun EngineHost.hostApply(answer: kotlinx.serialization.json.JsonObject, cfg: EngineConfig) {
    val ready = hostOrder.offer(answer)
    ready.forEach { hostRun(it, cfg) }
    if (hostOrder.waiting) { main.removeCallbacks(hostFlush); main.postDelayed(hostFlush, RemoteEngine.READ_TIMEOUT_MS) }
    else main.removeCallbacks(hostFlush)
}

internal fun EngineHost.hostRun(answer: kotlinx.serialization.json.JsonObject, cfg: EngineConfig) {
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
internal fun EngineHost.hostDeliverRead(input: kotlinx.serialization.json.JsonObject) {
    if (!cycleHosted()) return
    val cfg = config()
    val answer = (cycleCall(stamped(input), cfg, RemoteEngine.READ_TIMEOUT_MS, onMain = false) as? RemoteEngine.HostCall.Answer)?.json ?: return
    postSafe("host") {
        if (!cycleHosted()) return@postSafe
        hostApply(answer, cfg)
        // The main thread's inputs that waited behind this read go now.
        if (!hostBacklog.isEmpty) { main.removeCallbacks(hostDrain); main.post(hostDrain) }
    }
}

/** Posts [input] to the package from any thread, on the main thread where its commands run. */
internal fun EngineHost.hostPost(input: kotlinx.serialization.json.JsonObject) { postSafe("host") { if (cycleHosted()) hostSend(input) } }

internal fun EngineHost.hostNode(c: kotlinx.serialization.json.JsonObject): UiNode? = c.s("read")?.let { hostReads[it] }?.getOrNull(c.i("node") ?: -1)
internal fun EngineHost.hostApp(name: String?) = RideApp.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }

internal fun EngineHost.hostCommand(c: kotlinx.serialization.json.JsonObject, cfg: EngineConfig) {
    val id = c.s("id") ?: ""
    // An acting command runs only while the gate is open, as the phone's own taps (HostGate).
    val endsWatch = c.s("c") == "watch" && (c["pkgs"] as? kotlinx.serialization.json.JsonArray).isNullOrEmpty()
    if (!HostGate.mayRun(c.s("c"), allowed(), endsWatch)) {
        HostGate.refusal(c.s("c"), id)?.let { hostSend(it) }
        return
    }
    when (c.s("c")) {
        "read" -> {
            // A read the package wants answered at once (async false) runs on the main thread: 200 nodes at most there
            // (audit 02 M-04: up to 4000 were walked on it); on the reader thread up to 4000.
            val max = (c.i("max") ?: 2000).coerceIn(50, if (c.s("async") == "false") 200 else 4000)
            val window = c.s("window")
            // Taken on the main thread when the command arrives: the reader thread never reads the field the next
            // event replaces (audit M-03), and reads its own copy of the node (Gemini 279 #56: a node is not made for two
            // threads, and the main thread may look at the event's node again).
            val source = hostSource?.let { runCatching { copyOf(it) }.getOrNull() }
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
                    trimHostReads()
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
                        RootShell.tap(aimed.first, aimed.second, c.i("w") ?: TapStyle.BLIND_WIDTH, c.i("h") ?: TapStyle.BLIND_HEIGHT, cfg.turboModeEnabled, rootDisplay(), cfg.policy.tap.rootWrite) { sent ->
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
                    if (cycleHosted()) hostSend(kotlinx.serialization.json.buildJsonObject { put("e", "reset") })
                    return@Runnable
                }
                if (cycleHosted()) hostSend(kotlinx.serialization.json.buildJsonObject { put("e", "timer"); put("id", id) })
            }
            hostTimers[id] = r
            main.postDelayed(r, (c.i("ms") ?: 0).toLong().coerceIn(0L, 120_000L))
        }
        "cancel" -> hostTimers.remove(id)?.let(main::removeCallbacks)
        "forget" -> synchronized(hostReads) { hostReads.remove(c.s("read") ?: id) }
        "pin" -> synchronized(hostReads) { hostPinned = c.s("read")?.takeIf { it in hostReads } }
        "zones" -> {
            val nodes = synchronized(hostReads) { c.s("read")?.let { hostReads[it] } }.orEmpty()
            val ride = c.o("ride")?.let { app.sabbaq.core.engine.remote.EngineCode.rideFrom(it, nodes) } ?: return
            val accepted = c.s("accepted") != "false"
            try {
                // On the reader threads: the package decides the offer on this answer.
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
internal fun EngineHost.hostReport(c: kotlinx.serialization.json.JsonObject) {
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

internal fun EngineHost.hostOutcome(outcome: PendingOutcome) {
    if (outcome is PendingOutcome.Confirmed) playAcceptTone()
    listener.onPendingOutcome(outcome)
}

/**
 * A node the package may act on: of a ride app the driver works on, and with trip mode on of any ride app, since trip
 * mode works in the other one (audit A2-05: with one app chosen, every step of trip mode in the other was refused).
 */
internal fun EngineHost.hostRideAppNode(node: UiNode?, cfg: EngineConfig): Boolean {
    val live = node as? LiveNode ?: return node != null
    val target = if (cfg.tripModeEnabled) app.sabbaq.core.engine.TargetApp.BOTH else cfg.targetApp
    return RideApps.of(live.packageName, target) != null
}

/** A copy of [node] for another thread; the system's own copy, the same window and connection (Gemini 279 #56). */
@Suppress("DEPRECATION")
private fun copyOf(node: android.view.accessibility.AccessibilityNodeInfo): android.view.accessibility.AccessibilityNodeInfo =
    if (android.os.Build.VERSION.SDK_INT >= 33) android.view.accessibility.AccessibilityNodeInfo(node)
    else android.view.accessibility.AccessibilityNodeInfo.obtain(node)
