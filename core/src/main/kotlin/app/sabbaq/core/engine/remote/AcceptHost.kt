package app.sabbaq.core.engine.remote

import app.sabbaq.core.Platform
import app.sabbaq.core.engine.Decision
import app.sabbaq.core.engine.DecisionEngine
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.FlowAction
import app.sabbaq.core.engine.FramePlan
import app.sabbaq.core.engine.OfferFlow
import app.sabbaq.core.engine.ParsedRide
import app.sabbaq.core.engine.PartialFrame
import app.sabbaq.core.engine.PendingOutcome
import app.sabbaq.core.engine.PendingRide
import app.sabbaq.core.engine.PostAcceptOutcome
import app.sabbaq.core.engine.PostAcceptVerifier
import app.sabbaq.core.engine.PostClickRetry
import app.sabbaq.core.engine.RideApp
import app.sabbaq.core.engine.RideApps
import app.sabbaq.core.engine.UiNode
import app.sabbaq.core.engine.DirectionsButton
import app.sabbaq.core.engine.ScreenProfiles
import app.sabbaq.core.engine.TargetApp
import app.sabbaq.core.engine.TripMode
import app.sabbaq.core.engine.TripStep
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The whole accept cycle run inside the package (EngineHooks.HOST): every ride-app event, read, timer and tap result
 * comes in, and commands for the phone go out (read a window, tap a node, wait, report). It is the phone's own cycle
 * (EngineHost) on the same parts: OfferFlow for repeats, turbo-less decisions and the pending tap, FramePlan for the waits,
 * PostAcceptVerifier for the confirmation, PostClickRetry for the taps again, the zone stage asked of the phone.
 * A package switches it on by listing EngineHooks.HOST; a fix to any of it is a new package.
 */
class AcceptHost(private val config: () -> EngineConfig, private val now: () -> Long = { Platform.nowMs() }) {
    private val flow = OfferFlow(now)
    private var seq = 0
    private fun nextId(kind: String) = "$kind${++seq}"

    /** What each read in flight is for. */
    private enum class Purpose { FRAME, CONFIRM, WATCHDOG, RETRY, AFTER }
    private class Read(val purpose: Purpose, val frame: Frame?)
    private class Frame(val detectedAtMs: Long, var rereads: Int = 0, var priceHolds: Int = 0)
    private val reads = HashMap<String, Read>()
    private var frameReading = false
    private var frameDirty = false
    private var minutesMissingSinceMs = 0L

    /** The tap decided and not yet answered, with the read it was decided on. */
    private class Planned(val ride: ParsedRide, val decision: Decision, val pending: PendingRide, val read: String, val node: Int)
    private var planned: Planned? = null
    private var retries = 0
    private var firstTapAtMs = 0L
    /** The tap ladder (semantic, parent, gesture: the policy's order) run here, one command per step. */
    private val ladder = ArrayList<String>()
    private val readNodes = LinkedHashMap<String, List<UiNode>>()
    private var lastHeight = 2400

    /** After an accept: the directions button, then trip mode in the other ride app (TripMode), driven from here. */
    private enum class Stage { DIRECTIONS, WAIT_MAP, SCAN, BACK }
    private class After(val accepted: RideApp, var stage: Stage, val other: RideApp?) {
        var attempt = 0; var startedAt = 0L; var lastActionAt = 0L; var menuOpened = false
        var savedMap: String? = null; var backs = 0; var stuckRead: String? = null; var offline = false
    }
    private var after: After? = null

    fun handle(input: JsonObject): JsonObject {
        val out = buildJsonArray {
            when (input.s("e")) {
                "event" -> onEvent(input)
                "read" -> onRead(input)
                "timer" -> onTimer(input.s("id").orEmpty())
                "tapped" -> onTapped(input)
                "zones" -> onZones(input)
                "launched" -> if (input.s("ok") == "false") after?.let { finishTrip(it) }
            }
        }
        return buildJsonObject { put("cmds", out) }
    }

