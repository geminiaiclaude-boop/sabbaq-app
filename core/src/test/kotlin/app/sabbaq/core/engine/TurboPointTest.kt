package app.sabbaq.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 31-03: turbo aims at the point calibrated on the offer's own ride app, else the shared one. */
class TurboPointTest {
    @Test fun the_calibrated_app_point_wins_and_others_fall_back() {
        val c = EngineConfig(turboModeEnabled = true, clickX = 10, clickY = 20, turboPoints = mapOf("bolt" to listOf(500, 1800)))
        assertEquals(500 to 1800, c.turboPoint("bolt"))
        assertEquals(500 to 1800, c.turboPoint("BOLT"))
        assertEquals(10 to 20, c.turboPoint("jeeny"))
    }

    @Test fun a_calibrated_point_alone_arms_turbo_only_for_its_app() {
        val c = EngineConfig(turboModeEnabled = true, turboPoints = mapOf("jeeny" to listOf(540, 2000)))
        assertTrue(c.hasBlindCoords)
        assertEquals(540 to 2000, c.turboPoint("jeeny"))
        assertNull("no point for Petra: no blind tap there", c.turboPoint("petra"))
        assertFalse(EngineConfig(turboModeEnabled = true, turboPoints = mapOf("jeeny" to listOf(1))).hasBlindCoords)
        assertFalse(EngineConfig(turboModeEnabled = false, turboPoints = mapOf("jeeny" to listOf(1, 2))).hasBlindCoords)
    }

    @Test fun saved_settings_without_points_read_as_before() {
        val c = EngineConfigStore.decode("{\"turboModeEnabled\":true,\"clickX\":5,\"clickY\":6}")!!
        assertTrue(c.turboPoints.isEmpty())
        assertEquals(5 to 6, c.turboPoint("jeeny"))
    }
}
