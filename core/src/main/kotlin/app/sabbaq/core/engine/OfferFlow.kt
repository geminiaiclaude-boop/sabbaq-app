package app.sabbaq.core.engine

import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.random.Random

/** A tap the engine decided on and is now waiting to see confirmed (the reference engine `PendingRideCapture`). */
class PendingRide(
    val price: Double?,
    val minutes: Int?,
    val destination: String?,
    val identity: Int,
    val detectedAtMs: Long,
    val clickedAtMs: Long,
    val delayMs: Long,
    /** Where the tap landed; the saved turbo point when tapped blind. */
    val tapX: Int = 0,
    val tapY: Int = 0,
    /** Ride app of the tapped offer ("jeeny", "bolt", "petra"). */
    val provider: String = "jeeny",
    /** The distance to the rider the card printed (32-04), said after the accept (audit 33-12). */
    val pickupKm: Double? = null,
) {
    /** Filled by the late capture after the tap when the frame lacked them (the reference engine `late*`). */
    @app.sabbaq.core.Shared var latePrice: Double? = null
    @app.sabbaq.core.Shared var lateDestination: String? = null
    val reportPrice: Double? get() = price ?: latePrice
    val reportDestination: String? get() = destination ?: lateDestination
}

/** What the service must do after one frame. */
sealed class FlowAction {
    /** Nothing to act on; [reason] is for telemetry. */
    data class Idle(val reason: String) : FlowAction()
    data class Rejected(val ride: ParsedRide, val decision: Decision, val firstTimeForThisOffer: Boolean) : FlowAction()
    data class Tap(val ride: ParsedRide, val decision: Decision, val pending: PendingRide) : FlowAction()
}

/** Outcome of a pending tap, reported when known. */
sealed class PendingOutcome {
    abstract val pending: PendingRide
    /** [late]: the trip screen came after a «disappeared» verdict, with no other tap between ([OfferFlow.LATE_CONFIRM_MS]). */
    data class Confirmed(override val pending: PendingRide, val late: Boolean = false) : PendingOutcome()
    data class NewOfferAppeared(override val pending: PendingRide) : PendingOutcome()
    data class ConfirmationTimeout(override val pending: PendingRide, val elapsedMs: Long) : PendingOutcome()
    data class Disappeared(override val pending: PendingRide) : PendingOutcome()
}

/**
 * The per-frame state machine of the reference engine's `processOfferFrame` (reference engine notes):
 * duplicate and cool-down rules, the pending-tap verification and the learned view ids. Pure:
 * the service reads the screen, calls [onFrame], then taps or reports what it returns.
 */
