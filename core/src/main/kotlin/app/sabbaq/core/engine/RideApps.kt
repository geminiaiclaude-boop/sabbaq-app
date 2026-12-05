package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import app.sabbaq.core.Platform
import app.sabbaq.core.engine.zones.PickupEstimate
import kotlinx.serialization.Serializable

/** The reference engine `targetApp`: which ride apps are watched; BOTH means all of them. */
@Serializable
enum class TargetApp { JEENY, BOLT, PETRA, BOTH }

enum class RideApp { JEENY, BOLT, PETRA }

/** The reference engine's package routing (`processAccessibilityEvent`, reference engine notes). */
object RideApps {
    const val JEENY_PACKAGE = "me.com.easytaxista"
    const val BOLT_PACKAGE = "ee.mtakso.driver"
    const val PETRA_PACKAGE = "com.petraride_captain"

    /** Package names the engine policy adds (schema 6, «apps.*_packages»): a ride app that moved is followed remotely. */
    @app.sabbaq.core.Shared private var extra: Map<RideApp, List<String>> = emptyMap()

    fun usePolicy(policy: EnginePolicy) {
        extra = mapOf(RideApp.JEENY to policy.list("apps.jeeny_packages"), RideApp.BOLT to policy.list("apps.bolt_packages"),
            RideApp.PETRA to policy.list("apps.petra_packages")).filterValues { it.isNotEmpty() }
    }

    private fun watched(app: RideApp, target: TargetApp) = target == TargetApp.BOTH || target.name == app.name

    /**
     * The app a package belongs to when [target] watches it, else null. Only the exact packages [isListed] knows
     * (built-in and the policy's «apps.*_packages»): the windows read after a tap are the active window, whatever app
     * it is, and a word match («driver», «ride», «taxi») made another driver app's card one Sabbaq read and tapped.
     */
    fun of(packageName: String?, target: TargetApp): RideApp? {
        val p = packageName?.lowercase() ?: return null
        if (p.startsWith("app.sabbaq")) return null
        extra.entries.firstOrNull { (_, list) -> list.any { it.lowercase() == p } }?.let { (app, _) -> return app.takeIf { watched(it, target) } }
        val app = when (p) {
            BOLT_PACKAGE -> RideApp.BOLT
            PETRA_PACKAGE -> RideApp.PETRA
            JEENY_PACKAGE -> RideApp.JEENY
            else -> return null
        }
        return app.takeIf { watched(it, target) }
    }

    /** Package names the accessibility service listens to for [target], plus Sabbaq's own (live accept test). */
    fun packages(target: TargetApp, ownPackage: String): Array<String> = ridePackages(target) + ownPackage

    /**
     * True only for a listed ride app's own package. The active window after a tap can be any app (WhatsApp,
     * the launcher, Sabbaq itself: field samples of 2026-11-08), and no screen of those may leave the phone.
     */
    fun isListed(packageName: String?): Boolean =
        packageName != null && ridePackages(TargetApp.BOTH).any { it.equals(packageName, ignoreCase = true) }

    /** Every package of [app], in the order a launch tries them: the built-in ones, then the policy's «apps.*_packages». */
    fun packagesOf(app: RideApp): List<String> {
        val builtIn = when (app) {
            RideApp.JEENY -> listOf(JEENY_PACKAGE)
            RideApp.PETRA -> listOf("com.PetraRide_Captain", PETRA_PACKAGE)
            RideApp.BOLT -> listOf(BOLT_PACKAGE)
        }
        return builtIn + extra[app].orEmpty().filter { e -> builtIn.none { it.equals(e, ignoreCase = true) } }
    }

    private fun ridePackages(target: TargetApp): Array<String> =
        builtInPackages(target) + extra.filterKeys { watched(it, target) }.values.flatten()

    private fun builtInPackages(target: TargetApp): Array<String> = when (target) {
        TargetApp.JEENY -> arrayOf(JEENY_PACKAGE)
        TargetApp.BOLT -> arrayOf(BOLT_PACKAGE)
        TargetApp.PETRA -> arrayOf(PETRA_PACKAGE, "com.PetraRide_Captain")
        TargetApp.BOTH -> arrayOf(JEENY_PACKAGE, BOLT_PACKAGE, PETRA_PACKAGE, "com.PetraRide_Captain")
    }

