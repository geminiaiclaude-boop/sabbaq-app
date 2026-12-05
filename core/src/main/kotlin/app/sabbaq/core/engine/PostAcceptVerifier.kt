package app.sabbaq.core.engine

sealed class PostAcceptOutcome {
    /** The ride app moved to the trip screen: the tap was accepted. */
    data class Confirmed(val pickupAddress: String?) : PostAcceptOutcome()
    /** An accept control is still on screen. */
    object StillOffer : PostAcceptOutcome()
    object Inconclusive : PostAcceptOutcome()
}

/**
 * Which window a tap's confirmation is read on: the active window when it is the ride app's, else the first other
 * window on screen that is (another app's window on top hid the trip screen behind it, field data 2026-11-11..13).
 */
object RideWindow {
    const val ACTIVE = -1

    /** [ACTIVE], the index in [others] of the ride app's window, or null when no window on screen is the ride app's. */
    fun pick(activePackage: String?, others: List<String?>, isRideApp: (String?) -> Boolean): Int? {
        if (activePackage != null && isRideApp(activePackage)) return ACTIVE
        return others.indexOfFirst { it != null && isRideApp(it) }.takeIf { it >= 0 }
    }

    /**
     * Whether a read may be acted on. A ride-app window behind another app's is read only to confirm a trip: an offer
     * read there is never decided or tapped, since a coordinate tap would land on the app in front.
     */
    fun usable(fromBackground: Boolean, isActiveRide: Boolean): Boolean = !fromBackground || isActiveRide

    /** A tap at screen coordinates (gesture, root touch) only while the ride app's window is the active one. */
    fun mayTapAt(activePackage: String?, isRideApp: (String?) -> Boolean): Boolean = activePackage != null && isRideApp(activePackage)

    /** One window on screen: its app's package (null when its tree cannot be read) and whether it is an app's window. */
    data class Win(val pkg: String?, val application: Boolean)

    /**
     * The ride app's window to read when it is not the active one, or null. With the phone locked, or its screen off,
     * Jeeny shows an offer in its own floating activity (`RideBackgroundActivity`) above the lock screen and above other
     * apps, and the active window is then the lock screen (no tree) or the app below: every read failed
     * (`root_unavailable`, `other_app`) and the driver accepted by hand (field data 2026-11-12..18: one such failure
     * a second before each «unseen» accept). The ride app's window counts as in front when no other app's window is
     * above it; the lock screen, the system bars and Sabbaq's own control are not apps in front. [windows] go topmost
     * first. A window behind another app's stays a confirmation-only read ([usable]).
     */
    fun front(windows: List<Win>, isRideApp: (String?) -> Boolean, isSelf: (String?) -> Boolean): Int? {
        for ((i, w) in windows.withIndex()) {
            if (w.pkg != null && isRideApp(w.pkg)) return i
            if (w.application && !isSelf(w.pkg)) return null
        }
        return null
    }

    /**
     * Whether the read of a changed part of the screen is acted on, or the whole window is read instead. A part with
     * no offer and no trip says nothing. Jeeny's trip screen confirms a waiting tap only through the whole window's
     * check, so a part that shows it while a tap waits books that read: passed on as it was, it confirmed nothing and
     * the confirmation waited for another screen change or for the watchdog.
     */
    fun partDecides(aborted: Boolean, hasAccept: Boolean, isActiveRide: Boolean, jeeny: Boolean, tapPending: Boolean): Boolean = when {
        aborted -> false
        hasAccept -> true
        else -> isActiveRide && !(jeeny && tapPending)
    }
}

/** The reference engine's post-tap check for Jeeny (`AbstractC2279pu`, reference engine notes). */
object PostAcceptVerifier {
    /** Built-in "the offer is still there" texts; a policy changes them as "verify.still_offer". */
    val STILL_OFFER = listOf("accept offer", "accept the offer", "قبول الطلب", "قبول العرض")
    /** Built-in "the trip started" texts; a policy changes them as "verify.active_ride". */
    val ACTIVE_RIDE = listOf(
        "arrived at pickup", "arrived at pickup location", "cancel ride", "end ride", "navigate", "picking",
        "pickup location", "in progress", "وصلت إلى نقطة الانطلاق", "وصلت الى نقطة الانطلاق",
        "وصلت إلى نقطة الإقلاع", "نقطة الانطلاق", "إنهاء المشوار", "انهاء المشوار", "إلغاء المشوار",
        "الغاء المشوار", "عرض الاتجاهات", "عرض الإتجاهات", "التوصيل", "في التوصيل", "جارٍ التوصيل",
        "i arrived", "start journey", "charge ride", "yes, boarded",
    )

