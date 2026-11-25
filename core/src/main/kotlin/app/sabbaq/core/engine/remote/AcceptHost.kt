package app.sabbaq.core.engine.remote

import app.sabbaq.core.Platform
import app.sabbaq.core.engine.Decision
import app.sabbaq.core.engine.DecisionEngine
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.EnginePolicy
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
import app.sabbaq.core.engine.WaitLog
import app.sabbaq.core.engine.DirectionsButton
import app.sabbaq.core.engine.ScreenProfile
import app.sabbaq.core.engine.ScreenProfiles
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
class AcceptHost(private val config: () -> EngineConfig, wallNow: () -> Long = { Platform.nowMs() }) {
    // The interpreter has only the wall clock: one that steps back must not hold a tap, a cool-down or a wait for the jump.
    private val clock = app.sabbaq.core.engine.SteadyClock(wallNow)
    private val now: () -> Long = { clock.now() }
    private val flow = OfferFlow(now)
    private var seq = 0
    private fun nextId(kind: String) = "$kind${++seq}"

    /** What each read in flight is for. */
    private enum class Purpose { FRAME, CONFIRM, WATCHDOG, RETRY, AFTER, DELAY, FOLLOW }
    private class Read(val purpose: Purpose, val frame: Frame?)
    private class Frame(val detectedAtMs: Long, var rereads: Int = 0, var priceHolds: Int = 0, var waits: WaitLog = WaitLog())
    private val reads = HashMap<String, Read>()
    // When the frame read (or its hold or reread wait) began: a read or a timer the phone never answered (a gate that
    // closed meanwhile, a call that failed) must not stop every frame after it (audit A2-01).
    private var frameReadingAt = 0L
    private var frameReading = false
        set(value) { field = value; if (value) frameReadingAt = now() }
    private var frameDirty = false
    private var minutesMissingSinceMs = 0L

