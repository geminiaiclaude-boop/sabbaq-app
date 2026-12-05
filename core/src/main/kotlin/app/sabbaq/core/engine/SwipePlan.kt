package app.sabbaq.core.engine

import app.sabbaq.core.Bounds

/**
 * A slide across an accept control (audit 32-02): if a ride app turns «قبول» into a slider, the policy puts «swipe»
 * (and «swipe_reverse») in `tap.methods` and Sabbaq slides instead of tapping, with no app update. The stroke runs
 * along the control's middle from 10% inside its start edge to 10% inside its end edge; [rtl] (an Arabic screen) starts
 * at the right. [reverse] is the other way, for the policy's second step when the first was not taken.
 */
object SwipePlan {
    data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int, val durationMs: Long)

    /** A human slide's length in time: long enough for a slider to follow, short enough not to read as a hold. */
    const val DURATION_MS = 300L

    fun of(b: Bounds, rtl: Boolean, reverse: Boolean): Swipe? {
        val w = b.right - b.left
        if (w <= 0 || b.bottom <= b.top) return null
        val inset = w / 10
        val y = (b.top + b.bottom) / 2
        val left = b.left + inset
        val right = b.right - inset
        val fromRight = rtl != reverse
        return if (fromRight) Swipe(right, y, left, y, DURATION_MS) else Swipe(left, y, right, y, DURATION_MS)
    }
}
