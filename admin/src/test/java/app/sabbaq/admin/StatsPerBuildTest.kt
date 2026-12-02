package app.sabbaq.admin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Owner, 2026-11-17: «في صفحة الإحصائيات اضف تبويبات للنسخ سباق لا تخلط بين إحصائيات النسخ». A build's tab counts that
 * build alone (0093); the fleet's tab adds no two builds together.
 */
class StatsPerBuildTest {
    private fun obj(text: String) = Json.parseToJsonElement(text) as JsonObject
    private val builds = """"builds":[{"app_version":"2.0.4-20261117.1000","running":true,"devices":3},
        {"app_version":"2.0.3-20261104.1518","running":false,"devices":1}]"""

    @Test fun a_build_tab_is_that_build_alone_with_no_borrowed_period_before() {
        val s = AppStats.parse(obj("""{"days":7,"version":"2.0.4-20261117.1000",$builds,
            "current":{"devices":3,"offers":100,"read_misses":2,"taps":10,"confirmed":9,"tap_p50":120},"previous":null,
            "members":{"new":5},"login_failures":{"current":4}}"""))
        assertEquals("2.0.4-20261117.1000", s.version)
        assertFalse(s.hasPrevious)
        val m = AppStats.measures(s).associateBy { it.name }
        assertEquals("98%", m.getValue("نسبة قراءة الطلبات").value)
        assertEquals("90% (59–99%)", m.getValue("نسبة القبول المؤكد").value)
        assertTrue("no «before» from other builds or a false zero", AppStats.measures(s).all { it.before == null })
        assertFalse("sign-ins carry no build", "فشل الدخول" in m)
        assertFalse("members carry no build", "أعضاء جدد" in m)
    }

    @Test fun the_fleet_tab_never_adds_builds_together() {
        val s = AppStats.parse(obj("""{"days":7,"version":null,$builds,
            "current":{"devices":4,"offers":105,"read_misses":52,"taps":14,"confirmed":9,"tap_p50":300},"previous":{"devices":1},
            "by_version":[{"app_version":"2.0.4-20261117.1000","running":true,"devices":3,"offers":100,"read_misses":2,"taps":10,"confirmed":9},
                          {"app_version":"2.0.3-20261104.1518","running":false,"devices":1,"offers":5,"read_misses":50,"taps":4,"confirmed":0}],
            "members":{"new":5},"login_failures":{"current":1}}"""))
        val names = AppStats.measures(s).map { it.name }
        listOf("نسبة قراءة الطلبات", "نسبة القبول المؤكد", "سرعة النقر (الوسيط)", "الأعطال", "طلبات رآها سبّاق").forEach {
            assertFalse("a rate of every build together: $it", names.any { n -> n.startsWith(it) })
        }
        assertTrue(names.any { it.startsWith("النسخة 2.0.4-20261117.1000") })
        assertTrue(names.any { it.startsWith("النسخة 2.0.3-20261104.1518") && "أوقفها" in it })
        assertTrue("فشل الدخول" in names && "أعضاء جدد" in names)
    }

    @Test fun a_server_before_0093_still_shows_everything() {
        val s = AppStats.parse(obj("""{"days":7,"current":{"offers":10,"taps":2,"confirmed":2},"previous":{"offers":8}}"""))
        assertTrue(s.builds.isEmpty() && s.version == null && s.hasPrevious)
        assertTrue(AppStats.measures(s).any { it.name == "نسبة قراءة الطلبات" })
    }

    @Test fun the_tab_follows_the_builds_of_the_period() {
        val list = listOf(StatsBuild("b2", true, 3), StatsBuild("b1", false, 1))
        assertEquals("the newest running build first", "b2", StatsTabs.next("", list))
        assertEquals("b1", StatsTabs.next("b1", list))
        assertEquals("a build gone from the period", "b2", StatsTabs.next("b0", list))
        assertEquals(StatsTabs.FLEET, StatsTabs.next(StatsTabs.FLEET, list))
        assertEquals("a server without builds", StatsTabs.FLEET, StatsTabs.next("", emptyList()))
        assertNull(StatsTabs.asked("")); assertNull(StatsTabs.asked(StatsTabs.FLEET)); assertEquals("b1", StatsTabs.asked("b1"))
    }

    @Test fun a_build_s_ride_apps_rate_is_its_own_taps_even_when_stopped() {
        val text = """{"days":7,"version":"2.0.3-20261104.1518","apps":[{"provider":"jeeny","taps":4,"confirmed":2,"taps_running":0,"confirmed_running":0}]}"""
        val jeeny = RideAppStats.parse(obj(text)).apps.single()
        assertEquals(4L, RideAppStats.taps(jeeny))
        val fleet = RideAppStats.parse(obj(text.replace("\"version\":\"2.0.3-20261104.1518\",", ""))).apps.single()
        assertEquals("the fleet's rate stays the running builds'", 0L, RideAppStats.taps(fleet))
    }

    @Test fun the_page_asks_for_the_tab_s_build_and_shows_only_its_answer() {
        val page = File("src/main/java/app/sabbaq/ui/admin/AdminStatsSection.kt").readText()
        // The tab's load lives in AdminStatsState (Gemini 279 #211); the page hands it the server's read.
        assertTrue("{ d, v -> AdminRepository.appStats(d, v) }" in page)
        assertTrue("readStats(days, asked)" in File("src/main/java/app/sabbaq/ui/admin/AdminScreenStates.kt").readText())
        assertTrue("AdminRepository.rideAppStats(days, asked)" in page)
        assertTrue("stats?.takeIf { it.version == asked }" in page)
        assertTrue("admin-stats-fleet" in page)
        val migration = File("../supabase/migrations/0093_stats_per_build.sql").readText()
        assertTrue("p_version text default null" in migration && "'builds'" in migration)
    }
}
