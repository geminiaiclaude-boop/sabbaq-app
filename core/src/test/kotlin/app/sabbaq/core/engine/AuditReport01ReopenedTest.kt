package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Test

/** Audit report 01, the parts first left (2026-11-26), each test failing on the code before its fix. */
class AuditReport01ReopenedTest {
    // N-1: the walk met both icons before both address texts, and the second icon took the first address.
    @Test fun n1_each_icon_takes_the_address_on_its_own_line() {
        fun line(icon: String, address: String, top: Int) = FakeNode(className = "android.view.View", rect = Bounds(0, top, 1080, top + 80), children = listOf(
            FakeNode(description = icon, rect = Bounds(20, top + 10, 80, top + 70)),
            FakeNode(className = "android.view.View", rect = Bounds(100, top, 1060, top + 80), children = listOf(
                FakeNode(text = address, rect = Bounds(100, top + 10, 1060, top + 70))))))
        val root = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "يبعد 4 دقائق", rect = Bounds(60, 1300, 1020, 1360)),
            FakeNode(text = "25.50 ر.س", rect = Bounds(60, 1400, 1020, 1460)),
            line("pickup", "حي النرجس", 1500),
            line("destination", "حي الملقا", 1600),
            FakeNode(text = "قبول العرض", isClickable = true, rect = Bounds(60, 2136, 1020, 2280))))
        // A destination rule, so the addresses are read (audit 01 M-8).
        val ride = JeenyScreenReader(EngineConfig(destCheckEnabled = true, destKeywords = "مطار"), { 0L }).read(root, 2400, minutesSettled = true)
        assertEquals("حي الملقا", ride?.destination)
        assertEquals("حي النرجس", ride?.pickup)
    }

    // M-11: a Bolt fare written on the distance's row («صافي 25.50 · 2.5 كم» over three nodes) was skipped.
    @Test fun m11_a_bolt_fare_on_the_distances_row_is_read_and_a_rate_per_km_never() {
        fun screen(vararg row: FakeNode) = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = row.toList() + listOf(
            FakeNode(text = "4 دقائق", rect = Bounds(60, 1100, 1020, 1160)),
            FakeNode(viewId = "ee.mtakso.driver:id/acceptButton", isClickable = true, rect = Bounds(60, 1150, 1020, 1300))))
        val read = BoltScreenReader(EngineConfig()).read(screen(
            FakeNode(text = "صافي", rect = Bounds(60, 1000, 300, 1060)), FakeNode(text = "25.50", rect = Bounds(320, 1000, 600, 1060)),
            FakeNode(text = "2.5 كم", rect = Bounds(700, 1000, 1020, 1060))), 2400)
        assertEquals(25.5, read?.price ?: -1.0, 0.001)
        val rate = BoltScreenReader(EngineConfig()).read(screen(FakeNode(text = "1.50 ر.س/كم  2.5 كم", rect = Bounds(60, 1000, 1020, 1060))), 2400)
        assertEquals("a rate per kilometre is no fare", null, rate?.price?.takeIf { it == 1.5 })
    }

    // I-1: the heap simplification drops exactly what the old full rescan dropped, and a 2,000-point district is fast.
    @Test fun i1_simplify_keeps_the_same_points_and_is_fast() {
        fun rescan(points: List<DoubleArray>, max: Int): List<DoubleArray> {
            val pts = points.toMutableList()
            while (pts.size > max) {
                var drop = 0; var least = Double.MAX_VALUE
                for (i in pts.indices) {
                    val a = pts[(i - 1 + pts.size) % pts.size]; val b = pts[i]; val c = pts[(i + 1) % pts.size]
                    val area = kotlin.math.abs((b[1] - a[1]) * (c[0] - a[0]) - (c[1] - a[1]) * (b[0] - a[0]))
                    if (area < least) { least = area; drop = i }
                }
                pts.removeAt(drop)
            }
            return pts
        }
        val rnd = java.util.Random(7)
        repeat(20) { round ->
            val n = 70 + round * 13
            val ring = (0 until n).map { k ->
                val t = 2 * Math.PI * k / n; val r = 1.0 + rnd.nextDouble() * 0.3
                doubleArrayOf(24.7 + r * Math.sin(t) * 0.01, 46.6 + r * Math.cos(t) * 0.01)
            }
            assertEquals(rescan(ring, 60).map { it.toList() }, app.sabbaq.core.engine.zones.CityIndex.simplify(ring, 60).map { it.toList() })
        }
        val big = (0 until 2000).map { k -> val t = 2 * Math.PI * k / 2000; doubleArrayOf(Math.sin(t) + rnd.nextDouble() * 1e-4, Math.cos(t)) }
        val start = System.nanoTime()
        assertEquals(60, app.sabbaq.core.engine.zones.CityIndex.simplify(big, 60).size)
        org.junit.Assert.assertTrue("2,000 points in under 200 ms", System.nanoTime() - start < 200_000_000L)
    }
}
