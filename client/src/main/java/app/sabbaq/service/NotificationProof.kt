package app.sabbaq.service

import app.sabbaq.core.engine.RideApp

/**
 * What proves a notification accept ([NotificationAccepts]): a trip that appears after the accept went out, in Jeeny.
 * Any Jeeny notification titled «Current Ride» while an accept waited, or any ride app's trip screen, confirmed it, so an
 * ongoing trip's notification re-post or a Bolt/Petra trip screen confirmed an accept Jeeny refused (wrong statistics,
 * celebration and tone). Now the trip must be new: none was showing when the accept was sent, the notification was
 * posted after it, and a trip screen is Jeeny's own.
 */
object NotificationProof {
    /** Jeeny's foreground-service title while a trip is assigned (its string «current_ride», 24.1.0). */
    const val CURRENT_RIDE = "Current Ride"

    /** The trip titles: the English one plus the policy's Jeeny trip phrases («jeeny.active_ride»), compared whole. */
    fun titles(policyPhrases: List<String>): List<String> = (listOf(CURRENT_RIDE) + policyPhrases).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    fun isTripTitle(title: String?, titles: List<String>): Boolean {
        val t = title?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return titles.any { it.equals(t, ignoreCase = true) }
    }

    /** A trip notification posted at [postTimeWall] proves the accept sent at [sentWall]. */
    fun byNotification(title: String?, postTimeWall: Long, sentWall: Long, tripBefore: Boolean, titles: List<String>): Boolean =
        // At or after the send (audit F-02: within the same millisecond the proof failed); no trip shown before it is
        // what tells this ride from an older one.
        !tripBefore && sentWall > 0L && postTimeWall >= sentWall && isTripTitle(title, titles)

    /** The trip screen of [app] proves the accept: Jeeny's only, and only a trip that was not on screen before. */
    fun byTripScreen(app: RideApp?, tripBefore: Boolean): Boolean = !tripBefore && app == RideApp.JEENY
}