    /** The tap decided and not yet answered, with the read it was decided on. */
    private class Planned(val ride: ParsedRide, val decision: Decision, val pending: PendingRide, val read: String, val node: Int,
                          val waits: WaitLog = WaitLog()) {
        /** The offer as the zone stage is asked about it, and how many times it waited for its destination's place. */
        var zonesRide: kotlinx.serialization.json.JsonElement? = null
        var zoneHolds = 0
        // The ids of this tap's requests and timers: an answer or a timer of an offer this one replaced is not its own
        // (audit C-1, 2026-11-24: a late zone answer tapped the next offer unchecked, an old watchdog judged a new tap).
        var zoneId: String? = null; var zoneHoldId: String? = null; var delayId: String? = null
        var watchdogId: String? = null; var lookId: String? = null; var retryId: String? = null
        val tapIds = HashSet<String>()

        fun idsFrom(o: Planned): Planned {
            zoneId = o.zoneId; zoneHoldId = o.zoneHoldId; delayId = o.delayId; watchdogId = o.watchdogId; lookId = o.lookId
            retryId = o.retryId; tapIds += o.tapIds; zoneHolds = o.zoneHolds; zonesRide = o.zonesRide
            return this
        }
    }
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
        var mapSeen = false; var backs = 0; var stuckRead: String? = null; var offline = false
    }
    private var after: After? = null

    /**
     * A live screen profile's taps after the accept tap (schema 5, "after_accept"), as the phone's own engine runs them
     * (EngineHost.followUp): each step waits for its control up to its window, polled every [FOLLOW_UP_POLL_MS], and is
     * tapped; a step that never shows ends the chain and is reported (audit I-6: the package ran none of them).
     */
    private class Follow(val profileId: String, var step: Int, var since: Long, var timerId: String = "")
    private var follow: Follow? = null

    fun handle(input: JsonObject): JsonObject {
        val out = buildJsonArray {
            when (input.s("e")) {
                "event" -> onEvent(input)
                "read" -> onRead(input)
                "timer" -> onTimer(input.s("id").orEmpty())
                "tapped" -> onTapped(input)
                "zones" -> onZones(input)
                "launched" -> if (input.s("ok") == "false") after?.let { finishTrip(it) }
                // The phone dropped the package's waits (its gate closed): nothing it waited for will come (audit A2-01).
                "reset" -> resetFrames()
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
        // A frame read held longer than any wait the policy allows plus a read was lost: read again (audit A2-01).
        if (frameReading && now() - frameReadingAt > FRAME_LEASE_MS) {
            resetFrames()
            cmd("telemetry") { put("reason", "host_frame_lease") }
        }
        // One frame read at a time: events during it read once more after it (the phone's booking).
        if (frameReading) { frameDirty = true; return }
        frameReading = true
        read(Purpose.FRAME, "active", Frame(e.l("t")?.let { clock.map(it) }?.coerceAtMost(now()) ?: now()))
    }

    private fun JsonArrayBuilder.onRead(r: JsonObject) {
        val id = r.s("id").orEmpty()
        val read = reads.remove(id) ?: return
        val cfg = config()
        val app = RideApps.of(r.s("pkg"), cfg.targetApp)
        val nodes = r.s("tree")?.let { runCatching { EngineCode.decodeTree(it) }.getOrNull() }.orEmpty()
        val root = nodes.firstOrNull()
        if (read.purpose == Purpose.FRAME) frameReading = false
        if (read.purpose == Purpose.AFTER) { afterRead(id, r.s("pkg"), r.s("front"), nodes, cfg); return }
        if (read.purpose == Purpose.FOLLOW) { followRead(id, app, nodes, cfg); return }
        if (app == null || root == null) {
            cmd("forget") { put("read", id) }
            if (read.purpose == Purpose.WATCHDOG) watchdogVerdict(PostAcceptOutcome.Inconclusive)
            if (read.purpose == Purpose.DELAY) planned?.let { notDispatched(it, "not_dispatched:changed") }
            if (read.purpose == Purpose.FRAME) cmd("report") { put("kind", "miss"); put("detail_kind", "failed"); put("reason", if (r.s("front") != null || (root != null && app == null)) "other_app" else "root_unavailable") }
            againIfDirty()
            return
        }
        val height = root.bounds().bottom.coerceAtLeast(1)
        lastHeight = height
        readNodes[id] = nodes
        // The read a planned tap will click is never the one dropped (audit C-2: confirmation reads during the zone
        // wait or the smart delay pushed it out, and the tap went out as «no_method»).
        while (readNodes.size > 8) {
            val drop = readNodes.keys.firstOrNull { it != planned?.read } ?: break
            readNodes.remove(drop)
            cmd("forget") { put("read", drop) }
        }
        val version = r.s("ver")
        val verify = { PostAcceptVerifier.verify(root, cfg.policy, app, version) }
        when (read.purpose) {
            Purpose.WATCHDOG -> { watchdogVerdict(runCatching { verify() }.getOrDefault(PostAcceptOutcome.Inconclusive)); return }
            Purpose.RETRY -> { retryOn(id, nodes, app, height, cfg, version); return }
            Purpose.DELAY -> { delayOn(id, nodes, app, height, cfg, version); return }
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
            val (priceHold, destinationHold) = FramePlan.holdParts(ride, cfg, now() - frame.detectedAtMs, frame.priceHolds, false)
            val hold = maxOf(priceHold, destinationHold)
            if (hold > 0L) {
                frame.priceHolds++
                frame.waits = frame.waits.hold(priceHold, destinationHold)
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
                val p = Planned(action.ride, action.decision, action.pending, id, node, frame.waits.arrived(ride, now() - frame.detectedAtMs))
                planned = p
                // The zone stage needs the phone's location and place cache: asked of the phone before the tap.
                if (cfg.zoneStageOn) {
                    p.zonesRide = EngineCode.encodeRide(action.ride, index)
                    askZones(p)
                } else sendTap(p, cfg)
            }
        }
        // A confirmation read that planned no tap is done with: freed here and on the phone, whose reads are kept
        // eight at a time too (EngineHost.HOST_READS), so the planned tap's read stays on both sides.
        if (read.purpose == Purpose.CONFIRM && planned?.read != id) {
            readNodes.remove(id)
            cmd("forget") { put("read", id) }
        }
        if (reread && read.purpose == Purpose.FRAME) {
            frame.rereads++
            frame.waits = frame.waits.reread(delays[frame.rereads - 1])
            timer("reread", delays[frame.rereads - 1], frame)
        } else againIfDirty()
    }

    private fun JsonArrayBuilder.againIfDirty() {
        if (frameDirty && !frameReading) { frameDirty = false; frameReading = true; read(Purpose.FRAME, "active", Frame(now())) }
    }

    private val timedFrames = HashMap<String, Frame>()

    /** Forgets the frame read and waits in flight; the next event reads the screen afresh. */
    private fun resetFrames() {
        frameReading = false
        frameDirty = false
        timedFrames.clear()
        reads.entries.removeAll { it.value.purpose == Purpose.FRAME }
    }
    private fun JsonArrayBuilder.timer(kind: String, ms: Long, frame: Frame? = null) {
        val id = nextId(kind)
        frame?.let { timedFrames[id] = it }
        if (kind == "hold" || kind == "reread") frameReading = true
        cmd("timer") { put("id", id); put("ms", ms) }
    }

    private fun JsonArrayBuilder.onTimer(id: String) {
        when {
            id.startsWith("hold") || id.startsWith("reread") -> {
                // A timer of a frame forgotten by a reset is no frame's: the read now in progress keeps its guard (audit N-9).
                val frame = timedFrames.remove(id) ?: return
                frameReading = false
                if (flow.pending == null) { frameReading = true; read(Purpose.FRAME, "active", frame) }
            }
            // The smart delay passed: the card may have moved or become another offer (the phone's afterSmartDelay).
            id.startsWith("delay") -> planned?.takeIf { it.delayId == id }?.let { p ->
                if (PostClickRetry.afterDelay(p.pending, flow.pending, null, p.node >= 0) == PostClickRetry.AfterDelay.TAP_AS_READ) sendTapNow(p)
                else read(Purpose.DELAY, "ride")
            }
            id.startsWith("zh") -> planned?.takeIf { it.zoneHoldId == id }?.let { p -> if (flow.pending === p.pending) askZones(p) }
            id.startsWith("wd") -> if (flow.pending != null && planned?.watchdogId == id) read(Purpose.WATCHDOG, "ride")
            id.startsWith("look") -> if (flow.pending != null && planned?.lookId == id && !frameReading) { frameReading = true; read(Purpose.FRAME, "active", Frame(now())) }
            id.startsWith("retry") -> if (flow.pending != null && planned?.retryId == id) read(Purpose.RETRY, "ride")
            id.startsWith("after") -> if (after != null) read(Purpose.AFTER, "active")
            id.startsWith("fu") -> follow?.takeIf { it.timerId == id }?.let { read(Purpose.FOLLOW, "ride") }
        }
    }

    private fun JsonArrayBuilder.askZones(p: Planned) {
        val id = nextId("z")
        p.zoneId = id
        cmd("zones") { put("id", id); put("read", p.read); p.zonesRide?.let { put("ride", it) }; put("accepted", true) }
    }

    private fun JsonArrayBuilder.onZones(z: JsonObject) {
        val p = planned ?: return
        // The answer to this tap's own question only: a late one for the offer it replaced decides nothing here.
        if (z.s("id") != p.zoneId) return
        p.zoneId = null
        val reject = z.s("reject")
        if (reject == null) { sendTap(p, config()); return }
        // A destination whose place is still being looked up waits for it rather than meeting «reject when unknown», as
        // on the phone (PartialFrame.zoneHoldMs; audit A2-07: here the offer was rejected at once).
        val rules = config().policy.decision
        val hold = PartialFrame.zoneHoldMs(reject, p.zoneHolds, rules.zoneHoldMs, rules.zoneHolds)
        if (hold > 0L) {
            p.zoneHolds++
            val id = nextId("zh")
            p.zoneHoldId = id
            cmd("timer") { put("id", id); put("ms", hold) }
            return
        }
        planned = null
        flow.onNotDispatched(p.pending, config().policy.timing.sameRideCooldownMs)
        cmd("report") {
            // With the offer: the phone records a rejection only with its ride, and a zone's was lost (audit A2-07).
            put("kind", "rejected"); put("read", p.read); put("ride", rideWithoutNode(p.ride))
            put("decision", decisionJson(Decision(false, p.decision.matchedPrice, p.decision.matchedTime, p.decision.matchedDestination, reject, z.s("diag"))))
            put("first", true)
        }
    }

    private fun JsonArrayBuilder.sendTap(p: Planned, cfg: EngineConfig) {
        val wd = nextId("wd")
        p.watchdogId = wd
        cmd("timer") { put("id", wd); put("ms", cfg.policy.timing.watchdogMs + p.pending.delayMs) }
        // A card that may not change after a tap that did not take sends no event: it is read when a retake is due.
        val retake = cfg.policy.timing.retakeAfterMs
        if (retake > 0L) {
            val look = nextId("look")
            p.lookId = look
            cmd("timer") { put("id", look); put("ms", retake + p.pending.delayMs + 10L) }
        }
        retries = 0
        if (p.pending.delayMs > 0L) {
            val delay = nextId("delay")
            p.delayId = delay
            cmd("timer") { put("id", delay); put("ms", p.pending.delayMs) }
        } else sendTapNow(p)
    }

    private fun JsonArrayBuilder.sendTapNow(p: Planned) {
        firstTapAtMs = now()
        ladder.clear()
        if (p.node < 0) {
            // Turbo's saved point: no node to click, a gesture there.
            cmd("tap") { put("id", tapId(p)); offer(p); put("method", "gesture"); put("x", p.pending.tapX); put("y", p.pending.tapY) }
            return
        }
        ladder += config().policy.tap.methods
        // No step could go (the read's nodes are gone): the tap is closed as sent nothing, never left waiting (A2-07).
        if (!nextStep(p)) notDispatched(p, "not_dispatched:no_method")
    }

    /** A tap id of [p]'s own: [onTapped] answers only these. */
    private fun tapId(p: Planned): String = nextId("t").also { p.tapIds += it }

    /** The offer a tap is for: the phone aims a coordinate touch at it (EngineHost.aimOfferTouch, audit A3-06). */
    private fun kotlinx.serialization.json.JsonObjectBuilder.offer(p: Planned) {
        put("identity", p.pending.identity)
        put("age", (now() - p.pending.detectedAtMs).coerceAtLeast(0L).toString())
    }

    /** The ladder's next method on the planned tap; false when none is left. */
    private fun JsonArrayBuilder.nextStep(p: Planned): Boolean {
        val nodes = readNodes[p.read].orEmpty()
        val node = nodes.getOrNull(p.node) ?: return false
        while (ladder.isNotEmpty()) {
            when (ladder.removeAt(0)) {
                "semantic" -> { cmd("tap") { put("id", tapId(p)); offer(p); put("read", p.read); put("node", p.node); put("method", "semantic") }; return true }
                "parent" -> {
                    val parent = runCatching { node.parent() }.getOrNull()
                    val at = parent?.let { nodes.indexOf(it) } ?: -1
                    if (at >= 0 && ScreenProfiles.parentAllowed(parent, config().policy.tap.maxTargetShare, lastHeight)) {
                        cmd("tap") { put("id", tapId(p)); offer(p); put("read", p.read); put("node", at); put("method", "semantic") }
                        return true
                    }
                }
                "gesture" -> { cmd("tap") { put("id", tapId(p)); offer(p); put("read", p.read); put("node", p.node); put("method", "gesture") }; return true }
            }
        }
        return false
    }

    private fun JsonArrayBuilder.onTapped(t: JsonObject) {
        val p = planned ?: return
        // The directions button's and trip mode's taps («d», «m») answer here too: they are not the offer's (audit A2-07).
        val tapId = t.s("id")
        if (tapId != null && !tapId.startsWith("t")) return
        // A tap of the offer this one replaced answers late: not this tap's (audit C-1).
        if (tapId != null && tapId !in p.tapIds) return
        val method = t.s("method").orEmpty()
        // A step of the ladder that sent nothing: the next one (semantic, parent, gesture), before any report.
        if (retries == 0 && method.startsWith(PostClickRetry.NOT_DISPATCHED) && ladder.isNotEmpty() && nextStep(p)) return
        if (retries == 0) cmd("report") {
            put("kind", "tap"); put("read", p.read); put("ride", rideWithoutNode(p.ride)); put("decision", decisionJson(p.decision))
            put("pending", pendingJson(p.pending)); put("method", method); put("latency", now() - p.pending.detectedAtMs)
            put("ladder", p.waits.detail(0L, p.pending.delayMs))
        } else cmd("report") { put("kind", "retry"); put("pending", pendingJson(p.pending)); put("method", method) }
        val cfg = config()
        if (retries == 0 && !method.startsWith(PostClickRetry.NOT_DISPATCHED)) startFollow(p.ride.profileId, cfg)
        if (method.startsWith(PostClickRetry.NOT_DISPATCHED) && retries == 0) {
            planned = null
            flow.onNotDispatched(p.pending, cfg.policy.timing.sameRideCooldownMs)
            return
        }
        // The same offer still shown: tapped again within the policy's window (PostClickRetry).
        val window = if (p.pending.provider == "bolt") cfg.policy.timing.boltClickRetryWindowMs else cfg.policy.timing.clickRetryWindowMs
        if (cfg.policy.switches.postClickRetry && now() - firstTapAtMs < window) {
            val retry = nextId("retry")
            p.retryId = retry
            cmd("timer") { put("id", retry); put("ms", cfg.policy.timing.clickRetryGapMs) }
        }
    }

    /** The read after the smart delay: the same offer is tapped at its button as read now; anything else is left. */
    private fun JsonArrayBuilder.delayOn(id: String, nodes: List<UiNode>, app: RideApp, height: Int, cfg: EngineConfig, version: String?) {
        val p = planned ?: run { cmd("forget") { put("read", id) }; return }
        val ride = runCatching { RideApps.read(app, nodes.first(), height, cfg, flow.learnedIds, now, minutesSettled = true, appVersion = version) }.getOrNull()
        val node = ride?.acceptNode?.let { nodes.indexOf(it) } ?: -1
        if (node >= 0 && PostClickRetry.afterDelay(p.pending, flow.pending, ride, true) == PostClickRetry.AfterDelay.TAP_READ_AGAIN) {
            val again = Planned(p.ride, p.decision, p.pending, id, node, p.waits).idsFrom(p)
            planned = again
            sendTapNow(again)
        } else {
            cmd("forget") { put("read", id) }
            notDispatched(p, "not_dispatched:changed")
        }
    }

    /** A decided tap that sent nothing, reported and closed as the ladder's own refusal is ([onTapped]). */
    private fun JsonArrayBuilder.notDispatched(p: Planned, method: String) {
        if (planned !== p) return
        ladder.clear()
        retries = 0
        onTapped(buildJsonObject { put("method", method) })
    }

    private fun JsonArrayBuilder.retryOn(id: String, nodes: List<UiNode>, app: RideApp, height: Int, cfg: EngineConfig, version: String?) {
        val p = planned ?: return
        val ride = runCatching { RideApps.read(app, nodes.first(), height, cfg, flow.learnedIds, now, minutesSettled = true, appVersion = version) }.getOrNull()
        val node = ride?.acceptNode
        if (node == null || !PostClickRetry.sameOffer(p.pending, flow.pending, ride)) { cmd("forget") { put("read", id) }; return }
        // The same order as the phone's own retries: the attempt counted from zero (audit A2-07).
        val method = if (PostClickRetry.usesGesture(retries)) "gesture" else "ladder"
        retries++
        cmd("tap") {
            put("id", tapId(p)); offer(p); put("read", id); put("node", nodes.indexOf(node))
            put("method", method)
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

    private fun JsonArrayBuilder.afterRead(id: String, pkg: String?, front: String?, nodes: List<UiNode>, cfg: EngineConfig) {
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
                // The phone says only the kind of a window that is not a ride app's: "map" for a known navigation app.
                val mapInFront = front == "map"
                val elapsed = t - a.startedAt
                if ((mapInFront && elapsed >= TripMode.MAP_MIN_MS) || elapsed >= TripMode.MAP_MAX_MS) {
                    if (mapInFront) a.mapSeen = true
                    cmd("launch") { put("id", nextId("l")); put("pkgs", buildJsonArray { packagesOf(other).forEach { add(it) } }) }
                    a.stage = Stage.SCAN
                    a.startedAt = t
                    afterTimer(TripMode.SCAN_MS)
                } else afterTimer(TripMode.MAP_POLL_MS)
            }
            Stage.SCAN -> {
                val other = a.other ?: return
                val here = pkg != null && packagesOf(other).any { it.equals(pkg, ignoreCase = true) }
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
                if (pkg != null && packagesOf(other).any { it.equals(pkg, ignoreCase = true) } && a.backs < TripMode.MAX_BACKS) {
                    a.backs++
                    cmd("global") { put("action", "back") }
                    afterTimer(TripMode.RETURN_CHECK_MS)
                    return
                }
                if (a.mapSeen && front != "map") cmd("launch") { put("id", nextId("l")); put("map", true); put("front", "reorder") }
                finishTrip(a)
            }
        }
    }

    private fun followSteps(profileId: String, cfg: EngineConfig) =
        cfg.policy.profiles.firstOrNull { it.id == profileId && it.mode == ScreenProfile.Mode.LIVE }?.afterAccept.orEmpty()

    private fun JsonArrayBuilder.startFollow(profileId: String?, cfg: EngineConfig) {
        if (profileId == null || followSteps(profileId, cfg).isEmpty()) return
        val f = Follow(profileId, 0, now())
        follow = f
        followTimer(f)
    }

    private fun JsonArrayBuilder.followTimer(f: Follow) {
        f.timerId = nextId("fu")
        cmd("timer") { put("id", f.timerId); put("ms", FOLLOW_UP_POLL_MS) }
    }

    private fun JsonArrayBuilder.followRead(id: String, app: RideApp?, nodes: List<UiNode>, cfg: EngineConfig) {
        val f = follow ?: run { cmd("forget") { put("read", id) }; return }
        val steps = followSteps(f.profileId, cfg)
        val s = steps.getOrNull(f.step) ?: run { follow = null; cmd("forget") { put("read", id) }; return }
        if (now() - f.since > s.withinMs) {
            cmd("report") { put("kind", "follow_up_missed"); put("profile", f.profileId); put("step", f.step) }
            follow = null
            cmd("forget") { put("read", id) }
            return
        }
        val root = nodes.firstOrNull()
        val node = if (app == null || root == null) null
            else runCatching { ScreenProfiles.followUp(s, root, root.bounds().bottom.coerceAtLeast(1), cfg.policy.tap) }.getOrNull()
        val at = node?.let { nodes.indexOf(it) } ?: -1
        if (at < 0) { cmd("forget") { put("read", id) }; followTimer(f); return }
        cmd("tap") { put("id", nextId("f")); put("read", id); put("node", at); put("method", "semantic") }
        cmd("report") { put("kind", "follow_up"); put("profile", f.profileId); put("step", f.step); put("method", "semantic") }
        f.step++
        f.since = now()
        if (f.step >= steps.size) follow = null else followTimer(f)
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

    private fun packagesOf(app: RideApp): List<String> = RideApps.packagesOf(app)

    companion object {
        /** The longest single wait the policy may command (a reread, EnginePolicy.REREAD_BOUNDS) twice, and a second for the read. */
        private val FRAME_LEASE_MS = 2 * EnginePolicy.REREAD_BOUNDS.last + 1_000L
        /** As the phone polls a follow-up step (EngineHost.FOLLOW_UP_POLL_MS). */
        private const val FOLLOW_UP_POLL_MS = 120L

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
