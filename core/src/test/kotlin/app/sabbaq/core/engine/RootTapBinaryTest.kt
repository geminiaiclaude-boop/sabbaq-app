package app.sabbaq.core.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit 09 P0-3: the binary root touch, off by default and written only as the panel and the writer allow. */
class RootTapBinaryTest {
    private val panel = RootTap.Panel(0, 1079, 0, 2399, 1080, 2400, 0)
    private val getevent = """
        add device 1: /dev/input/event3
          name:     "fts_ts"
          events:
            ABS (0003): ABS_MT_SLOT           : value 0, min 0, max 9, fuzz 0, flat 0, resolution 0
                        ABS_MT_TOUCH_MAJOR    : value 0, min 0, max 255, fuzz 0, flat 0, resolution 0
                        ABS_MT_POSITION_X     : value 0, min 0, max 1079, fuzz 0, flat 0, resolution 0
                        ABS_MT_POSITION_Y     : value 0, min 0, max 2399, fuzz 0, flat 0, resolution 0
                        ABS_MT_TRACKING_ID    : value 0, min 0, max 65535, fuzz 0, flat 0, resolution 0
                        ABS_MT_PRESSURE       : value 0, min 0, max 255, fuzz 0, flat 0, resolution 0
    """.trimIndent()

    /** The bytes of a printf format of octal escapes. */
    private fun bytes(format: String): List<Int> = Regex("""\\([0-7]{3})""").findAll(format).map { it.groupValues[1].toInt(8) }.toList()

    private fun events(format: String, size: Int): List<Triple<Int, Int, Int>> = bytes(format).chunked(size).map { e ->
        val at = size - 8
        Triple(e[at] or (e[at + 1] shl 8), e[at + 2] or (e[at + 3] shl 8),
            e[at + 4] or (e[at + 5] shl 8) or (e[at + 6] shl 16) or (e[at + 7] shl 24))
    }

    @Test fun the_panels_axes_and_the_writers_size() {
        val axes = RootTap.axes(getevent)
        assertEquals(9, axes.slotMax)
        assertEquals(0 to 255, axes.pressure)
        assertTrue(axes.major)
        assertFalse(axes.minor)
        assertNull(axes.orientation)
        assertEquals(24, RootTap.eventSize(" 02\n"))
        assertEquals(16, RootTap.eventSize(" 01"))
        assertNull(RootTap.eventSize(""))
    }

    @Test fun a_whole_touch_on_the_last_slot_lifted_after_the_hold() {
        for (size in listOf(16, 24)) {
            val script = RootTap.binaryScript("/dev/input/event3", 540, 2000, 300, 100, false, panel, RootTap.axes(getevent), size,
                uniform = { 0.5 }, randomInt = { from, _ -> from })!!
            val parts = Regex("printf '([^']*)' > /dev/input/event3").findAll(script).map { it.groupValues[1] }.toList()
            assertEquals(2, parts.size)
            assertTrue("the finger is lifted whatever happened", "; sleep " in script && "&&" !in script)
            val down = events(parts[0], size)
            assertEquals(Triple(3, 0x2f, 9), down.first())
            assertTrue(down.any { it.first == 3 && it.second == 0x35 })
            assertTrue(down.any { it.first == 3 && it.second == 0x3a && it.third in 1..255 })
            assertFalse("no orientation the panel lacks, and never ABS_WHEEL", down.any { it.second == 0x34 || (it.first == 3 && it.second == 8) })
            assertEquals(Triple(1, 330, 1), down[down.size - 2])
            assertEquals(Triple(0, 0, 0), down.last())
            val up = events(parts[1], size)
            assertEquals(listOf(Triple(3, 0x2f, 9), Triple(3, 0x39, -1), Triple(1, 330, 0), Triple(0, 0, 0)), up)
        }
    }

    @Test fun no_binary_touch_without_slots_a_known_size_or_a_device_node() {
        val noSlots = RootTap.axes(getevent.lines().filterNot { "ABS_MT_SLOT" in it }.joinToString("\n"))
        val args = { axes: RootTap.Axes, size: Int?, dev: String ->
            RootTap.binaryScript(dev, 540, 2000, 300, 100, true, panel, axes, size, { 0.5 }, { from, _ -> from })
        }
        assertNull(args(noSlots, 24, "/dev/input/event3"))
        assertNull(args(RootTap.axes(getevent), null, "/dev/input/event3"))
        assertNull(args(RootTap.axes(getevent), 24, "/dev/input/event3; rm -rf /"))
    }

    @Test fun the_policy_key_is_schema_14_and_off_by_default() {
        assertEquals(RootTap.WRITE_SENDEVENT, TapRules().rootWrite)
        fun parse(body: String) = EnginePolicy.parse(Json.parseToJsonElement("""{"version":2,"body":$body}""") as JsonObject)
        assertEquals(RootTap.WRITE_BINARY, parse("""{"schema":14,"tap":{"root_write":"binary"}}""").getOrThrow().tap.rootWrite)
        assertTrue((parse("""{"schema":13,"tap":{"root_write":"binary"}}""").exceptionOrNull() as EnginePolicy.Invalid).errors.contains("schema_needs_14"))
        assertTrue((parse("""{"schema":14,"tap":{"root_write":"fast"}}""").exceptionOrNull() as EnginePolicy.Invalid).errors.contains("tap:root_write"))
        // An older engine package goes without it: the phone writes the touch, never the package.
        val older = EnginePolicy.forPackage("""{"version":2,"body":{"schema":14,"tap":{"root_write":"binary","climb_hops":2}}}""", 13)
        assertFalse("root_write" in older)
        assertTrue("\"climb_hops\":2" in older && "\"schema\":13" in older)
    }
}
