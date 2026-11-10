package app.sabbaq.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The installed ride apps a phone reports (DEVICE_INFO ride_apps) fit the server's detail rule and say nothing else. */
class RideAppsReportTest {
    private val serverDetail = Regex("^[a-z0-9_.:=,-]{1,96}$")

    @Test fun readable_elsewhere_and_missing_apps() {
        val d = RideAppsReport.detail(setOf("jeeny"), setOf("petra")) { if (it == "jeeny") "24.1.0" else null }
        assertEquals("j=1:24.1.0,b=0,p=2", d)
        assertTrue(serverDetail.matches(d))
    }

    @Test fun odd_versions_never_break_the_server_rule() {
        val d = RideAppsReport.detail(setOf("jeeny", "bolt", "petra"), emptySet()) { "V 6.12.0 (Beta) build-عربي 1234567890" }
        assertTrue(d, serverDetail.matches(d))
        assertEquals("j=1,b=0,p=0", RideAppsReport.detail(setOf("jeeny"), emptySet()) { "" })
    }
}
