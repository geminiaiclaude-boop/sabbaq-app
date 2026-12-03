package app.sabbaq.core.engine.remote

import app.sabbaq.core.Platform
import app.sabbaq.core.engine.Decision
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
import app.sabbaq.core.engine.RideWindow
import app.sabbaq.core.engine.TapLadder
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
 * (EngineHost) on the same parts: OfferFlow for repeats, the turbo tap and the pending tap, FramePlan for the waits,
 * TapLadder's order (a root touch first on a rooted phone, a refused click read again and clicked once more),
 * PostClickRetry for the taps again and a button that moved, PostAcceptVerifier for the confirmation, the late capture
 * of a Jeeny destination, the zone stage asked of the phone. A package switches it on by listing EngineHooks.HOST; a
 * fix to any of it is a new package.
 */
class AcceptHost(private val config: () -> EngineConfig, wallNow: () -> Long = { Platform.nowMs() }) {
    // The interpreter has only the wall clock: one that steps back must not hold a tap, a cool-down or a wait for the jump.
    private val clock = app.sabbaq.core.engine.SteadyClock(wallNow)
    /**
     * The phone's own steady clock (elapsed time, "mono" on every input) when it sends one (audit 10 UPG-07): the wall
     * clock moved forward by the network ended every wait and cool-down at once, and only a backward step was caught.
     */
    private var mono: Long? = null
    private val now: () -> Long = { mono ?: clock.now() }
    private val flow = OfferFlow(now)
    private var seq = 0
    private fun nextId(kind: String) = "$kind${++seq}"
    /** Each answer's place in the package's order: the phone runs answers in this order, whichever thread had each. */
    private var answered = 0L

    /** What each read in flight is for. */
    private enum class Purpose { FRAME, CONFIRM, WATCHDOG, RETRY, AFTER, DELAY, FOLLOW, LATE }
    /** [owner]: the planned tap a delay, retry or watchdog read was asked for (Gemini 279 #121). */
    private class Read(val purpose: Purpose, val frame: Frame?, val owner: Planned? = null)
    private class Frame(val detectedAtMs: Long, var rereads: Int = 0, var priceHolds: Int = 0, var waits: WaitLog = WaitLog())
    private val reads = HashMap<String, Read>()
    // When the frame read (or its hold or reread wait) began: a read or a timer the phone never answered (a gate that
    // closed meanwhile, a call that failed) must not stop every frame after it (audit A2-01).
    private var frameReadingAt = 0L
    private var frameReading = false
        set(value) { field = value; if (value) frameReadingAt = now() }
    private var frameDirty = false
    private var minutesMissingSinceMs = 0L
    private var minutesMissingApp: RideApp? = null
    // One confirmation read at a time while a tap waits, as the phone books one read (audit 10 UPG-02): every content
    // event of a card being drawn asked for a whole window read of its own on the phone's two reader threads.
    private var confirmReading = false
    private var confirmReadingAt = 0L
    private var confirmDirty = false
    /** Whether the phone can write a touch into the screen (rooted, the policy's root switch on): its event says so. */
    private var rooted = false

    /** The tap decided and not yet answered, with the read it was decided on. */
    private class Planned(val ride: ParsedRide, val decision: Decision, val pending: PendingRide, val read: String, val node: Int,
                          val waits: WaitLog = WaitLog(), val turbo: Boolean = false) {
        /** The offer as the zone stage is asked about it, and how many times it waited for its destination's place. */
        var zonesRide: kotlinx.serialization.json.JsonElement? = null
        var zoneHolds = 0
        // The ids of this tap's requests and timers: an answer or a timer of an offer this one replaced is not its own
        // (audit C-1, 2026-11-24: a late zone answer tapped the next offer unchecked, an old watchdog judged a new tap).
        var zoneId: String? = null; var zoneHoldId: String? = null; var delayId: String? = null
        var watchdogId: String? = null; var lookId: String? = null; var retryId: String? = null
        var refreshId: String? = null; var lateId: String? = null
        val tapIds = HashSet<String>()
        /** A tap of it reached the ride app; until then a closed gate closes it as sent nothing. */
        var sent = false
        var sentAtMs = 0L
        /**
         * Whether its first ladder sent nothing while the button may only have moved (the retries may still send its
         * first tap): the phone's own state of the tap (TapSession, audit 10 UPG-13), the same transitions on both paths.
         */
        var session = app.sabbaq.core.engine.TapSession()
        /** A click the ride app held past the cap may still land: such a tap waits for its confirmation (PostClickRetry). */
        var held = false
        /** The node was read again after a refused click; [gone] when it no longer exists (TapLadder). */
        var refreshTried = false
        var gone = false
        var retryAttempt = 0
        /** The first ladder answered (sent, held or given up): what answers after it is a tap again. */
        var ladderDone = false
        /** The phone dropped its watchdog (its gate closed meanwhile): set again when events come back. */
        var watchdogLost = false

        fun idsFrom(o: Planned): Planned {
            zoneId = o.zoneId; zoneHoldId = o.zoneHoldId; delayId = o.delayId; watchdogId = o.watchdogId; lookId = o.lookId
            retryId = o.retryId; refreshId = o.refreshId; lateId = o.lateId; tapIds += o.tapIds; zoneHolds = o.zoneHolds
            zonesRide = o.zonesRide; sent = o.sent; sentAtMs = o.sentAtMs; session = o.session; held = o.held
            retryAttempt = o.retryAttempt; watchdogLost = o.watchdogLost; ladderDone = o.ladderDone
            return this
        }

        fun timerIds(): List<String> = listOfNotNull(zoneHoldId, delayId, watchdogId, lookId, retryId, lateId)
    }
    private var planned: Planned? = null
    private var firstTapAtMs = 0L
    /** The tap ladder (root, semantic, parent, gesture: the policy's order) run here, one command per step. */
    private val ladder = ArrayList<String>()
    private val readNodes = LinkedHashMap<String, List<UiNode>>()
    private var lastHeight = 2400