    private fun JsonArrayBuilder.cmd(c: String, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) = addJsonObject { put("c", c); body() }

    private fun JsonArrayBuilder.read(purpose: Purpose, window: String, frame: Frame? = null) {
        val id = nextId("r")
        reads[id] = Read(purpose, frame)
        cmd("read") { put("id", id); put("window", window); put("max", 2000) }
    }

    private fun JsonArrayBuilder.onEvent(e: JsonObject) {
        // Trip mode is working in the other ride app: nothing there is an offer to take.
        if (after?.stage.let { it == Stage.WAIT_MAP || it == Stage.SCAN || it == Stage.BACK }) return
        if (flow.pending != null) { read(Purpose.CONFIRM, "ride"); return }
        // One frame read at a time: events during it read once more after it (the phone's booking).
        if (frameReading) { frameDirty = true; return }
        frameReading = true
        read(Purpose.FRAME, "active", Frame(e.l("t") ?: now()))
    }

    private fun JsonArrayBuilder.onRead(r: JsonObject) {
        val id = r.s("id").orEmpty()
        val read = reads.remove(id) ?: return
        val cfg = config()
        val app = RideApps.of(r.s("pkg"), cfg.targetApp)
        val nodes = r.s("tree")?.let { runCatching { EngineCode.decodeTree(it) }.getOrNull() }.orEmpty()
        val root = nodes.firstOrNull()
        if (read.purpose == Purpose.FRAME) frameReading = false
        if (read.purpose == Purpose.AFTER) { afterRead(id, r.s("pkg"), nodes, cfg); return }
        if (app == null || root == null) {
            cmd("forget") { put("read", id) }
            if (read.purpose == Purpose.WATCHDOG) watchdogVerdict(PostAcceptOutcome.Inconclusive)
            if (read.purpose == Purpose.FRAME) cmd("report") { put("kind", "miss"); put("detail_kind", "failed"); put("reason", if (root == null) "root_unavailable" else "other_app") }
            againIfDirty()
            return
        }
        val height = root.bounds().bottom.coerceAtLeast(1)
        lastHeight = height
        readNodes[id] = nodes
        while (readNodes.size > 8) readNodes.remove(readNodes.keys.first())
        val version = r.s("ver")
        val verify = { PostAcceptVerifier.verify(root, cfg.policy, app, version) }
        when (read.purpose) {
            Purpose.WATCHDOG -> { watchdogVerdict(runCatching { verify() }.getOrDefault(PostAcceptOutcome.Inconclusive)); return }
            Purpose.RETRY -> { retryOn(id, nodes, app, height, cfg, version); return }
            else -> Unit
        }
        val frame = read.frame ?: Frame(now())
        var missReason: String? = null
        var missDetail: String? = null
        val delays = cfg.policy.timing.rereadDelaysMs
        val settled = !cfg.policy.switches.partialReread ||
            PartialFrame.minutesSettled(frame.rereads, delays.size, minutesMissingSinceMs, now(), delays.sum())
        val ride = runCatching {
            RideApps.read(app, root, height, cfg, flow.learnedIds, now, minutesSettled = settled, collectAddresses = cfg.needsFullTree,
                onMiss = { reason, detail -> missReason = reason; missDetail = detail }, appVersion = version)
        }.getOrNull()
        minutesMissingSinceMs = if (ride != null) 0L else PartialFrame.minutesMissingSince(minutesMissingSinceMs, missReason, missDetail, now())
        val index = HashMap<UiNode, Int>(nodes.size * 2).also { m -> nodes.forEachIndexed { i, n -> m[n] = i } }
        val waiting = flow.pending != null
        if (read.purpose == Purpose.FRAME && !waiting) {
            val hold = FramePlan.holdMs(ride, cfg, now() - frame.detectedAtMs, frame.priceHolds, false)
            if (hold > 0L) {
                frame.priceHolds++
                cmd("forget") { put("read", id) }
                timer("hold", hold, frame)
                return
            }
        }
        val reread = FramePlan.reread(ride, missReason, missDetail, frame.rereads, cfg, waiting)
        val why = missReason
        if (why != null && !reread && ride?.acceptNode == null) cmd("report") {
            put("kind", "miss"); put("read", id); put("reason", why); missDetail?.let { put("detail", it) }; put("pkg", r.s("pkg"))
        }
        if (ride?.acceptNode != null) cmd("report") { put("kind", "offer"); put("read", id); put("ride", EngineCode.encodeRide(ride, index)); put("source", "host") }
        val outcomes = ArrayList<PendingOutcome>()
        val action = flow.onFrame(ride, cfg, fromRoot = true, isJeeny = app == RideApp.JEENY, parseMs = 0L,
            frameDetectedMs = frame.detectedAtMs, verify = { runCatching { verify() }.getOrDefault(PostAcceptOutcome.Inconclusive) },
            isBolt = app == RideApp.BOLT, onPendingOutcome = { outcomes += it })
        outcomes.forEach { outcome(it) }
        when (action) {
            is FlowAction.Idle -> cmd("report") { put("kind", "idle"); put("reason", action.reason) }
            is FlowAction.Rejected -> cmd("report") {
                put("kind", "rejected"); put("read", id); put("ride", EngineCode.encodeRide(action.ride, index))
                put("decision", decisionJson(action.decision)); put("first", action.firstTimeForThisOffer)
            }
            is FlowAction.Tap -> {
                val node = action.ride.acceptNode?.let { index[it] } ?: -1
                val p = Planned(action.ride, action.decision, action.pending, id, node)
                planned = p
                // The zone stage needs the phone's location and place cache: asked of the phone before the tap.
                if (cfg.zoneStageOn) cmd("zones") { put("id", nextId("z")); put("read", id); put("ride", EngineCode.encodeRide(action.ride, index)); put("accepted", true) }
                else sendTap(p, cfg)
            }
        }
        if (reread && read.purpose == Purpose.FRAME) {
            frame.rereads++
            timer("reread", delays[frame.rereads - 1], frame)
        } else againIfDirty()
    }

