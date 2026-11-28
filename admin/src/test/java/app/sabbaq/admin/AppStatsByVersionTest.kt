package app.sabbaq.admin

import app.sabbaq.admin.AppStats.Health
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Efficiency per Sabbaq build (0080; owner, 2026-11-12: one read rate for every build was not accurate): the headline
 * counts the builds that run, each build has its line, and a build the forced update stopped never sets the verdict.
 */
class AppStatsByVersionTest {
    private val json = """{"days":7,
        "current":{"devices":12,"offers":400,"taps":60,"confirmed":40,"read_misses":1700},
        "previous":{"devices":9,"offers":150},
        "by_version":[
          {"app_version":"2.0.3-20261111.1324","code":3609444,"running":true,"devices":5,"offers":380,"read_misses":20,"taps":21,"confirmed":17,"tap_p50":94},
          {"app_version":"2.0.3-20261104.1518","code":3599478,"running":false,"devices":7,"offers":20,"read_misses":1680,"taps":39,"confirmed":23}],
        "members":{"new":0,"new_before":0}}"""

    @Test fun the_headline_counts_the_running_builds_only() {
        val m = AppStats.measures(AppStats.parse(Json.parseToJsonElement(json) as JsonObject)).associateBy { it.name }
        val read = m.getValue("نسبة قراءة الطلبات (النسخ العاملة)")
        assertEquals("95%", read.value)            // 380 of 400, not 400 of 2100 (19%) with the stopped build
        assertEquals(Health.GOOD, read.health)
        assertEquals("80% (59–93%)", m.getValue("نسبة القبول المؤكد (النسخ العاملة)").value)
    }

    @Test fun each_build_has_its_line_and_a_stopped_one_is_named() {
        val m = AppStats.measures(AppStats.parse(Json.parseToJsonElement(json) as JsonObject))
        val running = m.first { it.name == "النسخة 2.0.3-20261111.1324" }
        assertEquals("قراءة 95% · قبول 80% (59–93%)", running.value)
        val stopped = m.first { it.name.startsWith("النسخة 2.0.3-20261104.1518") }
        assertTrue(stopped.name.contains("أوقفها التحديث الإجباري"))
        assertEquals(Health.NO_DATA, stopped.health)
    }
}