    /**
     * Reads one screen: the policy's screen profiles first (schema 5, docs/REMOTE_ENGINE_V5.md), then the reader the
     * reference engine uses for [app] (Jeeny: learned ids first). A live profile names what it reads and the built-in
     * reader fills the rest; a shadow profile is only compared ([onProfile]); a block profile stops every tap there.
     */
    fun read(
        app: RideApp,
        root: UiNode,
        screenHeight: Int,
        config: EngineConfig,
        learnedIds: LearnedOfferIds?,
        uptimeMs: () -> Long,
        hardDeadline: Long = 0L,
        idleDeadline: Long = 0L,
        abort: app.sabbaq.core.AbortFlag? = null,
        collectAddresses: Boolean = false,
        /** See [JeenyScreenReader.read]; only Jeeny requires a minutes number at all. */
        minutesSettled: Boolean = false,
        /** Receives why the screen gave no offer (reason, detail) when the result is null. */
        onMiss: ((String, String?) -> Unit)? = null,
        /** The ride app's installed version, which a profile may be limited to. */
        appVersion: String? = null,
        /** A profile that applied: its id and "live", "block", "agree" or "differ:<fields>" (shadow). */
        onProfile: ((String, String) -> Unit)? = null,
        /** The window's package, for the id path's full view ids (DirectIdRead); without it the screen is walked. */
        packageName: String? = null,
        /** The minutes to a pickup Jeeny has not timed yet, as a range (ZoneEngine.pickupMinutes); null = none. */
        pickupMinutes: ((String) -> IntRange?)? = null,
    ): ParsedRide? {
        // Bolt and Petra by their ids first when the policy turned it on (Gemini 279 #39), on the live window: an offer it
        // cannot read whole for the driver's conditions goes to the walk as before.
        if (packageName != null && DirectIdRead.on(app, config, Platform.nowMs())) {
            DirectIdRead.read(app, root, packageName, screenHeight, config)?.let { return it }
        }
        // One snapshot of this frame (FrameSnapshot), with or without screen profiles: the profile and the built-in reader
        // walk it once, and a climb from a label to its button reads the parents the walk already holds instead of asking
        // the system for each (Gemini 279 #41: without profiles every parent() was a call). The live node goes back on
        // the offer for its tap.
        val frame = SnapshotNode.of(root)
        var ride = readScreen(app, frame, screenHeight, config, learnedIds, uptimeMs, hardDeadline, idleDeadline, abort, collectAddresses,
            minutesSettled, onMiss, appVersion, onProfile)?.let { r -> if (r.acceptNode is SnapshotNode) r.copy(acceptNode = SnapshotNode.live(r.acceptNode)) else r }
            // Jeeny's and Petra's trip length for the profit condition, from the frame the reader walked (Gemini 279 #269).
            ?.let { r -> if (app != RideApp.BOLT && TripLength.needed(config)) TripLength.fill(r, frame, config) else r }
        val accept = ride?.acceptNode ?: return ride
        if (ride.isActiveRide) return ride
        // A Jeeny accept control not enabled yet ignores the tap (JeenyScreenReader.acceptNotReady): whoever read it (a screen
        // profile too), the card is an offer not drawn whole and is read again. Jeeny only: that is where the field showed
        // it; Bolt and Petra have no field card yet, and a button of theirs that reports itself disabled would never be tapped.
        if (app == RideApp.JEENY && accept.isClickable && runCatching { !accept.isEnabled }.getOrDefault(false)) {
            onMiss?.invoke("no_accept", PartialFrame.seen(ride.price != null, ride.minutes != null || ride.minutesSource == "unknown", false) + ",nr=1")
            return null
        }
        // Jeeny writes the minutes from its route to the rider: the card is drawn first with «يبعُد  دقائق» and the
        // number a moment later (Jeeny 24.1: ride_offer_eta is filled when the route arrives). With a time condition the
        // frame without the number is not decided: Jeeny's redraw with the number is read at once, so no wait is added,
        // and a driver without a time condition is decided on the first frame as before (owner 2026-11-24).
        if (config.timeFilterOn && ride.minutes == null) {
            // Sabbaq's own estimate from the pickup's place when it settles the condition (zones.PickupEstimate); the
            // number Jeeny writes later is read as before when it does not.
            // A time condition alone reads no addresses (the walk ends early): for this card only, the same snapshot is
            // walked again for them, with no wait on the live screen.
            val pickup = ride.pickup ?: if (pickupMinutes == null || collectAddresses) null else runCatching {
                readScreen(app, frame, screenHeight, config, learnedIds, uptimeMs, hardDeadline, idleDeadline, abort, true,
                    minutesSettled, null, appVersion, null)?.pickup
            }.getOrNull()
            val settled = pickup?.let { p -> runCatching { pickupMinutes?.invoke(p) }.getOrNull() }
                ?.let { PickupEstimate.settle(it, config.minTime.toDouble(), config.maxTime.toDouble()) }
            if (settled == null) {
                onMiss?.invoke("no_minutes", "wait=number")
                return null
            }
            ride = ride.copy(minutes = settled, minutesSource = "estimate")
        }
        // A saved touch point (turbo, gesture) lies on the button's visible part. A button with no visible part is still an
        // offer: Jeeny 23.18.6 reports whole windows at x −1079 (fleet samples 2026-11-05), and the accessibility click
        // needs no coordinates; the tap ladder sends no touch off the screen (TapLadder.OFF_SCREEN).
        val window = runCatching { root.bounds() }.getOrNull() ?: return ride
        val shown = runCatching { TapStyle.visible(accept.bounds(), Bounds(0, 0, window.right, window.bottom)) }.getOrNull() ?: return ride
        val inside = ride.clickX in shown.left..shown.right && ride.clickY in shown.top..shown.bottom
        return if (inside) ride else ride.copy(clickX = shown.centerX, clickY = shown.centerY)
    }