    private fun JsonArrayBuilder.againIfDirty() {
        if (frameDirty && !frameReading) { frameDirty = false; frameReading = true; read(Purpose.FRAME, "active", Frame(now())) }
    }

    private val timedFrames = HashMap<String, Frame>()
    private fun JsonArrayBuilder.timer(kind: String, ms: Long, frame: Frame? = null) {
        val id = nextId(kind)
        frame?.let { timedFrames[id] = it }
        if (kind == "hold" || kind == "reread") frameReading = true
        cmd("timer") { put("id", id); put("ms", ms) }
    }

    private fun JsonArrayBuilder.onTimer(id: String) {
        when {
            id.startsWith("hold") || id.startsWith("reread") -> {
                val frame = timedFrames.remove(id)
                frameReading = false
                if (flow.pending == null && frame != null) { frameReading = true; read(Purpose.FRAME, "active", frame) }
            }
            id.startsWith("delay") -> planned?.let { sendTapNow(it) }
            id.startsWith("wd") -> if (flow.pending != null) read(Purpose.WATCHDOG, "ride")
            id.startsWith("retry") -> if (flow.pending != null && planned != null) read(Purpose.RETRY, "ride")
            id.startsWith("after") -> if (after != null) read(Purpose.AFTER, "active")
        }
    }

    private fun JsonArrayBuilder.onZones(z: JsonObject) {
        val p = planned ?: return
        val reject = z.s("reject")
        if (reject == null) { sendTap(p, config()); return }
        planned = null
        flow.onNotDispatched(p.pending, config().policy.timing.sameRideCooldownMs)
        cmd("report") {
            put("kind", "rejected"); put("read", p.read)
            put("decision", decisionJson(Decision(false, p.decision.matchedPrice, p.decision.matchedTime, p.decision.matchedDestination, reject, z.s("diag"))))
            put("first", true)
        }
    }

