package app.sabbaq.core.engine

import app.sabbaq.core.engine.zones.ExcludeZoneWatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReferenceRemainderTest {
    @Test fun the_warmup_reads_every_made_up_screen() {
        assertEquals(12, ReaderWarmup.run(EngineConfig(targetApp = TargetApp.BOTH)))
    }

    @Test fun busy_spans_are_summed_by_kind_inside_the_window() {
        val ring = BusyRing(4)
        ring.record('D', 1000, 18)
        ring.record('P', 1020, 3)
        ring.record('D', 1030, 2)
        assertEquals("D=20/2,P=3/1", ring.summary(1040, 100))
        assertEquals("old spans leave the window", "", ring.summary(5000, 100))
        repeat(10) { ring.record('C', 6000L + it, 1) }
        assertEquals("the ring keeps only its capacity", "C=4/4", ring.summary(6020, 100))
    }

    @Test fun accepted_destinations_survive_a_restart() {
        var now = 1_000_000L
        val before = ExcludeZoneWatch { now }
        before.recordAccepted("حي الملقا، الرياض")
        val after = ExcludeZoneWatch { now }
        after.restoreAccepted(before.exportAccepted())
        assertTrue(after.acceptedRecently("حي الملقا، الرياض"))
        now += ExcludeZoneWatch.ACCEPT_WINDOW_MS + 1
        assertFalse(after.acceptedRecently("حي الملقا، الرياض"))
        assertEquals("expired entries are not carried over", emptyMap<String, Long>(), after.exportAccepted())
    }
}
