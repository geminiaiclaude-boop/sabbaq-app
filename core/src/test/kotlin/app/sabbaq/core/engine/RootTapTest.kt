package app.sabbaq.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class RootTapTest {
    /** A panel that counts in display pixels, upright: the point is written as drawn. */
    private val identity = RootTap.Panel(0, 1079, 0, 2399, 1080, 2400, 0)

    private val devices = """
        I: Bus=0019 Vendor=0001 Product=0001 Version=0100
        N: Name="gpio-keys"
        H: Handlers=kbd event0
        B: PROP=0
        B: EV=3
        B: KEY=8000 100000 0 0 0

        I: Bus=0000 Vendor=0000 Product=0000 Version=0000
        N: Name="touchscreen-buttons"
        H: Handlers=event1
        B: PROP=0
        B: EV=3
        B: KEY=40000800 40 0 0 0

        I: Bus=0018 Vendor=0000 Product=0000 Version=0000
        N: Name="fts_ts goodix"
        H: Handlers=event4 cpufreq
        B: PROP=2
        B: EV=b
        B: KEY=400 0 0 0 0 0
        B: ABS=6618000 0
    """.trimIndent().lines().joinToString("\n") { it.trim() }

    @Test fun picksTheTouchPanelNotButtonsOrKeys() {
        assertEquals("/dev/input/event4", RootTap.touchDevice(devices))
    }

    @Test fun noTouchPanelMeansNoRootTap() {
        assertNull(RootTap.touchDevice("N: Name=\"gpio-keys\"\nH: Handlers=kbd event0"))
    }

    @Test fun truncatedGaussStaysInRange() {
        val r = Random(7)
        repeat(2000) {
            val v = RootTap.truncatedGauss(10.0, 3.0, 5.0, 15.0) { r.nextDouble() }
            assertTrue(v in 5.0..15.0)
        }
    }

    @Test fun commandsFollowTheReferenceTouchInOrderAndInsideTheTarget() {
        val r = Random(3)
        repeat(300) { i ->
            val turbo = i % 2 == 0
            val c = RootTap.commands("/dev/input/event4", 500, 1800, 200, 120, turbo, identity,
                uniform = { r.nextDouble() }, randomInt = { a, b -> r.nextInt(a, b) })
            assertEquals(16, c.size)
            val codes = c.map { it.removePrefix("sendevent /dev/input/event4 ").substringBeforeLast(' ') }
            assertEquals(listOf("3 57", "3 53", "3 54", "3 58", "3 48", "3 49", "3 52", "1 330", "0 2", "0 0"), codes.take(10))
            assertEquals(listOf("3 58", "3 57", "1 330", "0 2", "0 0"), codes.drop(11))
            assertEquals("-1", c[12].substringAfterLast(' '))
            val x = c[1].substringAfterLast(' ').toInt()
            val y = c[2].substringAfterLast(' ').toInt()
            assertTrue(x in 400..600 && y in 1740..1860)
            val hold = c[10].removePrefix("sleep ").toDouble()
            if (turbo) assertTrue(hold in 0.005..0.015) else assertTrue(hold in 0.070..0.250)
            val pressure = c[3].substringAfterLast(' ').toInt()
            assertTrue(pressure in 25..75)
            assertEquals(maxOf(10, (pressure * 0.3).toInt()), c[11].substringAfterLast(' ').toInt())
        }
    }

    @Test fun degenerateTargetsReturnAtOnceWithoutThrowing() {
        var draws = 0
        val counting = { draws++; 0.5 }
        // A zero-size target, an inverted range and a zero sigma: no redraw loop, no IllegalArgumentException.
        assertEquals(10.0, RootTap.truncatedGauss(10.0, 3.0, 10.0, 10.0, counting), 0.0)
        assertEquals(12.0, RootTap.truncatedGauss(20.0, 3.0, 12.0, 8.0, counting), 0.0)
        assertEquals(9.0, RootTap.truncatedGauss(9.0, 0.0, 5.0, 15.0, counting), 0.0)
        assertEquals(0, draws)
    }
}