    /** After an accept: the directions button, then trip mode in the other ride app (TripMode), driven from here. */
    private enum class Stage { DIRECTIONS, WAIT_MAP, SCAN, BACK }
    private class After(val accepted: RideApp, var stage: Stage, val other: RideApp?) {
        var attempt = 0; var startedAt = 0L; var lastActionAt = 0L; var menuOpened = false
        var mapSeen = false; var backs = 0; var stuckRead: String? = null; var offline = false
        /** This trip's own timer and launch: one of an earlier trip ends nothing here (audit 10 UPG-01). */
        var timerId: String? = null; var launchId: String? = null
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
        input.l("mono")?.let { m -> if (mono.let { it == null || m > it }) mono = m }
        val out = buildJsonArray {
            when (input.s("e")) {
                "event" -> onEvent(input)
                "read" -> onRead(input)
                "timer" -> onTimer(input.s("id").orEmpty())
                "tapped" -> onTapped(input)
                "refreshed" -> onRefreshed(input)
                "zones" -> onZones(input)
                "launched" -> after?.let { a -> if (input.s("ok") == "false" && input.s("id") == a.launchId) finishTrip(a) }
                // The phone dropped the package's waits (its gate closed): nothing it waited for will come (audit A2-01).
                "reset" -> onReset()
            }
        }
        return buildJsonObject { put("cmds", out); put("seq", ++answered) }
    }

    private fun JsonArrayBuilder.cmd(c: String, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) = addJsonObject { put("c", c); body() }

    private fun JsonArrayBuilder.read(purpose: Purpose, window: String, frame: Frame? = null, owner: Planned? = null): String {
        val id = nextId("r")
        reads[id] = Read(purpose, frame, owner)
        cmd("read") { put("id", id); put("window", window); put("max", 2000) }
        return id
    }

    /** The planned tap is over or replaced: its waiting timers are cancelled on the phone (audit 10 UPG-01). */
    private fun JsonArrayBuilder.setPlanned(next: Planned?) {
        val old = planned
        if (old != null && old !== next && (next == null || next.pending !== old.pending)) old.timerIds().forEach { id -> cmd("cancel") { put("id", id) } }
        planned = next
        // The phone keeps the planned tap's read whatever else it reads (Gemini 279 #122): it drops its oldest read past
        // eight, and the tap's own was among them while confirmations and watchdogs read on. Older phones ignore «pin».
        if (next != null && next.read != old?.read) cmd("pin") { put("read", next.read) }
    }

    private fun JsonArrayBuilder.onEvent(e: JsonObject) {
        rooted = e.s("root") == "true"
        // Trip mode is working in the other ride app: nothing there is an offer to take.
        if (after?.stage.let { it == Stage.WAIT_MAP || it == Stage.SCAN || it == Stage.BACK }) return
        val cfg = config()
        planned?.takeIf { it.watchdogLost && flow.pending === it.pending }?.let { p -> armWatchdog(p, cfg) }
        if (flow.pending != null) { confirmRead(); return }
        // Turbo's instant tap (EngineHost.turboTap): an offer word seen in the event's node, the screen lit and unlocked,
        // the saved point touched before any read.
        if (cfg.instantTurbo && e.s("lit") == "true" && e.s("seen") == "true") {
            val provider = RideApps.of(e.s("pkg"), cfg.targetApp)?.name?.lowercase() ?: "jeeny"
            flow.onTurboSignal(cfg, now(), provider)?.let { pending -> turboTap(pending, cfg); return }
        }
        // A frame read held longer than any wait the policy allows plus a read was lost: read again (audit A2-01).
        if (frameReading && now() - frameReadingAt > FRAME_LEASE_MS) {
            resetFrames()
            cmd("telemetry") { put("reason", "host_frame_lease") }
        }
        // One frame read at a time: events during it read once more after it (the phone's booking).
        if (frameReading) { frameDirty = true; return }
        frameReading = true
        read(Purpose.FRAME, "active", Frame(eventTime(e)))
    }