    private fun JsonArrayBuilder.sendTap(p: Planned, cfg: EngineConfig) {
        cmd("timer") { put("id", nextId("wd")); put("ms", cfg.policy.timing.watchdogMs + p.pending.delayMs) }
        retries = 0
        if (p.pending.delayMs > 0L) cmd("timer") { put("id", nextId("delay")); put("ms", p.pending.delayMs) } else sendTapNow(p)
    }

    private fun JsonArrayBuilder.sendTapNow(p: Planned) {
        firstTapAtMs = now()
        ladder.clear()
        if (p.node < 0) {
            // Turbo's saved point: no node to click, a gesture there.
            cmd("tap") { put("id", nextId("t")); put("method", "gesture"); put("x", p.pending.tapX); put("y", p.pending.tapY) }
            return
        }
        ladder += config().policy.tap.methods
        nextStep(p)
    }

    /** The ladder's next method on the planned tap; false when none is left. */
    private fun JsonArrayBuilder.nextStep(p: Planned): Boolean {
        val nodes = readNodes[p.read].orEmpty()
        val node = nodes.getOrNull(p.node) ?: return false
        while (ladder.isNotEmpty()) {
            when (ladder.removeAt(0)) {
                "semantic" -> { cmd("tap") { put("id", nextId("t")); put("read", p.read); put("node", p.node); put("method", "semantic") }; return true }
                "parent" -> {
                    val parent = runCatching { node.parent() }.getOrNull()
                    val at = parent?.let { nodes.indexOf(it) } ?: -1
                    if (at >= 0 && ScreenProfiles.parentAllowed(parent, config().policy.tap.maxTargetShare, lastHeight)) {
                        cmd("tap") { put("id", nextId("t")); put("read", p.read); put("node", at); put("method", "semantic") }
                        return true
                    }
                }
                "gesture" -> { cmd("tap") { put("id", nextId("t")); put("read", p.read); put("node", p.node); put("method", "gesture") }; return true }
            }
        }
        return false
    }

    private fun JsonArrayBuilder.onTapped(t: JsonObject) {
        val p = planned ?: return
        val method = t.s("method").orEmpty()
        // A step of the ladder that sent nothing: the next one (semantic, parent, gesture), before any report.
        if (retries == 0 && method.startsWith(PostClickRetry.NOT_DISPATCHED) && ladder.isNotEmpty() && nextStep(p)) return
        if (retries == 0) cmd("report") {
            put("kind", "tap"); put("read", p.read); put("ride", rideWithoutNode(p.ride)); put("decision", decisionJson(p.decision))
            put("pending", pendingJson(p.pending)); put("method", method); put("latency", now() - p.pending.detectedAtMs)
        } else cmd("report") { put("kind", "retry"); put("pending", pendingJson(p.pending)); put("method", method) }
        val cfg = config()
        if (method.startsWith(PostClickRetry.NOT_DISPATCHED) && retries == 0) {
            planned = null
            flow.onNotDispatched(p.pending, cfg.policy.timing.sameRideCooldownMs)
            return
        }
        // The same offer still shown: tapped again within the policy's window (PostClickRetry).
        if (cfg.policy.switches.postClickRetry && now() - firstTapAtMs < cfg.policy.timing.clickRetryWindowMs)
            cmd("timer") { put("id", nextId("retry")); put("ms", cfg.policy.timing.clickRetryGapMs) }
    }

    private fun JsonArrayBuilder.retryOn(id: String, nodes: List<UiNode>, app: RideApp, height: Int, cfg: EngineConfig, version: String?) {
        val p = planned ?: return
        val ride = runCatching { RideApps.read(app, nodes.first(), height, cfg, flow.learnedIds, now, minutesSettled = true, appVersion = version) }.getOrNull()
        val node = ride?.acceptNode
        if (node == null || !PostClickRetry.sameOffer(p.pending, flow.pending, ride)) { cmd("forget") { put("read", id) }; return }
        retries++
        cmd("tap") {
            put("id", nextId("t")); put("read", id); put("node", nodes.indexOf(node))
            put("method", if (PostClickRetry.usesGesture(retries)) "gesture" else "ladder")
        }
    }

