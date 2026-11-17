package app.sabbaq.core.engine

import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The reference engine's gesture tap (`executeFallbackClicks`, A11y 355–392): without stealth, one
 * point held [OfferFlow.MIN_TAP_HOLD_MS]; with stealth gestures on, the point moves by a Gaussian
 * jitter inside the target (σx = max(4, 0.12·w), σy = max(4, 0.15·h), clamped to half the size − 2)
 * and the hold is N(10, 3) clamped to 5–15 ms in turbo, else N(120, 40) clamped to 70–250 ms. A
 * turbo or blind tap has no node, so the reference uses a 200 × 120 box around the saved point.
 */
object TapStyle {
    const val BLIND_WIDTH = 200
    const val BLIND_HEIGHT = 120

    data class Tap(val x: Float, val y: Float, val holdMs: Long)

    /** [gauss] returns a standard normal sample; [uniform] a value in (0, 1] for the reference's Box–Muller jitter. */
    fun tap(
        x: Float, y: Float, width: Int, height: Int, stealth: Boolean, turbo: Boolean,
        gauss: () -> Double, uniform: () -> Double,
        plainHoldMs: Long = OfferFlow.MIN_TAP_HOLD_MS,
    ): Tap {
        if (!stealth) return Tap(x, y, plainHoldMs)
        val w = width.toFloat(); val h = height.toFloat()
        val jx = jitter(x, max(4f, 0.12f * w), w / 2f - 2f, uniform)
        val jy = jitter(y, max(4f, 0.15f * h), h / 2f - 2f, uniform)
        val g = gauss()
        val hold = if (turbo) clamp((g * 3.0 + 10.0).toLong(), 5L, 15L) else clamp((g * 40.0 + 120.0).toLong(), 70L, 250L)
        return Tap(jx, jy, hold)
    }

    /** `gaussianJitter`: Box–Muller offset scaled by [sigma], clamped to ±[limit]. */
    fun jitter(value: Float, sigma: Float, limit: Float, uniform: () -> Double): Float {
        val r1 = uniform().let { if (it <= 0.0) 1.0E-9 else it }
        val r2 = uniform()
        val offset = (cos(r2 * 2 * kotlin.math.PI) * sqrt(ln(r1) * -2.0) * sigma).toFloat()
        val bound = if (limit < 0f) 0f else limit
        return value + offset.coerceIn(-bound, bound)
    }

    /**
     * A gesture point Android accepts: a stroke at a negative or non-finite coordinate throws (StrokeDescription), and the
     * jitter or a card sliding in from the edge can put one there. Clamped to the screen's top-left corner.
     */
    fun onScreen(x: Float, y: Float): Pair<Float, Float> =
        (if (x.isFinite()) x.coerceAtLeast(0f) else 0f) to (if (y.isFinite()) y.coerceAtLeast(0f) else 0f)

    /**
     * The part of [b] on [screen], or null when none of it is. A card sliding in or out lays its button off the screen
     * (fleet sample 2026-11-05, Jeeny 23.18.6: the whole card at x −1079..0); a touch there throws on older Androids'
     * gesture API or lands on nothing, so a tap aims at the visible part only.
     */
    fun visible(b: app.sabbaq.core.Bounds, screen: app.sabbaq.core.Bounds): app.sabbaq.core.Bounds? {
        val l = maxOf(minOf(b.left, b.right), screen.left)
        val r = minOf(maxOf(b.left, b.right), screen.right)
        val t = maxOf(minOf(b.top, b.bottom), screen.top)
        val bo = minOf(maxOf(b.top, b.bottom), screen.bottom)
        return if (r > l && bo > t) app.sabbaq.core.Bounds(l, t, r, bo) else null
    }

    private fun clamp(v: Long, lo: Long, hi: Long) = if (v < lo) lo else if (v > hi) hi else v
}