    /** When the event happened, on the clock [now] runs on: the phone's elapsed clock, else the wall clock mapped. */
    private fun eventTime(e: JsonObject): Long =
        (if (mono != null) e.l("tm") else e.l("t")?.let { clock.map(it) })?.coerceAtMost(now()) ?: now()

    private fun JsonArrayBuilder.confirmRead() {
        if (confirmReading && now() - confirmReadingAt <= FRAME_LEASE_MS) { confirmDirty = true; return }
        confirmReading = true
        confirmReadingAt = now()
        confirmDirty = false
        read(Purpose.CONFIRM, "ride")
    }

    private fun JsonArrayBuilder.onRead(r: JsonObject) {
        val id = r.s("id").orEmpty()
        val read = reads.remove(id) ?: return
        val cfg = config()
        val app = RideApps.of(r.s("pkg"), cfg.targetApp)
        // The tree as an array inside the input (this phone on), or as text (an older phone): read once either way.
        val nodes = ((r["tree"] as? JsonArray)?.let { runCatching { EngineCode.decodeTree(it) }.getOrNull() }
            ?: r.s("tree")?.let { runCatching { EngineCode.decodeTree(it) }.getOrNull() }).orEmpty()
        val root = nodes.firstOrNull()
        if (read.purpose == Purpose.FRAME) frameReading = false
        if (read.purpose == Purpose.CONFIRM) confirmReading = false
        // An answer for a tap that is over or replaced since it was asked (Gemini 279 #121): it says nothing about the tap
        // planned now, which a delay or retry would have tapped with this older read, or a watchdog judged by it.
        if (read.owner != null && read.owner !== planned) { cmd("forget") { put("read", id) }; againIfDirty(); return }
        if (read.purpose == Purpose.AFTER) { afterRead(id, r.s("pkg"), r.s("front"), nodes, cfg); return }
        if (read.purpose == Purpose.FOLLOW) { followRead(id, app, nodes, cfg); return }
        if (read.purpose == Purpose.LATE) { lateRead(id, app, nodes, cfg); return }
        if (app == null || root == null) {
            cmd("forget") { put("read", id) }
            if (read.purpose == Purpose.WATCHDOG) watchdogVerdict(PostAcceptOutcome.Inconclusive)
            if (read.purpose == Purpose.DELAY) planned?.let { notDispatched(it, "not_dispatched:changed") }
            if (read.purpose == Purpose.RETRY) planned?.let { retryMissed(it) }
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
            Purpose.WATCHDOG -> {
                // Used once: the phone lets it go at once, it never pushes a read a tap needs out (Gemini 279 #122).
                readNodes.remove(id); cmd("forget") { put("read", id) }
                watchdogVerdict(runCatching { verify() }.getOrDefault(PostAcceptOutcome.Inconclusive)); return
            }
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
        var ride = runCatching {
            RideApps.read(app, root, height, cfg, flow.learnedIds, now, minutesSettled = settled, collectAddresses = cfg.needsFullTree,
                onMiss = { reason, detail -> missReason = reason; missDetail = detail }, appVersion = version)
        }.getOrNull()
        // A window behind another app's only confirms a trip: no offer read there is decided or tapped (audit 10 UPG-05,
        // RideWindow.usable, as on the phone).
        if (!RideWindow.usable(r.s("bg") == "true", ride?.isActiveRide == true)) { ride = null; missReason = null; missDetail = null }
        minutesMissingSinceMs = if (ride != null) 0L else PartialFrame.minutesMissingSince(minutesMissingSinceMs, missReason, missDetail, now(),
            sameApp = app == minutesMissingApp)
        minutesMissingApp = app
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
        if (ride?.acceptNode != null) cmd("report") { put("kind", "offer"); put("read", id); put("ride", EngineCode.encodeRide(ride, index, cfg)); put("source", "host") }
        val outcomes = ArrayList<PendingOutcome>()
        val action = flow.onFrame(ride, cfg, fromRoot = true, isJeeny = app == RideApp.JEENY, parseMs = 0L,
            frameDetectedMs = frame.detectedAtMs, verify = { runCatching { verify() }.getOrDefault(PostAcceptOutcome.Inconclusive) },
            isBolt = app == RideApp.BOLT, onPendingOutcome = { outcomes += it })
        outcomes.forEach { outcome(it) }
        when (action) {
            // The trip screen says which ride app it is (the phone's onTripScreen; audit 10 UPG-05: the package sent none).
            is FlowAction.Idle -> cmd("report") { put("kind", "idle"); put("reason", action.reason); put("app", app.name) }
            is FlowAction.Rejected -> cmd("report") {
                put("kind", "rejected"); put("read", id); put("ride", EngineCode.encodeRide(action.ride, index, cfg, action.decision))
                put("decision", decisionJson(action.decision)); put("first", action.firstTimeForThisOffer)
            }
            is FlowAction.Tap -> {
                val node = action.ride.acceptNode?.let { index[it] } ?: -1
                val p = Planned(action.ride, action.decision, action.pending, id, node, frame.waits.arrived(ride, now() - frame.detectedAtMs))
                setPlanned(p)
                // The zone stage needs the phone's location and place cache: asked of the phone before the tap.
                if (cfg.zoneStageOn) {
                    p.zonesRide = EngineCode.encodeRide(action.ride, index, cfg, action.decision)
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
        if (confirmDirty && !confirmReading && flow.pending != null) { confirmRead(); return }
        confirmDirty = false
        if (frameDirty && !frameReading) { frameDirty = false; frameReading = true; read(Purpose.FRAME, "active", Frame(now())) }
    }

    private val timedFrames = HashMap<String, Frame>()

    /** Forgets the frame read and waits in flight; the next event reads the screen afresh. */
    private fun resetFrames() {
        frameReading = false
        frameDirty = false
        confirmReading = false
        confirmDirty = false
        timedFrames.clear()
        reads.entries.removeAll { it.value.purpose == Purpose.FRAME || it.value.purpose == Purpose.CONFIRM }
    }

    /**
     * The phone dropped every timer of the package (its gate closed: a stop, a licence refusal, a notification accept).
     * Everything that waited on one ends here (audit 10 UPG-03: trip mode kept every later event out for the life of the
     * service, and a tap waiting for its delay or zone answer stayed planned): trip mode is finished, a follow-up chain
     * ends, a tap not sent yet is closed as the phone's own tap is when its gate closes, and a sent tap keeps waiting for
     * its confirmation, its watchdog set again when events come back.
     */
    private fun JsonArrayBuilder.onReset() {
        resetFrames()
        follow = null
        ladder.clear()
        after?.let { finishTrip(it) }
        val p = planned ?: return
        p.refreshId = null
        if (!p.sent && !p.held) {
            // Retries that had not sent its first tap yet stop with the gate; a ladder not answered yet is refused by it.
            if (p.ladderDone) giveUp(p) else notDispatched(p, "not_dispatched:gate")
            return
        }
        p.zoneHoldId = null; p.delayId = null; p.lookId = null; p.retryId = null; p.lateId = null
        p.watchdogId = null
        p.watchdogLost = true
    }

    private fun JsonArrayBuilder.timer(kind: String, ms: Long, frame: Frame? = null): String {
        val id = nextId(kind)
        frame?.let { timedFrames[id] = it }
        if (kind == "hold" || kind == "reread") frameReading = true
        cmd("timer") { put("id", id); put("ms", ms) }
        return id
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
                p.delayId = null
                if (PostClickRetry.afterDelay(p.pending, flow.pending, null, p.node >= 0) == PostClickRetry.AfterDelay.TAP_AS_READ) sendTapNow(p)
                else read(Purpose.DELAY, "active", owner = p)
            }
            id.startsWith("zh") -> planned?.takeIf { it.zoneHoldId == id }?.let { p -> if (flow.pending === p.pending) askZones(p) }
            id.startsWith("wd") -> planned?.takeIf { it.watchdogId == id && flow.pending === it.pending }?.let { p ->
                // A tap none of whose taps was sent is only given up, never judged (EngineHost.watchdog).
                if (p.session.unsentNotHeld(p.pending)) giveUp(p) else read(Purpose.WATCHDOG, "ride", owner = p)
            }
            id.startsWith("look") -> if (flow.pending != null && planned?.lookId == id && !frameReading) { frameReading = true; read(Purpose.FRAME, "active", Frame(now())) }
            id.startsWith("retry") -> planned?.takeIf { it.retryId == id }?.let { p ->
                if (flow.pending !== p.pending) giveUp(p, retriesOnly = true) else read(Purpose.RETRY, "active", owner = p)
            }
            id.startsWith("late") -> planned?.takeIf { it.lateId == id }?.let { read(Purpose.LATE, "active") }
            id.startsWith("after") -> after?.takeIf { it.timerId == id }?.let { read(Purpose.AFTER, "active") }
            id.startsWith("fu") -> follow?.takeIf { it.timerId == id }?.let { read(Purpose.FOLLOW, "active") }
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
        setPlanned(null)
        flow.onNotDispatched(p.pending, config().policy.timing.sameRideCooldownMs)
        cmd("report") {
            // With the offer: the phone records a rejection only with its ride, and a zone's was lost (audit A2-07).
            put("kind", "rejected"); put("read", p.read); put("ride", rideWithoutNode(p.ride))
            put("decision", decisionJson(Decision(false, p.decision.matchedPrice, p.decision.matchedTime, p.decision.matchedDestination, reject, z.s("diag"))))
            put("first", true)
        }
    }

    private fun JsonArrayBuilder.armWatchdog(p: Planned, cfg: EngineConfig, ms: Long = cfg.policy.timing.watchdogMs + p.pending.delayMs) {
        val wd = nextId("wd")
        p.watchdogId = wd
        p.watchdogLost = false
        // A watchdog set again after the phone dropped it waits only what was left of the first one.
        val left = if (p.sentAtMs > 0L) (ms - (now() - p.sentAtMs)).coerceAtLeast(0L) else ms
        cmd("timer") { put("id", wd); put("ms", left) }
    }

    private fun JsonArrayBuilder.sendTap(p: Planned, cfg: EngineConfig) {
        armWatchdog(p, cfg)
        // A card that may not change after a tap that did not take sends no event: it is read when a retake is due.
        val retake = cfg.policy.timing.retakeAfterMs
        if (retake > 0L) {
            val look = nextId("look")
            p.lookId = look
            cmd("timer") { put("id", look); put("ms", retake + p.pending.delayMs + 10L) }
        }
        if (p.pending.delayMs > 0L) {
            val delay = nextId("delay")
            p.delayId = delay
            cmd("timer") { put("id", delay); put("ms", p.pending.delayMs) }
        } else sendTapNow(p)
    }

    private fun JsonArrayBuilder.sendTapNow(p: Planned) {
        firstTapAtMs = now()
        p.sentAtMs = now()
        ladder.clear()
        p.refreshTried = false
        p.gone = false
        if (p.node < 0) {
            // Turbo's saved point: no node to click, a touch there; written into the screen first on a rooted phone.
            if (rooted) ladder += "root"
            ladder += "gesture"
            if (!nextStep(p)) notDispatched(p, "not_dispatched:no_method")
            return
        }
        // On a rooted phone the reference writes the touch first and climbs the ladder only when that fails
        // (EngineHost.rootThenLadder; audit 10 UPG-05: the package never sent one).
        if (rooted) ladder += "root"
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
        if (p.node < 0) {
            while (ladder.isNotEmpty()) {
                val method = ladder.removeAt(0)
                if (method == "root" || method == "gesture") {
                    cmd("tap") { put("id", tapId(p)); offer(p); put("method", method); put("x", p.pending.tapX); put("y", p.pending.tapY) }
                    return true
                }
            }
            return false
        }
        val nodes = readNodes[p.read].orEmpty()
        val node = nodes.getOrNull(p.node) ?: return false
        while (ladder.isNotEmpty()) {
            when (ladder.removeAt(0)) {
                "root" -> { cmd("tap") { put("id", tapId(p)); offer(p); put("read", p.read); put("node", p.node); put("method", "root") }; return true }
                "semantic" -> if (!p.gone) { cmd("tap") { put("id", tapId(p)); offer(p); put("read", p.read); put("node", p.node); put("method", "semantic") }; return true }
                "parent" -> if (!p.gone) {
                    val parent = runCatching { node.parent() }.getOrNull()
                    val at = parent?.let { indexIn(nodes, it) } ?: -1
                    if (at >= 0 && ScreenProfiles.parentAllowed(parent, config().policy.tap.maxTargetShare, lastHeight)) {
                        cmd("tap") { put("id", tapId(p)); offer(p); put("read", p.read); put("node", at); put("method", "semantic") }
                        return true
                    }
                }
                "gesture" -> {
                    // The button is gone: no touch where it was; the window is read again at once (TapLadder.STALE).
                    if (p.gone) { ladder.clear(); notDispatched(p, TapLadder.STALE); return true }
                    cmd("tap") { put("id", tapId(p)); offer(p); put("read", p.read); put("node", p.node); put("method", "gesture") }
                    return true
                }
            }
        }
        // A button gone with no gesture left in the order: the caller reads again at once (TapLadder, audit A1-12).
        if (p.gone) { notDispatched(p, TapLadder.STALE); return true }
        return false
    }

    private fun JsonArrayBuilder.onRefreshed(r: JsonObject) {
        val p = planned ?: return
        if (r.s("id") == null || r.s("id") != p.refreshId) return
        p.refreshId = null
        if (r.s("ok") == "true") {
            cmd("tap") { put("id", tapId(p)); offer(p); put("read", p.read); put("node", p.node); put("method", "semantic") }
            return
        }
        p.gone = true
        if (!nextStep(p)) notDispatched(p, "not_dispatched:no_method")
    }

    private fun JsonArrayBuilder.onTapped(t: JsonObject) {
        val p = planned ?: return
        // The directions button's and trip mode's taps («d», «m») answer here too: they are not the offer's (audit A2-07).
        val tapId = t.s("id")
        if (tapId != null && !tapId.startsWith("t")) return
        // A tap of the offer this one replaced answers late: not this tap's (audit C-1).
        if (tapId != null && tapId !in p.tapIds) return
        val method = t.s("method").orEmpty()
        val cfg = config()
        if (method == SEMANTIC_LATE) p.held = true
        val notSent = method.startsWith(PostClickRetry.NOT_DISPATCHED)
        if (!p.ladderDone && notSent && tapId != null) {
            // A refused click: the node is read again and clicked once more before the ladder goes on (TapLadder).
            if (method.startsWith("not_dispatched:semantic") && !p.refreshTried && p.node >= 0 && !p.turbo) {
                p.refreshTried = true
                val rf = nextId("rf")
                p.refreshId = rf
                cmd("refresh") { put("id", rf); put("read", p.read); put("node", p.node) }
                return
            }
            // A step of the ladder that sent nothing: the next one (root, semantic, parent, gesture), before any report.
            // A button gone with nothing left to try is read again at once (TapLadder.STALE), not given up.
            if ((ladder.isNotEmpty() || p.gone) && nextStep(p)) return
        }
        // The taps again (PostClickRetry) answer here once the first ladder is over.
        if (p.ladderDone) { retried(p, method); return }
        p.ladderDone = true
        val shown = if (p.turbo && method == "gesture") "turbo" else method
        cmd("report") {
            put("kind", "tap"); put("read", p.read); put("ride", rideWithoutNode(p.ride)); put("decision", decisionJson(p.decision))
            put("pending", pendingJson(p.pending)); put("method", shown); put("latency", now() - p.pending.detectedAtMs)
            put("ladder", p.waits.detail(0L, p.pending.delayMs))
        }
        if (p.turbo) {
            // A touch the system refused: the offer is then read and tapped at its button (OfferFlow.onNotDispatched).
            if (notSent) { setPlanned(null); flow.onNotDispatched(p.pending, cfg.policy.timing.sameRideCooldownMs) }
            else { p.sent = true; lateCapture(p, cfg) }
            return
        }
        if (!notSent) {
            p.sent = true
            lateCapture(p, cfg)
            startFollow(p.ride.profileId, cfg)
            retryNext(p, cfg)
            return
        }
        when (PostClickRetry.afterTap(method, p.pending, p.node >= 0, p.held, cfg.policy.switches.postClickRetry)) {
            // The card was rebuilt or moved under the tap: read the window now and tap the same offer there.
            PostClickRetry.AfterTap.RETRY_NOW -> {
                p.session.notSentYet(p.pending, p.held)
                firstTapAtMs = now() - cfg.policy.timing.clickRetryGapMs
                retryNext(p, cfg)
            }
            PostClickRetry.AfterTap.WAIT -> Unit
            else -> {
                setPlanned(null)
                flow.onNotDispatched(p.pending, cfg.policy.timing.sameRideCooldownMs)
            }
        }
    }

    /** The next tap again of [p] while the same offer is shown, at the phone's gaps from the first tap (PostClickRetry.delays). */
    private fun JsonArrayBuilder.retryNext(p: Planned, cfg: EngineConfig) {
        val delays = PostClickRetry.delays(p.pending.provider, cfg.policy.timing)
        if (p.retryAttempt >= delays.size || !cfg.policy.switches.postClickRetry) { giveUp(p, retriesOnly = true); return }
        val retry = nextId("retry")
        p.retryId = retry
        cmd("timer") { put("id", retry); put("ms", (firstTapAtMs + delays[p.retryAttempt] - now()).coerceAtLeast(0L)) }
    }

    /** A tap again answered: its first sent one makes the offer's tap a sent one, then the next is set (EngineHost.retryClick). */
    private fun JsonArrayBuilder.retried(p: Planned, method: String) {
        val cfg = config()
        val sentNow = !method.startsWith(PostClickRetry.NOT_DISPATCHED)
        val first = sentNow && p.session.firstSent(p.pending).first
        if (first) {
            p.sent = true
            lateCapture(p, cfg)
            startFollow(p.ride.profileId, cfg)
        }
        cmd("report") { put("kind", "retry"); put("pending", pendingJson(p.pending)); put("method", method); put("first", first) }
        p.retryAttempt++
        retryNext(p, cfg)
    }

    /** A tap again found no button (the card still being drawn): a tap not sent yet tries the next read, others stop. */
    private fun JsonArrayBuilder.retryMissed(p: Planned) {
        if (p.session.isUnsent(p.pending) && flow.pending === p.pending) { p.retryAttempt++; retryNext(p, config()) } else giveUp(p, retriesOnly = true)
    }

    /** No tap of [p] was sent and none will be: it waits for no confirmation (EngineHost.giveUp). */
    private fun JsonArrayBuilder.giveUp(p: Planned, retriesOnly: Boolean = false) {
        if (planned !== p) return
        // The phone's rule (EngineHost.giveUp): not where the retries end for a sent tap, never for a held click.
        if (!p.session.giveUp(p.pending, retriesOnly)) return
        setPlanned(null)
        flow.onNotDispatched(p.pending, config().policy.timing.sameRideCooldownMs)
    }

    /** The read after the smart delay: the same offer is tapped at its button as read now; anything else is left. */
    private fun JsonArrayBuilder.delayOn(id: String, nodes: List<UiNode>, app: RideApp, height: Int, cfg: EngineConfig, version: String?) {
        val p = planned ?: run { cmd("forget") { put("read", id) }; return }
        val ride = runCatching { RideApps.read(app, nodes.first(), height, cfg, flow.learnedIds, now, minutesSettled = true, appVersion = version) }.getOrNull()
        val node = ride?.acceptNode?.let { indexIn(nodes, it) } ?: -1
        if (node >= 0 && PostClickRetry.afterDelay(p.pending, flow.pending, ride, true) == PostClickRetry.AfterDelay.TAP_READ_AGAIN) {
            val again = Planned(p.ride, p.decision, p.pending, id, node, p.waits).idsFrom(p)
            setPlanned(again)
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
        onTapped(buildJsonObject { put("method", method) })
    }

    private fun JsonArrayBuilder.retryOn(id: String, nodes: List<UiNode>, app: RideApp, height: Int, cfg: EngineConfig, version: String?) {
        val p = planned ?: return
        val ride = runCatching { RideApps.read(app, nodes.first(), height, cfg, flow.learnedIds, now, minutesSettled = true, appVersion = version) }.getOrNull()
        val node = ride?.acceptNode
        if (node == null || !PostClickRetry.sameOffer(p.pending, flow.pending, ride)) {
            cmd("forget") { put("read", id) }
            if (node == null) retryMissed(p) else giveUp(p, retriesOnly = true)
            return
        }
        // The same order as the phone's own retries: the attempt counted from zero (audit A2-07).
        val method = if (PostClickRetry.usesGesture(p.retryAttempt)) "gesture" else "ladder"
        cmd("tap") {
            put("id", tapId(p)); offer(p); put("read", id); put("node", indexIn(nodes, node))
            put("method", method)
        }
    }

    /**
     * The late capture (EngineHost.lateCapture): a Jeeny offer tapped before its destination was drawn is read again a
     * moment after the tap, and its fare and destination fill the report (the exclude-zone alert after the accept needs
     * the destination; audit 10 UPG-05: the package filled nothing).
     */
    private fun JsonArrayBuilder.lateCapture(p: Planned, cfg: EngineConfig) {
        if (p.pending.provider != "jeeny" || (!p.turbo && p.ride.destination != null) || p.lateId != null) return
        val id = nextId("late")
        p.lateId = id
        cmd("timer") { put("id", id); put("ms", cfg.policy.timing.lateCaptureDelayMs) }
    }

    private fun JsonArrayBuilder.lateRead(id: String, app: RideApp?, nodes: List<UiNode>, cfg: EngineConfig) {
        cmd("forget") { put("read", id) }
        val p = planned ?: return
        p.lateId = null
        val root = nodes.firstOrNull()
        if (app != RideApp.JEENY || root == null) return
        val deadline = now() + cfg.policy.timing.lateCaptureBudgetMs
        val late = runCatching {
            RideApps.read(RideApp.JEENY, root, root.bounds().bottom.coerceAtLeast(1), cfg, flow.learnedIds, now, hardDeadline = deadline,
                collectAddresses = true, minutesSettled = true)
        }.getOrNull() ?: return
        if (p.pending.latePrice == null) p.pending.latePrice = late.price
        if (p.pending.lateDestination == null) p.pending.lateDestination = late.destination
    }

    /** Turbo's instant tap (EngineHost.turboTap): the saved point, its confirmation waited for, no retries. */
    private fun JsonArrayBuilder.turboTap(pending: PendingRide, cfg: EngineConfig) {
        val ride = ParsedRide(clickX = pending.tapX, clickY = pending.tapY, provider = pending.provider)
        val p = Planned(ride, Decision(true, true, true, true, null), pending, "", -1, turbo = true)
        setPlanned(p)
        armWatchdog(p, cfg, cfg.policy.timing.watchdogMs)
        sendTapNow(p)
    }

    private fun JsonArrayBuilder.watchdogVerdict(verdict: PostAcceptOutcome) {
        val p = flow.pending ?: return
        flow.onWatchdog(p) { verdict }?.let { outcome(it) }
    }

    private fun JsonArrayBuilder.outcome(o: PendingOutcome) {
        if (planned?.pending === o.pending) setPlanned(null)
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

    private fun rideWithoutNode(r: ParsedRide): JsonObject = EngineCode.encodeRide(r, emptyMap(), config())

    private fun JsonArrayBuilder.startAfter(accepted: RideApp) {
        val cfg = config()
        val tripOn = cfg.tripModeEnabled && cfg.policy.switches.tripMode
        val other = if (tripOn) TripMode.otherApp(accepted) else null
        when {
            cfg.autoOpenMaps -> { val a = After(accepted, Stage.DIRECTIONS, other); after = a; afterTimer(a, DirectionsButton.DELAYS_MS[0]) }
            other != null -> startTrip(After(accepted, Stage.WAIT_MAP, other))
            else -> after = null
        }
    }

    private fun JsonArrayBuilder.afterTimer(a: After, ms: Long) {
        val id = nextId("after")
        a.timerId = id
        cmd("timer") { put("id", id); put("ms", ms) }
    }

    private fun JsonArrayBuilder.launch(a: After, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) {
        val id = nextId("l")
        a.launchId = id
        cmd("launch") { put("id", id); body() }
    }

    private fun JsonArrayBuilder.startTrip(a: After) {
        val other = a.other ?: run { after = null; return }
        after = a
        a.stage = Stage.WAIT_MAP
        a.startedAt = now()
        cmd("watch") { put("pkgs", buildJsonArray { packagesOf(other).forEach { add(it) } }) }
        afterTimer(a, TripMode.MAP_POLL_MS)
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
                    button != null -> { cmd("tap") { put("id", nextId("d")); put("read", id); put("node", indexIn(nodes, button)); put("method", "semantic") }; next(a) }
                    a.attempt + 1 >= DirectionsButton.DELAYS_MS.size -> {
                        if (mine) cmd("report") { put("kind", "directions_missing"); put("read", id); put("app", app.name) }
                        next(a)
                    }
                    else -> { a.attempt++; afterTimer(a, DirectionsButton.DELAYS_MS[a.attempt]) }
                }
            }
            Stage.WAIT_MAP -> {
                val other = a.other ?: return
                // The phone says only the kind of a window that is not a ride app's: "map" for a known navigation app.
                val mapInFront = front == "map"
                val elapsed = t - a.startedAt
                if ((mapInFront && elapsed >= TripMode.MAP_MIN_MS) || elapsed >= TripMode.MAP_MAX_MS) {
                    if (mapInFront) a.mapSeen = true
                    launch(a) { put("pkgs", buildJsonArray { packagesOf(other).forEach { add(it) } }) }
                    a.stage = Stage.SCAN
                    a.startedAt = t
                    afterTimer(a, TripMode.SCAN_MS)
                } else afterTimer(a, TripMode.MAP_POLL_MS)
            }
            Stage.SCAN -> {
                val other = a.other ?: return
                val here = pkg != null && packagesOf(other).any { it.equals(pkg, ignoreCase = true) }
                if (t - a.startedAt > TripMode.TIMEOUT_MS) {
                    a.stuckRead = if (here) id else null
                    a.stage = Stage.BACK; a.backs = 0; afterTimer(a, 0L); return
                }
                if (here && root != null) {
                    when (val step = runCatching { if (other == RideApp.PETRA) TripMode.petraStep(root, cfg.policy) else TripMode.jeenyStep(root, a.menuOpened, cfg.policy) }.getOrDefault(TripStep.Wait)) {
                        is TripStep.Done -> { a.offline = true; a.stage = Stage.BACK; a.backs = 0; afterTimer(a, 0L); return }
                        is TripStep.Tap -> if (t - a.lastActionAt >= TripMode.ACT_GAP_MS) {
                            a.lastActionAt = t
                            // Only the menu's tap opens the menu (TripStep.Tap.menu; audit 09 P1-6).
                            if (step.menu) a.menuOpened = true
                            cmd("tap") { put("id", nextId("m")); put("read", id); put("node", indexIn(nodes, step.node)); put("method", "semantic") }
                        }
                        is TripStep.Wait -> Unit
                    }
                }
                afterTimer(a, TripMode.SCAN_MS)
            }
            Stage.BACK -> {
                val other = a.other ?: return
                if (pkg != null && packagesOf(other).any { it.equals(pkg, ignoreCase = true) } && a.backs < TripMode.MAX_BACKS) {
                    a.backs++
                    cmd("global") { put("action", "back") }
                    afterTimer(a, TripMode.RETURN_CHECK_MS)
                    return
                }
                if (a.mapSeen && front != "map") launch(a) { put("map", true); put("front", "reorder") }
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
        val at = node?.let { indexIn(nodes, it) } ?: -1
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

    /** Where [node] is in [nodes]: its own read index, with no search through the screen (audit 10 UPG-06). */
    private fun indexIn(nodes: List<UiNode>, node: UiNode?): Int =
        (node as? EngineCode.WireNode)?.wireIndex?.takeIf { it in nodes.indices && nodes[it] === node } ?: if (node == null) -1 else nodes.indexOf(node)

    companion object {
        /** The longest single wait the policy may command (a reread, EnginePolicy.REREAD_BOUNDS) twice, and a second for the read. */
        private val FRAME_LEASE_MS = 2 * EnginePolicy.REREAD_BOUNDS.last + 1_000L
        /** As the phone polls a follow-up step (EngineHost.FOLLOW_UP_POLL_MS). */
        private const val FOLLOW_UP_POLL_MS = 120L
        /** The phone's answer for a click the ride app held past the cap (EngineHost, TapLadder.Answer.LATE). */
        const val SEMANTIC_LATE = "not_dispatched:semantic_late"

        fun decisionJson(d: Decision): JsonObject = buildJsonObject {
            put("accept", d.accept); put("price", d.matchedPrice); put("time", d.matchedTime); put("dest", d.matchedDestination)
            d.reason?.let { put("reason", it) }; d.diagnostic?.let { put("diag", it) }; put("zones", d.zoneStage)
        }

        fun pendingJson(p: PendingRide): JsonObject = buildJsonObject {
            p.price?.let { put("price", it) }; p.minutes?.let { put("minutes", it) }; p.destination?.let { put("destination", it) }
            put("identity", p.identity); put("detectedAtMs", p.detectedAtMs); put("clickedAtMs", p.clickedAtMs); put("delayMs", p.delayMs)
            put("tapX", p.tapX); put("tapY", p.tapY); put("provider", p.provider)
            p.latePrice?.let { put("latePrice", it) }; p.lateDestination?.let { put("lateDestination", it) }
        }

        private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.content
        private fun JsonObject.l(k: String) = s(k)?.toDoubleOrNull()?.toLong()
    }

}
