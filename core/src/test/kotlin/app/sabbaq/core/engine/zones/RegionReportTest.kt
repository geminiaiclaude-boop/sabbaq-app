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

    @Test fun says_what_reached_the_phone_of_its_city() {
        val files = RegionReport.CityFiles(names = 4392, districts = 180, map = true, ready = 1)
        val d = RegionReport.detail("makkah", 0, EngineConfig(), 4000, "SA", files)
        assertEquals("cc=sa,city=makkah,fix=0,in=0:0,ex=0:0,sh=0:0,pl=4000,nm=4392,ds=180,mp=1,rz=1", d)
        assertTrue(serverDetail.matches(d))
        val none = RegionReport.detail("makkah", 0, EngineConfig(), 4000, "SA", RegionReport.CityFiles(0, 0, false, 0))
        assertTrue(none, none.endsWith(",nm=0,ds=0,mp=0,rz=0"))
        assertTrue("an older caller sends the report as before", !RegionReport.detail("makkah", 0, EngineConfig(), 1).contains("nm="))
    }

    @Test fun every_field_at_its_largest_still_fits_the_server() {
        val big = RegionReport.CityFiles(Int.MAX_VALUE, Int.MAX_VALUE, true, Int.MAX_VALUE)
        val longest = "x".repeat(40)
        val d = RegionReport.detail(longest, Long.MAX_VALUE, EngineConfig(), Int.MAX_VALUE, "SA", big)
        assertTrue(d, serverDetail.matches(d))
        assertTrue("the zone state is never dropped for room", d.contains(",pl=9999999"))
        // Every Saudi city id is short: all the fields go, even at their largest.
        val makkah = RegionReport.detail("makkah", 99_999 * 60_000L, EngineConfig(), Int.MAX_VALUE, "SA", big)
        assertTrue(makkah, serverDetail.matches(makkah) && makkah.endsWith(",rz=999"))
    }

    @Test fun nothing_known_yet_still_fits() {
        val d = RegionReport.detail(null, null, EngineConfig(globalDestExcludeOptOut = true, destExcludeZonesJson = "{broken"), null)
        assertEquals("city=unknown,fix=none,in=0:0,ex=0:0,sh=0:0,pl=none", d)
        assertTrue(serverDetail.matches(RegionReport.detail("Al Khobar / الخبر", Long.MAX_VALUE, EngineConfig(), Int.MAX_VALUE)))
        assertTrue(RegionReport.detail(null, null, EngineConfig(), null, "SA").startsWith("cc=sa,city=unknown"))
        assertTrue("an odd network code is left out", RegionReport.detail(null, null, EngineConfig(), null, "s1a").startsWith("city="))
    }
}