    private fun readScreen(
        app: RideApp, root: UiNode, screenHeight: Int, config: EngineConfig, learnedIds: LearnedOfferIds?, uptimeMs: () -> Long,
        hardDeadline: Long, idleDeadline: Long, abort: app.sabbaq.core.AbortFlag?, collectAddresses: Boolean, minutesSettled: Boolean,
        onMiss: ((String, String?) -> Unit)?, appVersion: String?, onProfile: ((String, String) -> Unit)?,
    ): ParsedRide? {
        val policy = config.policy
        val readBuiltIn = { miss: ((String, String?) -> Unit)? ->
            builtIn(app, root, screenHeight, config, learnedIds, uptimeMs, hardDeadline, idleDeadline, abort, collectAddresses, minutesSettled, miss)
        }
        if (policy.profiles.isEmpty()) return readBuiltIn(onMiss)
        // Bounded like the built-in reader: the same node cap, the read's hard deadline and its abort (a profile walk on
        // the main thread may not outlast them). Not the idle deadline: it only ends a walk that has seen nothing yet, and
        // a profile walk is judged whole.
        val read = when (val outcome = ScreenProfiles.resolve(policy.profiles, app, appVersion, root, screenHeight, config.lexicon().currency,
            policy.tap, deadline = hardDeadline, uptimeMs = uptimeMs, abort = abort, maxNodes = JeenyScreenReader.nodeCap(screenHeight))) {
            is ScreenProfiles.Outcome.Applied -> outcome.read
            ScreenProfiles.Outcome.None -> return readBuiltIn(onMiss)
            is ScreenProfiles.Outcome.Cut -> {
                // A walk that did not finish could not tell whether a block profile's screen is this one. Bolt, Petra and
                // the learned-id path read on with no deadline, so falling back would tap the very screen a block profile
                // was published to stop: this frame is not tapped; the next one is read again.
                val v = ScreenProfile.version(appVersion)
                val mine = policy.profiles.filter { it.app == app && it.covers(v) }
                val block = mine.firstOrNull { it.mode == ScreenProfile.Mode.BLOCK }
                (block ?: mine.firstOrNull())?.let { onProfile?.invoke(it.id, "cut:${outcome.reason}") }
                if (block != null) {
                    onMiss?.invoke("profile_incomplete", "id=${block.id}")
                    return null
                }
                return readBuiltIn(onMiss)
            }
        }
        val p = read.profile
        val provider = app.name.lowercase()
        return when (p.mode) {
            ScreenProfile.Mode.BLOCK -> { onProfile?.invoke(p.id, "block"); onMiss?.invoke("profile_block", "id=${p.id}"); null }
            ScreenProfile.Mode.SHADOW -> {
                var builtMiss: String? = null
                readBuiltIn { reason, detail -> builtMiss = reason; onMiss?.invoke(reason, detail) }
                    .also { built -> onProfile?.invoke(p.id, compare(read, built, builtMiss)) }
            }
            ScreenProfile.Mode.LIVE -> when (p.kind) {
                ScreenProfile.Kind.TRIP -> { onProfile?.invoke(p.id, "live"); ParsedRide(isActiveRide = true, provider = provider) }
                ScreenProfile.Kind.NOT_OFFER -> { onProfile?.invoke(p.id, "live"); onMiss?.invoke("not_offer_screen", "id=${p.id}"); null }
                ScreenProfile.Kind.OFFER -> {
                    // What the built-in reader missed is no miss once the profile read the offer: reported, the tapped
                    // offer was also sampled and counted as one that was not read. It stands when the profile finds no button.
                    var missed: Pair<String, String?>? = null
                    // The built-in reader gives up on a frame for the driver's own conditions (Jeeny not yet showing the
                    // fare while a price condition is on); the card's addresses and payment then went with it, and the
                    // profile's offer was decided with no destination though both addresses were on the card (fleet cards
                    // 250 and 462, 2026-11-24). They are read again without those conditions: what the card shows always
                    // comes with the offer.
                    val built = readBuiltIn({ reason, detail -> missed = reason to detail })
                        ?: builtIn(app, root, screenHeight, config.copy(priceEnabled = false, timeEnabled = false), learnedIds, uptimeMs,
                            hardDeadline, idleDeadline, abort, true, true, null)
                    val accept = read.accept
                    if (accept == null) {
                        onProfile?.invoke(p.id, "differ:accept")
                        missed?.let { onMiss?.invoke(it.first, it.second) }
                        built
                    } else if (config.priceFilterOn && read.price == null && built?.price == null) {
                        // The fare is on every Jeeny card, drawn a moment after the button: with a price condition the frame
                        // waits for it as the built-in reader does («no_price»), never decided without it (fleet cards 250,
                        // 427, 462, 2026-11-24: accepted under a price condition before the fare was drawn).
                        onProfile?.invoke(p.id, "live")
                        onMiss?.invoke("no_price", "id=${p.id}")
                        null
                    } else {
                        onProfile?.invoke(p.id, "live")
                        (built ?: ParsedRide(provider = provider)).copy(
                            acceptNode = accept, clickX = read.clickX, clickY = read.clickY,
                            acceptViewId = runCatching { accept.viewId }.getOrNull(),
                            // The profile's bonus first, else the built-in reader's (Gemini 279 #103).
                            price = read.price?.let { it + (read.bonus ?: built?.bonus ?: 0.0) } ?: built?.price,
                            priceSource = if (read.price != null) "profile" else built?.priceSource.orEmpty(),
                            minutes = read.minutes ?: built?.minutes,
                            // Minutes the profile read are known minutes: the built-in reader's «unknown» made the
                            // decision treat them as an offer without a number (audit M-6).
                            minutesSource = if (read.minutes != null) "profile" else built?.minutesSource.orEmpty(),
                            destination = read.destination ?: built?.destination,
                            // A destination the profile read settles what the built-in reader left ambiguous.
                            addressAmbiguous = (read.destination ?: built?.destination).isNullOrBlank() && (built?.addressAmbiguous ?: true),
                            pickup = read.pickup ?: built?.pickup,
                            addresses = read.addresses ?: built?.addresses.orEmpty(),
                            payment = read.payment ?: built?.payment ?: Payment.UNKNOWN,
                            paymentSeen = if (read.payment != null) read.paymentSeen else built?.paymentSeen ?: false,
                            rating = read.rating ?: built?.rating,
                            waitAndSave = read.waitSave ?: built?.waitAndSave ?: false,
                            isActiveRide = false,
                            profileId = p.id,
                        )
                    }
                }
            }
        }
    }

