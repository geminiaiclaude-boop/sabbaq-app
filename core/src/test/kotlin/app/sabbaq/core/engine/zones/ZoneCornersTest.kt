package app.sabbaq.core.engine.zones

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/** Audit 20 M-06: an outline with more corners than a zone may have is cut to fit, keeping its shape. */
class ZoneCornersTest {
    private fun circle(n: Int) = (0 until n).map { i -> val a = 2 * Math.PI * i / n; 24.7 + 0.01 * sin(a) to 46.6 + 0.01 * cos(a) }

    @Test fun a_small_outline_is_left_as_it_is() {
        val p = circle(40)
        assertEquals(p, ZoneCorners.fit(p))
    }

    @Test fun a_large_outline_is_cut_to_the_limit_and_keeps_its_extent() {
        val p = circle(1500)
        val out = ZoneCorners.fit(p)
        assertTrue(out.size in 3..ZoneCorners.MAX)
        // Every kept corner is one of the outline's, and the outline still spans its box.
        assertTrue(out.all { it in p })
        assertTrue(out.maxOf { it.first } - out.minOf { it.first } > 0.019)
        assertTrue(out.maxOf { it.second } - out.minOf { it.second } > 0.019)
    }

    @Test fun never_more_than_asked() {
        assertTrue(ZoneCorners.fit(circle(500), max = 12).size <= 12)
    }
}
