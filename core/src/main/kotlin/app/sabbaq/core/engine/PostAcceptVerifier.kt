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
    private const val MAX_NODES = 400

    fun verify(root: UiNode, policy: EnginePolicy = EnginePolicy.DEFAULT, app: RideApp? = null, appVersion: String? = null): PostAcceptOutcome {
        // A live screen profile's own after-tap signals decide first (schema 5); the words below stay the floor.
        if (policy.profiles.isNotEmpty()) {
            val height = runCatching { root.bounds().bottom }.getOrDefault(0).coerceAtLeast(1)
            when (ScreenProfiles.confirmState(policy.profiles, app, appVersion, root, height)) {
                true -> return PostAcceptOutcome.Confirmed(null)
                false -> return PostAcceptOutcome.StillOffer
                null -> Unit
            }
        }
        // The trip words below are Jeeny's: «نقطة الانطلاق» is on Petra's offer card, so a Bolt or Petra tap is
        // confirmed only by that app's own reader seeing its trip screen.
        if (app == RideApp.BOLT || app == RideApp.PETRA) {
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
        val texts = collectTexts(root)
        val still = policy.words("verify.still_offer")
        val active = policy.words("verify.active_ride")
        if (texts.any { t -> still.any { it in t } }) return PostAcceptOutcome.StillOffer
        if (texts.any { t -> active.any { it in t } }) return PostAcceptOutcome.Confirmed(null)
        return PostAcceptOutcome.Inconclusive
    }

    private fun collectTexts(root: UiNode): List<String> {
        val out = ArrayList<String>()
        val queue = ArrayDeque<UiNode>()
        queue.addLast(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val n = queue.removeFirst()
            visited++
            val label = (n.text?.takeIf { it.isNotBlank() } ?: n.description.orEmpty()).trim().lowercase()
            if (label.isNotEmpty()) out += label
            for (i in 0 until n.childCount) runCatching { n.child(i) }.getOrNull()?.let(queue::addLast)
        }
        return out
    }
}
