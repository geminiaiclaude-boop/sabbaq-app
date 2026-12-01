package app.sabbaq.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Audit report 33-06: only another tapping service on the same apps counts; the speed is a median of real taps. */
class CoexistencePolicyTest {
    private val jeeny = setOf("me.com.easytaxista")

    @Test fun only_a_tapping_non_system_non_tool_service_on_the_same_apps_counts() {
        val list = listOf(
            CoexistencePolicy.Service("app.sabbaq.driver", false, false, true, null),
            CoexistencePolicy.Service("talkback", true, true, true, null),
            CoexistencePolicy.Service("switch", false, true, true, null),
            CoexistencePolicy.Service("reader", false, false, false, null),
            CoexistencePolicy.Service("other.bank", false, false, true, setOf("com.bank")),
            CoexistencePolicy.Service("tapper", false, false, true, null),
            CoexistencePolicy.Service("tapper2", false, false, true, jeeny),
        )
        assertEquals(2, CoexistencePolicy.contending(list, "app.sabbaq.driver", jeeny))
    }

    @Test fun median_of_the_last_taps() {
        val m = AcceptLatencyMeter()
        m.add(10); m.add(30)
        assertNull(m.medianMs())
        m.add(20)
        assertEquals(20L, m.medianMs())
        repeat(25) { m.add(100) }
        assertEquals(100L, m.medianMs())
    }
}
