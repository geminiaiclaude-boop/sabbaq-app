package app.sabbaq.core.engine.zones

import app.sabbaq.core.engine.EngineConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The driver's city and zone state for support (DEVICE_INFO region): no coordinates, and it fits the server's detail rule. */
class RegionReportTest {
    private val serverDetail = Regex("^[a-z0-9_.:=,-]{1,96}$")
    private val square = """{"name":"x","active":true,"points":[[24.68,46.67],[24.68,46.69],[24.70,46.69],[24.70,46.67]]}"""

    @Test fun counts_zones_and_says_what_is_on() {
        val cfg = EngineConfig(destExcludeZonesEnabled = true, destExcludeZonesJson = "[$square,$square]",
            destZonesJson = "[$square]", globalDestExcludeZonesJson = "[$square,$square,$square]", governmentZonesEnabled = true)
        val d = RegionReport.detail("riyadh", 12 * 60_000L + 5, cfg, 1500)
        assertEquals("city=riyadh,fix=12,in=1:0,ex=2:1,sh=3:1,pl=1500", d)
        assertTrue(serverDetail.matches(d))
        assertTrue("the ready zones are off by default", RegionReport.detail("riyadh", 0, cfg.copy(governmentZonesEnabled = false), 1).contains("sh=3:0"))
    }

    @Test fun nothing_known_yet_still_fits() {
        val d = RegionReport.detail(null, null, EngineConfig(globalDestExcludeOptOut = true, destExcludeZonesJson = "{broken"), null)
        assertEquals("city=unknown,fix=none,in=0:0,ex=0:0,sh=0:0,pl=none", d)
        assertTrue(serverDetail.matches(RegionReport.detail("Al Khobar / الخبر", Long.MAX_VALUE, EngineConfig(), Int.MAX_VALUE)))
        assertTrue(RegionReport.detail(null, null, EngineConfig(), null, "SA").startsWith("cc=sa,city=unknown"))
        assertTrue("an odd network code is left out", RegionReport.detail(null, null, EngineConfig(), null, "s1a").startsWith("city="))
    }
}
