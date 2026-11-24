package app.sabbaq.service.engine

/**
 * The remote package's plan for a booked frame (FramePlan from the package), bounded before the phone acts on it: a
 * buggy or schema-mismatched package may ask for a reread past the policy's reread list or a hold outside any policy
 * bound, and either threw or stalled on the main thread.
 */
object RemotePlan {
    /** The longest single hold a policy can set (decision.destination_hold_ms and zone_hold_ms: 0..600). */
    const val MAX_HOLD_MS = 600L

    /** Read again only while the reread list has a delay for this frame's next reread. */
    fun reread(planned: Boolean?, phone: () -> Boolean, rereads: Int, delays: Int): Boolean =
        (planned ?: phone()) && rereads in 0 until delays

    /** The package's hold within the policy's bounds, else the phone's own. */
    fun hold(planned: Long?, phone: Long): Long = planned?.coerceIn(0L, MAX_HOLD_MS) ?: phone
}
