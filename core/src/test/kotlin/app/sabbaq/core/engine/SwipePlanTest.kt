package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 32-02: the slide runs along the control's middle, right to left on an Arabic screen, reversible. */
class SwipePlanTest {
    private val b = Bounds(100, 1800, 1000, 1900)

    @Test fun right_to_left_then_reversed() {
        val rtl = SwipePlan.of(b, rtl = true, reverse = false)!!
        assertEquals(910, rtl.x1); assertEquals(190, rtl.x2); assertEquals(1850, rtl.y1)
        val back = SwipePlan.of(b, rtl = true, reverse = true)!!
        assertEquals(190, back.x1); assertEquals(910, back.x2)
        assertEquals(190, SwipePlan.of(b, rtl = false, reverse = false)!!.x1)
    }

    @Test fun an_empty_control_has_no_slide() {
        assertNull(SwipePlan.of(Bounds(10, 10, 10, 20), rtl = true, reverse = false))
    }

    @Test fun slides_are_policy_methods_never_the_default() {
        assertTrue("swipe" in TapRules.METHODS && "swipe_reverse" in TapRules.METHODS)
        assertTrue("swipe" !in TapRules.DEFAULT_METHODS)
    }
}