class OfferFlow(
    private val nowMs: () -> Long,
    private val random: Random = Random.Default,
    /** The reference engine's geographic stage; null when the host has no position or place cache. */
    private val zones: app.sabbaq.core.engine.zones.ZoneEngine? = null,
) {
    // Both are also read by the reader threads while the main thread writes them.
    @app.sabbaq.core.Shared var pending: PendingRide? = null
        private set
    @app.sabbaq.core.Shared var learnedIds: LearnedOfferIds? = null
        private set
    var lastRootReadWasActiveRide = false
        private set
    /** Content-event throttle, adapted to the device: 1.5 × mean of the last 5 reads, 25..60 ms. */
    var eventThrottleMs: Long = 25L
        private set

    /** The offer screen being looked at and since when (audit 09 P2-1: one value). */
    private var ride = SeenRide.NONE
    /** The offer last decided and whether it was tapped: one value (audit 09 P2-1), never one half without the other. */
    private var handled = Handled.NONE
    private var lastClickTime = 0L
    /** The offer last tapped and its retakes (audit 09 P2-1: the retakes belong to that offer only). */
    private var tapped = Tapped.NONE
    /** The tapped offer held back after its tap, and until when (audit 09 P2-1: one value, not two loose fields). */
    private var suppression = Suppression.NONE
    private var fastPathMisses = 0
    private val parseTimes = LongArray(5)
    private var parseIndex = 0
    private var parseCount = 0

    /**
     * One frame. [fromRoot] is true for a whole-window read; [verify] reads the post-tap outcome
     * from the same window and is only called while a tap is pending; [onPendingOutcome] receives
     * the pending tap's resolution.
     */
    /**
     * The remote package's word on an offer held back as already handled (EngineHooks.REPEAT): true takes it as new.
     * Null (no package, or one that does not answer) keeps every hold-back.
     */
    @app.sabbaq.core.Shared var repeatHook: ((reason: String, ride: ParsedRide, sinceLastTapMs: Long) -> Boolean)? = null

    fun onFrame(
        parsed: ParsedRide?,
        config: EngineConfig,
        fromRoot: Boolean,
        isJeeny: Boolean,
        parseMs: Long,
        frameDetectedMs: Long,
        verify: () -> PostAcceptOutcome,
        isBolt: Boolean = false,
        // Before the outcome callback, which callers pass as a trailing lambda.
        decided: PreDecision? = null,
        /** The screen profile's after-tap signals alone, for a frame already read (PostAcceptVerifier profilesOnly); null = [verify]. */
        verifyProfiles: (() -> PostAcceptOutcome)? = null,
        onPendingOutcome: (PendingOutcome) -> Unit,
    ): FlowAction {
        if (isJeeny) learnOfferIds(parsed)
        recordParseTime(parseMs)
        if (fromRoot) lastRootReadWasActiveRide = parsed?.isActiveRide == true

        // Another offer on screen after the verdict: a trip that follows may be that one, taken by hand. Only an offer read
        // whole is another offer: the tapped card leaving the screen is read in part (no fare or no minutes, so another
        // identity), and it erased the verdict before the trip came; 29 taps in 14 days were judged «disappeared» with the
        // trip shown a median 2.5 s later, no other offer and no tap between (fleet telemetry, 2026-12-04).
        if (parsed?.acceptNode != null && parsed.price != null && (parsed.minutes != null || parsed.minutesSource == "unknown") &&
            vanished?.let { parsed.identity != it.pending.identity } == true) vanished = null
        if (pending == null && parsed?.isActiveRide == true) {
            // The trip screen of the same ride app soon after a «disappeared» verdict, no tap since: the tap took
            // (2 of 7 field cases, 2026-11-11..13: the trip showed within ~25 s). Confirmed once, late.
            val gone = vanished
            if (gone != null) {
                vanished = null
                if (nowMs() - gone.atMs in 0..LATE_CONFIRM_MS && parsed.provider == gone.pending.provider) {
                    onPendingOutcome(PendingOutcome.Confirmed(gone.pending, late = true))
                }
            }
            ride = SeenRide.NONE
            handled = handled.copy(accepted = true)
            return FlowAction.Idle("active_ride")
        }

        val now = nowMs()
        val t = config.policy.timing
        pending?.let { p ->
            val elapsed = now - p.clickedAtMs
            // The same offer's card still in front a while after the tap: the tap did not take (the card was still
            // moving in, or its button not ready yet; field samples 2026-11-19). It is tapped again now, while it can
            // still be taken, a bounded number of times; a taken offer leaves the screen first (retake_after_ms, retakes).
            if (t.retakeAfterMs > 0 && tapped.retakes < t.retakes && elapsed >= t.retakeAfterMs &&
                parsed?.acceptNode != null && !parsed.isActiveRide && tapped.identity != 0 && parsed.identity == tapped.identity) {
                pending = null
                tapped = tapped.copy(retakes = tapped.retakes + 1)
                allowRetake()
                onPendingOutcome(PendingOutcome.ConfirmationTimeout(p, elapsed))
                return@let
            }
            val stillSameOffer = parsed?.acceptNode != null &&
                (parsed.screenHash == ride.hash || (config.turboModeEnabled && elapsed < t.turboSameOfferMs)) &&
                elapsed <= t.postAcceptTimeoutMs
            if (!stillSameOffer) {
                val outcome = when {
                    // Bolt and Petra: the root's verdict (their own reader and the live screen profile's confirm and
                    // still-offer signals, PostAcceptVerifier) as Jeeny's, and the frame's own reading besides; their
                    // offer still shown is StillOffer, so a turbo tap adopts its card and a new offer closes the old
                    // tap at once (audit H-1, 2026-11-24: only a trip screen was ever an answer for them).
                    !isJeeny -> {
                        // The frame's own reading of this root is the reader verify() would run again; the walk is
                        // repeated only for a screen profile's after-tap signals (audit 09 P0-1).
                        val v = when {
                            !fromRoot -> PostAcceptOutcome.Inconclusive
                            parsed == null -> verify()
                            config.policy.profiles.isNotEmpty() -> (verifyProfiles ?: verify)()
                            else -> PostAcceptOutcome.Inconclusive
                        }
                        when {
                            v is PostAcceptOutcome.Confirmed || parsed?.isActiveRide == true ->
                                PostAcceptOutcome.Confirmed(parsed?.destination?.takeIf { parsed.isActiveRide })
                            v == PostAcceptOutcome.StillOffer || parsed?.acceptNode != null -> PostAcceptOutcome.StillOffer
                            else -> PostAcceptOutcome.Inconclusive
                        }
                    }
                    fromRoot -> verify()
                    else -> PostAcceptOutcome.Inconclusive
                }
                when (outcome) {
                    is PostAcceptOutcome.Confirmed -> {
                        pending = null
                        suppression = suppression.lifted()
                        onPendingOutcome(PendingOutcome.Confirmed(p))
                        return FlowAction.Idle("confirmed")
                    }
                    PostAcceptOutcome.StillOffer -> {
                        val identity = parsed?.identity
                        // Turbo's blind tap read no offer: the first card read after it is the one it tapped. It is held
                        // back as any tapped offer is, so the same card is not tapped a second time (audit A1-05).
                        if (identity != null && tapped.identity == 0) {
                            tapped = tapped.copy(identity = identity)
                            // Its screen is the tapped offer's from now on: the next frames of it need no verify walk
                            // (audit 09 P0-1: every frame after an adoption walked the whole tree again for 6 s).
                            ride = ride.copy(hash = parsed?.screenHash ?: ride.hash)
                            suppression = Suppression(identity, maxOf(suppression.untilMs, p.clickedAtMs + t.postClickSuppressMs))
                            return FlowAction.Idle("turbo_adopted")
                        } else if (identity != null && identity != tapped.identity) {
                            pending = null
                            suppression = suppression.lifted()
                            onPendingOutcome(PendingOutcome.NewOfferAppeared(p))
                        }
                    }
                    PostAcceptOutcome.Inconclusive -> if (elapsed > t.postAcceptTimeoutMs) {
                        if (parsed?.acceptNode != null && parsed.screenHash == ride.hash) {
                            pending = null
                            allowRetake()
                            onPendingOutcome(PendingOutcome.ConfirmationTimeout(p, elapsed))
                        } else {
                            pending = null
                            markDisappeared(p, now)
                            onPendingOutcome(PendingOutcome.Disappeared(p))
                            return FlowAction.Idle("offer_disappeared_after_click")
                        }
                    }
                }
            }
        }

        // A trip screen is never an offer: with turbo's saved point it was decided, and logged as a rejected one.
        if (parsed == null || parsed.isActiveRide || (parsed.acceptNode == null && !config.hasBlindCoords)) {
            if (now - lastClickTime > 1000L) ride = SeenRide.NONE
            return FlowAction.Idle("no_offer")
        }

        val hash = parsed.screenHash
        if (now < lastClickTime) lastClickTime = now
        val sinceLastClick = now - lastClickTime
        if (hash != ride.hash) ride = SeenRide(hash, frameDetectedMs)
        else if (sinceLastClick > t.sameRideCooldownMs) ride = ride.copy(detectedAtMs = frameDetectedMs)
        // Each hold-back is the remote package's to lift (EngineHooks.REPEAT): an offer taken for a repeat is a new one.
        val held = when {
            isPostClickSuppressed(parsed.identity, now) -> "post_click_suppressed"
            hash == handled.hash && handled.accepted && sinceLastClick < t.sameRideCooldownMs -> "same_ride_cooldown"
            sinceLastClick < t.globalClickCooldownMs -> "global_click_cooldown"
            else -> null
        }
        if (held != null && repeatHook?.invoke(held, parsed, sinceLastClick) != true) return FlowAction.Idle(held)

        // The zone wait already decided this very read with these conditions (audit 09 P1-1): not decided twice.
        val decision = decided?.decisionFor(parsed, config, isBolt) ?: DecisionEngine.decide(parsed, config, isBolt, zones)
        if (!decision.accept) {
            val first = hash != handled.hash
            if (first) handled = Handled(hash, accepted = false)
            return FlowAction.Rejected(parsed, decision, first)
        }

        lastClickTime = now
        handled = Handled(hash, accepted = true)
        // Another offer starts its retakes from none; the same offer keeps the count.
        if (parsed.identity != tapped.identity) tapped = Tapped(parsed.identity, retakes = 0)
        val delay = smartDelay(config)
        // The saved turbo point stands in only for a button that was not read; a read button is tapped where it is.
        // The point is the one calibrated on this offer's app, else the shared one (audit 31-03); none = the read point.
        val saved = if (config.hasBlindCoords && parsed.acceptNode == null) config.turboPoint(parsed.provider) else null
        val created = PendingRide(
            price = parsed.price, minutes = parsed.minutes, destination = parsed.destination,
            identity = parsed.identity, detectedAtMs = ride.detectedAtMs, clickedAtMs = now + delay, delayMs = delay,
            tapX = saved?.first ?: parsed.clickX, tapY = saved?.second ?: parsed.clickY,
            provider = parsed.provider, pickupKm = parsed.pickupKm,
        )
        // The tap still waiting gives way to this one: another offer on screen is what the StillOffer branch calls it too;
        // the same offer (or a blind tap that read none) is the earlier tap's card gone.
        pending?.let { old ->
            onPendingOutcome(if (old.identity != 0 && old.identity != parsed.identity) PendingOutcome.NewOfferAppeared(old) else PendingOutcome.Disappeared(old))
        }
        // Another tap: a trip screen from now on may be this offer's, never the earlier one's.
        vanished = null
        pending = created
        suppression = Suppression(tapped.identity, now + t.postClickSuppressMs)
        return FlowAction.Tap(parsed, decision, created)
    }

    /**
     * Turbo's instant tap (`handleJeenyEvent` turbo branch): an offer word was seen, nothing is
     * pending and 100 ms passed since the last tap. Returns the pending tap to dispatch, or null.
     */
    fun onTurboSignal(config: EngineConfig, frameDetectedMs: Long, provider: String = "jeeny"): PendingRide? {
        if (!config.instantTurbo || pending != null) return null
        // A point calibrated on another app only: nothing to tap for this one.
        val point = config.turboPoint(provider) ?: return null
        val now = nowMs()
        if (now < lastClickTime) lastClickTime = now
        val since = now - lastClickTime
        if ((now < blindHoldUntilMs || since < config.policy.timing.globalClickCooldownMs) &&
            repeatHook?.invoke("turbo_cooldown", ParsedRide(provider = provider), since) != true) return null
        lastClickTime = now
        handled = handled.copy(accepted = true)
        // A blind tap is no read offer: the identity of the tap before it says nothing about the card it touched.
        tapped = tapped.copy(identity = 0)
        val created = PendingRide(
            price = null, minutes = null, destination = null, identity = 0, detectedAtMs = frameDetectedMs,
            clickedAtMs = now, delayMs = 0L, tapX = point.first, tapY = point.second, provider = provider,
        )
        vanished = null
        pending = created
        return created
    }

    /**
     * Watchdog fired 6250 ms after the tap. Before concluding the offer vanished, one last reading
     * of the live window is taken ([verify]): on a phone without root the accept tap sends the ride
     * app straight to the trip screen through a partial event that never triggered a full-window
     * verify, so the tap succeeded yet went unconfirmed (telemetry `offer_disappeared_after_click`).
     * Seeing the trip screen here confirms it. [verify] defaults to no reading, so a caller that
     * cannot read the window still resolves the tap as before.
     */
    fun onWatchdog(target: PendingRide, verify: () -> PostAcceptOutcome = { PostAcceptOutcome.Inconclusive }): PendingOutcome? {
        if (pending !== target) return null
        pending = null
        // Only the trip screen upgrades the result; a tap that never took is never counted as accepted.
        return when (verify()) {
            is PostAcceptOutcome.Confirmed -> {
                suppression = suppression.lifted()
                PendingOutcome.Confirmed(target)
            }
            // An offer card is still in front: the tap did not take (2026-11-19, field samples: the card with its
            // «قبول العرض» on screen when the tap was declared «disappeared», and the offer lost). It is no vanished
            // offer: the next frame decides it again at once and taps it while it can still be taken.
            PostAcceptOutcome.StillOffer -> {
                allowRetake()
                PendingOutcome.ConfirmationTimeout(target, nowMs() - target.clickedAtMs)
            }
            PostAcceptOutcome.Inconclusive -> {
                markDisappeared(target, nowMs())
                PendingOutcome.Disappeared(target)
            }
        }
    }

    /** The offer a tap did not take is decided again on its next frame, with no same-ride hold. */
    private fun allowRetake() {
        suppression = Suppression.NONE
        handled = Handled.NONE
    }

    /**
     * The tap decided for [target] was not sent and will not be (the gate closed, the card became another offer during
     * the smart delay, no tap method reached the button). Nothing waits for a confirmation, so it is no offer that
     * vanished after a tap and no trip screen confirms it late. The same offer is decided again once the same-ride
     * cool-down passed, and a blind turbo tap waits [holdMs] so that a touch the system refuses is not sent on every
     * event; meanwhile the offer is read and tapped at its button.
     */
    fun onNotDispatched(target: PendingRide, holdMs: Long = SAME_RIDE_COOLDOWN_MS): Boolean {
        if (pending !== target) return false
        pending = null
        suppression = suppression.lifted()
        blindHoldUntilMs = nowMs() + holdMs
        return true
    }

    private var blindHoldUntilMs = 0L

    /** The last tap declared disappeared and when, while no other tap followed it (late confirmation). */
    private var vanished: Vanished? = null

    private fun markDisappeared(p: PendingRide, now: Long) { vanished = Vanished(p, now) }

    fun reset() {
        pending = null
        vanished = null
        ride = SeenRide.NONE
        handled = Handled.NONE
        suppression = Suppression.NONE
        lastClickTime = 0L
        blindHoldUntilMs = 0L
        tapped = Tapped.NONE
        learnedIds = null
        fastPathMisses = 0
        lastRootReadWasActiveRide = false
    }

    private fun isPostClickSuppressed(identity: Int, now: Long): Boolean =
        suppression.holds(identity, now)

    private fun learnOfferIds(parsed: ParsedRide?) {
        val a = parsed?.acceptViewId
        val p = parsed?.priceViewId
        val t = parsed?.timeViewId
        if (!a.isNullOrBlank() && !p.isNullOrBlank() && !t.isNullOrBlank()) {
            fastPathMisses = 0
            val ids = LearnedOfferIds(a, p, t)
            if (learnedIds != ids) learnedIds = ids
            return
        }
        if (learnedIds != null && parsed?.acceptNode == null) {
            fastPathMisses++
            if (fastPathMisses >= FAST_PATH_MISS_LIMIT) {
                learnedIds = null
                fastPathMisses = 0
            }
        }
    }

    private fun recordParseTime(ms: Long) {
        parseTimes[parseIndex] = ms
        parseIndex = (parseIndex + 1) % parseTimes.size
        if (parseCount < parseTimes.size) parseCount++
        // Summed in place: no list on every frame (audit 09 P1-1).
        var sum = 0L
        for (i in 0 until parseCount) sum += parseTimes[i]
        val mean = sum / max(parseCount, 1)
        eventThrottleMs = (mean * 1.5).toLong().coerceIn(25L, 60L)
    }

    /** Gaussian delay inside [min, max] (the reference engine smart delay), 0 when off. */
    private fun smartDelay(config: EngineConfig): Long {
        val min = max(0, config.smartDelayMinMs).toLong()
        val maxDelay = max(min, config.smartDelayMaxMs.toLong())
        if (!config.smartDelayEnabled || maxDelay <= 0L) return 0L
        val mean = (min + maxDelay) / 2.0
        val sigma = (maxDelay - min) / 4.0
        repeat(1000) {
            val u1 = random.nextDouble().coerceAtLeast(1e-9)
            val u2 = random.nextDouble()
            val sample = (sqrt(-2.0 * ln(u1)) * cos(2.0 * kotlin.math.PI * u2) * sigma + mean).toLong()
            if (sample in min..maxDelay) return sample
        }
        return mean.toLong()
    }

    /** The reference values; the administration's engine policy (0031) may change them within bounds. */
    companion object {
        const val SAME_RIDE_COOLDOWN_MS = 2500L
        const val POST_ACCEPT_TIMEOUT_MS = 6000L
        const val WATCHDOG_MS = POST_ACCEPT_TIMEOUT_MS + 250L
        /** How long after a «disappeared» verdict the same ride app's trip screen still confirms the tap. */
        const val LATE_CONFIRM_MS = 30_000L
        /** CONFIRMATION_CONFIRMED's reason for such a late confirmation. */
        const val LATE_TRIP_CONFIRMED = "late_trip_confirmed"
        const val FAST_PATH_MISS_LIMIT = 3
        const val SUBTREE_PARSE_BUDGET_MS = 15L
        const val PROBE_BUDGET_MS = 10L
        const val BOOKED_READ_IDLE_BUDGET_MS = 30L
        const val MAX_BOOKED_READ_ABANDONS = 1
        const val MIN_TAP_HOLD_MS = 40L
        const val LATE_CAPTURE_BUDGET_MS = 80L
    }
}