    /**
     * [profilesOnly]: the frame was read already (Gemini 279 #108), so Bolt's and Petra's reader is not run again on the
     * same root; only a screen profile's after-tap signals answer, else Inconclusive and the frame's own reading decides.
     */
    fun verify(root: UiNode, policy: EnginePolicy = EnginePolicy.DEFAULT, app: RideApp? = null, appVersion: String? = null,
               profilesOnly: Boolean = false): PostAcceptOutcome {
        // A live screen profile's own after-tap signals decide first (schema 5); the words below stay the floor.
        if (policy.profiles.isNotEmpty()) {
            val height = runCatching { root.bounds().bottom }.getOrDefault(0).takeIf { it > 0 } ?: 2400
            when (ScreenProfiles.confirmState(policy.profiles, app, appVersion, root, height)) {
                true -> return PostAcceptOutcome.Confirmed(null)
                false -> return PostAcceptOutcome.StillOffer
                null -> Unit
            }
        }
        // The trip words below are Jeeny's: «نقطة الانطلاق» is on Petra's offer card, so a Bolt or Petra tap is
        // confirmed only by that app's own reader seeing its trip screen.
        if (app == RideApp.BOLT || app == RideApp.PETRA) {
            if (profilesOnly) return PostAcceptOutcome.Inconclusive
            val height = runCatching { root.bounds().bottom }.getOrDefault(0).takeIf { it > 0 } ?: 2400
            val read = runCatching {
                if (app == RideApp.BOLT) BoltScreenReader(EngineConfig(policy = policy)).read(root, height)
                else PetraScreenReader(policy).read(root, height)
            }.getOrNull()
            return when {
                read?.isActiveRide == true -> PostAcceptOutcome.Confirmed(null)
                read?.acceptNode != null -> PostAcceptOutcome.StillOffer
                else -> PostAcceptOutcome.Inconclusive
            }
        }
        // As many nodes as a read of this screen walks (300/400/600): a tall screen's trip words past node 400 confirm too.
        val texts = collectTexts(root, JeenyScreenReader.nodeCap(runCatching { root.bounds().bottom }.getOrDefault(0).takeIf { it > 0 } ?: 2400))
        // The rider's chat is part of a trip: a message reading «قبول» there is no offer still shown (audit N-5).
        if (texts.any { it == JeenyScreenReader.CHAT_SCREEN }) return PostAcceptOutcome.Confirmed(null)
        val still = policy.words("verify.still_offer")
        val active = policy.words("verify.active_ride")
        if (texts.any { t -> still.any { it in t } }) return PostAcceptOutcome.StillOffer
        // Jeeny's offer screen still in front (its own markers), or a strong accept word as a whole label («Accept»,
        // «قبول»): the offer, not a trip, whatever trip-like line its card also shows («Pickup location») (audit A1-04).
        val strong = policy.words("jeeny.strong_accept")
        if (texts.any { t -> t == JeenyScreenReader.OFFER_SCREEN || t == JeenyScreenReader.OFFER_ACCEPT || t in strong }) return PostAcceptOutcome.StillOffer
        if (texts.any { t -> active.any { it in t } }) return PostAcceptOutcome.Confirmed(null)
        return PostAcceptOutcome.Inconclusive
    }

    private fun collectTexts(root: UiNode, cap: Int): List<String> {
        val out = ArrayList<String>()
        val queue = ArrayDeque<UiNode>()
        queue.addLast(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < cap) {
            val n = queue.removeFirst()
            visited++
            // Folded as the screen profiles fold: direction marks and doubled spaces made «قبول» no exact word (audit N-5).
            val label = ScreenProfiles.fold(JeenyLexicon.latinDigits(n.text?.takeIf { it.isNotBlank() } ?: n.description.orEmpty()))
            if (label.isNotEmpty()) out += label
            for (i in 0 until n.childCount) { if (visited + queue.size >= cap) break; runCatching { n.child(i) }.getOrNull()?.let(queue::addLast) }
        }
        return out
    }
}
