package app.sabbaq.core.engine.zones

import kotlin.math.abs
import kotlin.math.hypot

/**
 * A zone has at most [MAX] corners: the server and the list check refuse more (private.zones_ok), so a zone drawn or
 * taken from a district outline with more was saved on the phone and then refused for the whole country (audit 20
 * M-06). Drawing stops at the limit, and an outline with more is simplified to fit, keeping its shape.
 */
object ZoneCorners {
    const val MAX = 100

    /** [points] (latitude, longitude) reduced to [max] corners at most: Douglas–Peucker with a growing tolerance. */
    fun fit(points: List<Pair<Double, Double>>, max: Int = MAX): List<Pair<Double, Double>> {
        if (points.size <= max) return points
        var tolerance = 0.00001
        var out = points
        repeat(40) {
            out = simplify(points, tolerance)
            if (out.size <= max) return out
            tolerance *= 1.6
        }
        // Never more than the limit, whatever the outline: evenly spaced corners.
        return (0 until max).map { points[it * points.size / max] }
    }

    private fun simplify(points: List<Pair<Double, Double>>, tolerance: Double): List<Pair<Double, Double>> {
        if (points.size < 3) return points
        val keep = BooleanArray(points.size)
        keep[0] = true; keep[points.size - 1] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to points.size - 1)
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            var far = -1
            var farDist = 0.0
            for (i in a + 1 until b) {
                val d = distance(points[i], points[a], points[b])
                if (d > farDist) { farDist = d; far = i }
            }
            if (far >= 0 && farDist > tolerance) {
                keep[far] = true
                stack.addLast(a to far); stack.addLast(far to b)
            }
        }
        return points.filterIndexed { i, _ -> keep[i] }
    }

    private fun distance(p: Pair<Double, Double>, a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
        val dx = b.second - a.second
        val dy = b.first - a.first
        val len = hypot(dx, dy)
        if (len == 0.0) return hypot(p.second - a.second, p.first - a.first)
        return abs(dy * (p.second - a.second) - dx * (p.first - a.first)) / len
    }
}
