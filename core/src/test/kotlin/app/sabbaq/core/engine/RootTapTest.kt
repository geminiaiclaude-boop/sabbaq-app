package app.sabbaq.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class RootTapTest {
    private val devices = """
        I: Bus=0019 Vendor=0001 Product=0001 Version=0100
        N: Name="gpio-keys"
        H: Handlers=kbd event0

        I: Bus=0000 Vendor=0000 Product=0000 Version=0000
        N: Name="touchscreen-buttons"
        H: Handlers=event1

        I: Bus=0018 Vendor=0000 Product=0000 Version=0000
        N: Name="fts_ts goodix"
        H: Handlers=event4 cpufreq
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
            val c = RootTap.commands("/dev/input/event4", 500, 1800, 200, 120, turbo,
                uniform = { r.nextDouble() }, randomInt = { a, b -> r.nextInt(a, b) })
            assertEquals(16, c.size)
            val codes = c.map { it.removePrefix("sendevent /dev/input/event4 ").substringBeforeLast(' ') }
            assertEquals(listOf("3 57", "3 53", "3 54", "3 58", "3 48", "3 49", "3 8", "1 330", "0 2", "0 0"), codes.take(10))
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
}