    private fun JsonArrayBuilder.watchdogVerdict(verdict: PostAcceptOutcome) {
        val p = flow.pending ?: return
        flow.onWatchdog(p) { verdict }?.let { outcome(it) }
    }

    private fun JsonArrayBuilder.outcome(o: PendingOutcome) {
        if (planned?.pending === o.pending) planned = null
        if (o is PendingOutcome.Confirmed) RideApp.entries.firstOrNull { it.name.equals(o.pending.provider, ignoreCase = true) }?.let { startAfter(it) }
        cmd("report") {
            put("kind", "outcome"); put("pending", pendingJson(o.pending))
            when (o) {
                is PendingOutcome.Confirmed -> { put("outcome", "confirmed"); put("late", o.late) }
                is PendingOutcome.NewOfferAppeared -> put("outcome", "new_offer")
                is PendingOutcome.ConfirmationTimeout -> { put("outcome", "timeout"); put("elapsed", o.elapsedMs) }
                is PendingOutcome.Disappeared -> put("outcome", "disappeared")
            }
        }
    }

    private fun rideWithoutNode(r: ParsedRide): JsonObject = EngineCode.encodeRide(r, emptyMap())

    private fun JsonArrayBuilder.startAfter(accepted: RideApp) {
        val cfg = config()
        val tripOn = cfg.tripModeEnabled && cfg.policy.switches.tripMode
        val other = if (tripOn) TripMode.otherApp(accepted) else null
        when {
            cfg.autoOpenMaps -> { after = After(accepted, Stage.DIRECTIONS, other); afterTimer(DirectionsButton.DELAYS_MS[0]) }
            other != null -> startTrip(After(accepted, Stage.WAIT_MAP, other))
            else -> after = null
        }
    }

    private fun JsonArrayBuilder.afterTimer(ms: Long) = cmd("timer") { put("id", nextId("after")); put("ms", ms) }

    private fun JsonArrayBuilder.startTrip(a: After) {
        val other = a.other ?: run { after = null; return }
        after = a
        a.stage = Stage.WAIT_MAP
        a.startedAt = now()
        cmd("watch") { put("pkgs", buildJsonArray { packagesOf(other).forEach { add(it) } }) }
        afterTimer(TripMode.MAP_POLL_MS)
    }