    /** "agree", or which fields the shadow profile read differently from the built-in reader. */
    fun compare(read: ProfileRead, built: ParsedRide?, builtMiss: String? = null): String {
        // A profile that reads an offer where the built-in reader sees a trip or a screen that is no offer would tap the
        // wrong screen: the worst disagreement, said apart (audit 11 UPG-01).
        if (read.accept != null && (built?.isActiveRide == true || builtMiss in NOT_OFFER_MISSES)) return "differ:fp"
        // The offer the built-in reader missed, read by the profile with its fare or minutes: what a repair of a version
        // the built-in reader no longer reads is for (audit 11 UPG-01: it «differed» every time, and a correct repair was
        // dropped after a day). The server counts it as agreement for such a repair.
        // Only where the built-in reader itself said the offer was incomplete: a screen it gave no reason for is no offer it
        // missed (security review of 0131), and stays a disagreement.
        if (read.accept != null && built?.acceptNode == null && builtMiss in INCOMPLETE_OFFER_MISSES && (read.price != null || read.minutes != null)) return "recover"
        val differ = buildList {
            if ((read.accept != null) != (built?.acceptNode != null)) add("accept")
            if (read.profile.price != null && !same(read.price, built?.price)) add("price")
            if (read.profile.minutes != null && read.minutes != built?.minutes) add("minutes")
            // A destination rule that found nothing where the built-in reader found one differs too (audit M-6: it said
            // «agree», and a shadow profile with a dead destination rule could be promoted).
            if (read.profile.destination != null && read.destination != built?.destination) add("dest")
        }
        if (differ.isNotEmpty()) return "differ:" + differ.joinToString("-")
        // The same offer read, but another control to tap (a repair of a tap that took the card): agreement, the target named.
        val a = read.accept?.let { runCatching { it.bounds() }.getOrNull() }
        val b = built?.acceptNode?.let { runCatching { it.bounds() }.getOrNull() }
        // A box a few pixels off is the same control laid out again (Gemini 279 #130: a one-pixel difference was a tap
        // fix, and the server never counted it, so a right repair was dropped after its day).
        return if (a != null && b != null && (kotlin.math.abs(a.centerX - b.centerX) > TAP_MOVED_PX || kotlin.math.abs(a.centerY - b.centerY) > TAP_MOVED_PX)) "agree:tap" else "agree"
    }