/** The offer last decided ([hash] of its screen) and whether it was tapped (audit 09 P2-1). */
internal data class Handled(val hash: Int, val accepted: Boolean) {
    companion object { val NONE = Handled(0, false) }
}

/** The tapped offer ([identity]) held back after its tap until [untilMs]; identity 0 holds nothing (audit 09 P2-1). */
internal data class Suppression(val identity: Int, val untilMs: Long) {
    fun holds(offer: Int, now: Long): Boolean = identity != 0 && offer == identity && now < untilMs
    /** The hold lifted for this offer; its end is kept, as a later tap's hold starts from the latest end. */
    fun lifted(): Suppression = copy(identity = 0)

    companion object { val NONE = Suppression(0, 0L) }
}

/** The offer screen looked at ([hash]) and when it was first seen as this offer (audit 09 P2-1). */
internal data class SeenRide(val hash: Int, val detectedAtMs: Long) {
    companion object { val NONE = SeenRide(0, 0L) }
}

/** The offer last tapped ([identity], 0 = a blind tap that read none) and how often it was tapped again (audit 09 P2-1). */
internal data class Tapped(val identity: Int, val retakes: Int) {
    companion object { val NONE = Tapped(0, 0) }
}

/** A tap declared disappeared at [atMs]: a trip screen soon after confirms it late (audit 09 P2-1). */
internal data class Vanished(val pending: PendingRide, val atMs: Long)