    private fun JsonArrayBuilder.afterRead(id: String, pkg: String?, nodes: List<UiNode>, cfg: EngineConfig) {
        val a = after ?: return
        val root = nodes.firstOrNull()
        val t = now()
        when (a.stage) {
            Stage.DIRECTIONS -> {
                val app = RideApps.of(pkg, cfg.targetApp)
                val mine = DirectionsButton.searches(app, a.accepted)
                val button = if (root == null || app == null || !mine) null else runCatching { DirectionsButton.find(root, app, cfg.policy) }.getOrNull()
                when {
                    app == null -> next(a)
                    button != null -> { cmd("tap") { put("id", nextId("d")); put("read", id); put("node", nodes.indexOf(button)); put("method", "semantic") }; next(a) }
                    a.attempt + 1 >= DirectionsButton.DELAYS_MS.size -> {
                        if (mine) cmd("report") { put("kind", "directions_missing"); put("read", id); put("app", app.name) }
                        next(a)
                    }
                    else -> { a.attempt++; afterTimer(DirectionsButton.DELAYS_MS[a.attempt]) }
                }
            }
            Stage.WAIT_MAP -> {
                val other = a.other ?: return
                val mapInFront = pkg != null && RideApps.of(pkg, TargetApp.BOTH) == null && !isSystem(pkg)
                val elapsed = t - a.startedAt
                if ((mapInFront && elapsed >= TripMode.MAP_MIN_MS) || elapsed >= TripMode.MAP_MAX_MS) {
                    if (mapInFront) a.savedMap = pkg
                    cmd("launch") { put("id", nextId("l")); put("pkgs", buildJsonArray { packagesOf(other).forEach { add(it) } }) }
                    a.stage = Stage.SCAN
                    a.startedAt = t
                    afterTimer(TripMode.SCAN_MS)
                } else afterTimer(TripMode.MAP_POLL_MS)
            }
            Stage.SCAN -> {
                val other = a.other ?: return
                val here = pkg != null && pkg in packagesOf(other)
                if (t - a.startedAt > TripMode.TIMEOUT_MS) {
                    a.stuckRead = if (here) id else null
                    a.stage = Stage.BACK; a.backs = 0; afterTimer(0L); return
                }
                if (here && root != null) {
                    when (val step = runCatching { if (other == RideApp.PETRA) TripMode.petraStep(root, cfg.policy) else TripMode.jeenyStep(root, a.menuOpened, cfg.policy) }.getOrDefault(TripStep.Wait)) {
                        is TripStep.Done -> { a.offline = true; a.stage = Stage.BACK; a.backs = 0; afterTimer(0L); return }
                        is TripStep.Tap -> if (t - a.lastActionAt >= TripMode.ACT_GAP_MS) {
                            a.lastActionAt = t
                            if (other == RideApp.JEENY) a.menuOpened = true
                            cmd("tap") { put("id", nextId("m")); put("read", id); put("node", nodes.indexOf(step.node)); put("method", "semantic") }
                        }
                        is TripStep.Wait -> Unit
                    }
                }
                afterTimer(TripMode.SCAN_MS)
            }
            Stage.BACK -> {
                val other = a.other ?: return
                if (pkg != null && pkg in packagesOf(other) && a.backs < TripMode.MAX_BACKS) {
                    a.backs++
                    cmd("global") { put("action", "back") }
                    afterTimer(TripMode.RETURN_CHECK_MS)
                    return
                }
                a.savedMap?.let { map -> if (pkg != map) cmd("launch") { put("id", nextId("l")); put("pkgs", buildJsonArray { add(map) }); put("front", "reorder") } }
                finishTrip(a)
            }
        }
    }

    /** The directions step is over: trip mode next when the driver asked for it. */
    private fun JsonArrayBuilder.next(a: After) {
        if (a.other != null) startTrip(a) else after = null
    }

    private fun JsonArrayBuilder.finishTrip(a: After) {
        after = null
        cmd("watch") { put("pkgs", buildJsonArray { }) }
        cmd("report") { put("kind", "trip_finished"); put("app", a.other?.name ?: ""); put("offline", a.offline); a.stuckRead?.let { put("read", it) } }
    }

    private fun isSystem(pkg: String) = pkg == "android" || "systemui" in pkg || "launcher" in pkg

    private fun packagesOf(app: RideApp): List<String> = when (app) {
        RideApp.JEENY -> listOf(RideApps.JEENY_PACKAGE)
        RideApp.PETRA -> listOf("com.PetraRide_Captain", RideApps.PETRA_PACKAGE)
        RideApp.BOLT -> listOf(RideApps.BOLT_PACKAGE)
    }

    companion object {
        fun decisionJson(d: Decision): JsonObject = buildJsonObject {
            put("accept", d.accept); put("price", d.matchedPrice); put("time", d.matchedTime); put("dest", d.matchedDestination)
            d.reason?.let { put("reason", it) }; d.diagnostic?.let { put("diag", it) }; put("zones", d.zoneStage)
        }

        fun pendingJson(p: PendingRide): JsonObject = buildJsonObject {
            p.price?.let { put("price", it) }; p.minutes?.let { put("minutes", it) }; p.destination?.let { put("destination", it) }
            put("identity", p.identity); put("detectedAtMs", p.detectedAtMs); put("clickedAtMs", p.clickedAtMs); put("delayMs", p.delayMs)
            put("tapX", p.tapX); put("tapY", p.tapY); put("provider", p.provider)
        }

        private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.content
        private fun JsonObject.l(k: String) = s(k)?.toDoubleOrNull()?.toLong()
    }
}
