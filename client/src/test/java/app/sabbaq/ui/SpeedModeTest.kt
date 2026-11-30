package app.sabbaq.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 31-05: one speed choice sets the turbo, finger-like and smart-delay switches together. */
class SpeedModeTest {
    @Test fun each_mode_sets_its_switches_and_reads_back() {
        val d = FilterDraft(turboEnabled = true, stealthGestures = true, smartDelayEnabled = true, smartDelayMin = "300", smartDelayMax = "600")
        val normal = SpeedMode.apply(d, SpeedMode.NORMAL)
        assertEquals(SpeedMode.NORMAL, SpeedMode.of(normal))
        assertFalse(normal.turboEnabled || normal.stealthGestures || normal.smartDelayEnabled)
        val human = SpeedMode.apply(normal, SpeedMode.HUMAN)
        assertEquals(SpeedMode.HUMAN, SpeedMode.of(human))
        assertTrue(human.stealthGestures && human.smartDelayEnabled)
        assertEquals(SpeedMode.TURBO, SpeedMode.of(SpeedMode.apply(human, SpeedMode.TURBO)))
    }

    @Test fun human_without_a_delay_range_leaves_the_delay_off() {
        val human = SpeedMode.apply(FilterDraft(), SpeedMode.HUMAN)
        assertTrue(human.stealthGestures)
        assertFalse(human.smartDelayEnabled)
    }

    @Test fun the_choice_and_the_bring_to_front_switch_are_wired() {
        val e = app.sabbaq.SplitSources.read("src/main/java/app/sabbaq/ui/AdvancedFiltersEditor.kt")
        assertTrue("SpeedModeRow(draft, onDraftChange)" in e)
        assertTrue("BringRideAppCondition(draft, onDraftChange)" in e)
        val n = app.sabbaq.SplitSources.read("src/main/java/app/sabbaq/service/SabbaqNotificationService.kt")
        assertTrue("if (cfg.bringRideAppToFront) RideForegroundAssist.bring(this, notification.contentIntent, ::send)" in n)
    }
}
