package app.sabbaq.core.engine

/**
 * A bound accessibility service that has gone deaf (audit report 31-01): Android keeps it connected while it stops
 * delivering the ride app's events (seen on some Xiaomi, Samsung and Oppo builds). The funnel only notices after 15
 * quiet minutes and cannot tell a deaf service from a ride app nobody opened; this tells them apart without a time
 * threshold: the ride app's window is in front at two checks in a row, its content changed between them, and not one
 * of its events arrived. Content that changes always sends Android's content-changed event to a listening service.
 *
 * The keeper checks once a minute while monitoring; the first deaf check re-applies the service's settings (the
 * system re-registers the listener), a second one in a row tells the driver to switch the service off and on.
 */
class A11yLiveness {
    /** One look at the front window: whether it is a ride app's and a fingerprint of what it shows (0 = unread). */
    data class Probe(val rideAppInFront: Boolean, val fingerprint: Long)

    enum class Step { HEALTHY, UNKNOWN, HEAL, ALERT }

    private var last: Probe? = null
    private var eventsAtLast = 0L
    private var deafInARow = 0

    /** The episode in progress has been told to the driver; cleared by the first healthy check. */
    var alerted = false
        private set

    /** [events] is the service's running count of ride-app events. */
    fun check(probe: Probe, events: Long): Step {
        val before = last
        val heard = events - eventsAtLast
        last = probe
        eventsAtLast = events
        if (before == null || !probe.rideAppInFront || !before.rideAppInFront || probe.fingerprint == 0L || before.fingerprint == 0L) {
            return Step.UNKNOWN
        }
        if (heard > 0 || probe.fingerprint == before.fingerprint) {
            deafInARow = 0
            alerted = false
            return Step.HEALTHY
        }
        deafInARow++
        return when {
            deafInARow == 1 -> Step.HEAL
            alerted -> Step.UNKNOWN
            else -> { alerted = true; Step.ALERT }
        }
    }

    /** Monitoring stopped or the service went away: a later check starts over. */
    fun reset() {
        last = null
        deafInARow = 0
        alerted = false
    }

    companion object {
        /** Nodes read for the fingerprint: enough to see a redraw, few enough for a once-a-minute main-thread read. */
        const val FINGERPRINT_NODES = 60

        /** A fingerprint from the texts and sizes of the first nodes; never 0 for a read window. */
        fun fingerprint(parts: List<String>): Long {
            var h = 1125899906842597L
            for (p in parts) for (c in p) h = 31 * h + c.code
            return if (h == 0L) 1L else h
        }
    }
}
