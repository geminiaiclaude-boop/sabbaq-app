package app.sabbaq.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The reference engine's gesture tap, stealth off and on, turbo and not (A11y 355–392). */
class TapStyleTest {
    @Test fun without_stealth_a_plain_40_ms_point() {
        val t = TapStyle.tap(100f, 200f, 300, 90, stealth = false, turbo = true, gauss = { 3.0 }, uniform = { 0.5 })
        assertEquals(TapStyle.Tap(100f, 200f, 40L), t)
    }

    @Test fun stealth_hold_follows_turbo() {
        // Turbo: N(10, 3) clamped to 5–15 ms; otherwise N(120, 40) clamped to 70–250 ms.
        assertEquals(10L, TapStyle.tap(0f, 0f, 200, 120, true, true, { 0.0 }, { 0.5 }).holdMs)
        assertEquals(15L, TapStyle.tap(0f, 0f, 200, 120, true, true, { 9.0 }, { 0.5 }).holdMs)
        assertEquals(5L, TapStyle.tap(0f, 0f, 200, 120, true, true, { -9.0 }, { 0.5 }).holdMs)
        assertEquals(120L, TapStyle.tap(0f, 0f, 200, 120, true, false, { 0.0 }, { 0.5 }).holdMs)
        assertEquals(250L, TapStyle.tap(0f, 0f, 200, 120, true, false, { 9.0 }, { 0.5 }).holdMs)
        assertEquals(70L, TapStyle.tap(0f, 0f, 200, 120, true, false, { -9.0 }, { 0.5 }).holdMs)
    }

    @Test fun stealth_jitter_stays_inside_the_target() {
        repeat(200) {
            val t = TapStyle.tap(500f, 800f, 200, 120, true, false, { 0.0 }, { Math.random() })
            assertTrue(t.x in (500f - 98f)..(500f + 98f))
            assertTrue(t.y in (800f - 58f)..(800f + 58f))
        }
    }
}
