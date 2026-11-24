package app.sabbaq.admin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The whole administration separates Sabbaq builds (0081; owner, 2026-11-12): a ride app's confirm rate and the fleet's
 * tap time come from the builds that run, and every build, the stopped one marked, has its own row.
 */
class AdminRunningBuildsTest {
    private fun obj(s: String) = Json.parseToJsonElement(s) as JsonObject

    private val rideApps = """{"days":7,"reporting":3,"active":3,"multi":0,"apps":[
        {"provider":"jeeny","installed":3,"unreadable":0,"installed_paying":1,"seeing_offers":3,"seeing_paying":1,"offers":900,
         "taps":40,"confirmed":20,"taps_running":20,"confirmed_running":18,"versions":[],
         "builds":[{"app_version":"2.0.3-20261111.1324","running":true,"taps":20,"confirmed":18},
                   {"app_version":"2.0.3-20261104.1518","running":false,"taps":20,"confirmed":2}]}]}"""

    @Test fun a_stopped_build_does_not_make_a_ride_app_look_broken() {
        val jeeny = RideAppStats.parse(obj(rideApps)).apps.single()
        assertEquals(90, RideAppStats.confirmRate(jeeny))        // 18 of 20, not 20 of 40 (50%) with the stopped build
        assertEquals("18/20 (90%)", RideAppStats.confirmedValue(jeeny))
        assertTrue("النسخ العاملة" in RideAppStats.confirmedLabel(jeeny))
        assertTrue("انتبه" !in RideAppStats.focus(RideAppStats.parse(obj(rideApps))))
        val stopped = jeeny.builds.single { !it.running }
        assertTrue("أوقفها التحديث الإجباري" in RideAppStats.buildLabel(stopped))
        assertEquals("قبول مؤكد 2/20 (10%)", RideAppStats.buildValue(stopped))
    }

    @Test fun an_older_server_keeps_the_old_total() {
        val old = RideAppStats.parse(obj(rideApps.replace("\"taps_running\":20,\"confirmed_running\":18,", ""))).apps.single()
        assertEquals(50, RideAppStats.confirmRate(old))
        assertEquals("القبول المؤكد", RideAppStats.confirmedLabel(old))
    }

    @Test fun the_fleet_overview_lists_each_build() {
        val o = AdminRepository.overviewFrom(obj("""{"response_ms":{"p50":110,"p90":240,"samples":30},"funnel":[],"devices":[],
            "by_version":[{"app_version":"2.0.3-20261111.1324","running":true,"devices":4,"p50":110,"p90":240,"samples":30},
                          {"app_version":"2.0.3-20261104.1518","running":false,"devices":2,"p50":900,"p90":1600,"samples":9}]}"""))
        assertEquals(240L, o.p90Ms)
        assertEquals(listOf(true, false), o.byVersion.map { it.running })
        assertEquals(1600L, o.byVersion[1].p90Ms)
        assertTrue(AdminRepository.overviewFrom(obj("""{"response_ms":{},"funnel":[],"devices":[]}""")).byVersion.isEmpty())
    }
}
