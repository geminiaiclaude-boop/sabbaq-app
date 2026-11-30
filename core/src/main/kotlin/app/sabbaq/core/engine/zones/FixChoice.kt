package app.sabbaq.core.engine.zones

/**
 * Which of two position fixes the zone stage keeps (audit 28 M-04): the phone asks the network, GPS and passive providers
 * at once, and each answer replaced the last, so a coarse network fix minutes old took the place of a GPS fix a second
 * old. The usual rule for several providers: a clearly newer fix wins; otherwise the more accurate one, or a newer one
 * that is not much worse.
 */
object FixChoice {
    /** Newer by this much, a fix wins whatever its accuracy: the driver may have moved since. */
    const val SIGNIFICANTLY_NEWER_MS = 2 * 60_000L

    /** A newer fix may be this much less accurate and still win. */
    const val ACCEPTABLE_WORSE_M = 200f

    class Fix(val lat: Double, val lng: Double, val elapsedMs: Long, val accuracyM: Float?)

    /** A position at all: finite and not the 0,0 a provider gives before its first real fix. */
    fun usable(lat: Double, lng: Double): Boolean =
        lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0 && !(lat == 0.0 && lng == 0.0)

    /** [candidate] replaces [current]. */
    fun better(candidate: Fix, current: Fix?): Boolean {
        if (!usable(candidate.lat, candidate.lng)) return false
        if (current == null) return true
        val delta = candidate.elapsedMs - current.elapsedMs
        if (delta > SIGNIFICANTLY_NEWER_MS) return true
        if (delta < -SIGNIFICANTLY_NEWER_MS) return false
        // A provider without an accuracy is taken as no better than the one kept.
        val a = candidate.accuracyM ?: Float.MAX_VALUE
        val b = current.accuracyM ?: Float.MAX_VALUE
        if (a < b) return true
        return delta > 0 && a - b <= ACCEPTABLE_WORSE_M
    }
}