    /** How far the profile's control may sit from the built-in reader's and still be the same one. */
    private const val TAP_MOVED_PX = 24

    /** The built-in reader's misses of a screen that is no offer at all (a trip, a cancel or waiting screen). */
    private val NOT_OFFER_MISSES = setOf("trip_screen", "online_screen", "not_offer_screen", "cancel_screen")

    /** The built-in reader's misses of an offer it saw but could not read whole. */
    private val INCOMPLETE_OFFER_MISSES = setOf("no_accept", "no_price", "no_minutes")

    private fun same(a: Double?, b: Double?): Boolean = (a == null && b == null) || (a != null && b != null && kotlin.math.abs(a - b) < 0.01)

    private fun builtIn(
        app: RideApp, root: UiNode, screenHeight: Int, config: EngineConfig, learnedIds: LearnedOfferIds?, uptimeMs: () -> Long,
        hardDeadline: Long, idleDeadline: Long, abort: app.sabbaq.core.AbortFlag?, collectAddresses: Boolean, minutesSettled: Boolean,
        onMiss: ((String, String?) -> Unit)?,
    ): ParsedRide? = when (app) {
        RideApp.BOLT -> {
            val reader = BoltScreenReader(config)
            reader.read(root, screenHeight)?.copy(provider = "bolt")
                ?: run { onMiss?.invoke(reader.lastMiss ?: "unknown", reader.lastMissDetail); null }
        }
        RideApp.PETRA -> {
            val reader = PetraScreenReader(config.policy)
            reader.read(root, screenHeight)?.copy(provider = "petra")
                ?: run { onMiss?.invoke(reader.lastMiss ?: "unknown", reader.lastMissDetail); null }
        }
        RideApp.JEENY -> {
            val reader = JeenyScreenReader(config, uptimeMs)
            learnedIds?.let { reader.readByLearnedIds(root, it) }
                ?: reader.read(root, screenHeight, collectAddresses, hardDeadline, idleDeadline, abort, minutesSettled)
                ?: run { onMiss?.invoke(reader.lastMiss ?: "unknown", reader.lastMissDetail); null }
        }
    }
}
