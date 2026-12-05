package app.sabbaq.admin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant

/**
 * Owner, 2026-11-17: «نظرة الاسطول ٢٤ ساعة حسن عرضها بكل مفهوم وانتاجي». It was the raw stage codes of every build and
 * each device's raw heartbeat («a11y=1,svc=1,act=1…»); it reads now as a verdict, states, the offers' way and reasons.
 */
class FleetOverviewTest {
    private fun overview(text: String) = AdminRepository.overviewFrom(Json.parseToJsonElement(text) as JsonObject)
    private val healthy = """{"response_ms":{"p50":110,"p90":300,"samples":40},
        "states":{"devices":10,"monitoring":7,"online":2,"offline":1,"a11y_off":0},
        "pipeline":{"offers":200,"read_misses":4,"matched":30,"rejected":170,"blocked":3,"taps":30,"confirmed":27,"unconfirmed":3,"drivers":8},
        "reasons":[{"stage":"REJECTED","reason_code":"failed_price","count":120,"devices":6}]}"""

    @Test fun the_verdict_comes_first_in_words() {
        val (line, tone) = FleetOverview.headline(overview(healthy))
        assertEquals(FleetOverview.Tone.GOOD, tone)
        assertTrue(line, "7 يراقب الآن" in line && "98%" in line && "90%" in line)
        val weak = overview(healthy.replace("\"read_misses\":4", "\"read_misses\":100"))
        assertEquals(FleetOverview.Tone.BAD, FleetOverview.headline(weak).second)
        val dark = overview(healthy.replace("\"a11y_off\":0", "\"a11y_off\":3"))
        assertTrue(FleetOverview.headline(dark).first.startsWith("3 من 10"))
    }

    @Test fun the_offers_way_says_what_each_number_means() {
        val steps = FleetOverview.steps(overview(healthy).pipeline!!)
        assertEquals(listOf("200", "30", "30", "27"), steps.map { it.value })
        assertTrue(steps[1].meaning, "170" in steps[1].meaning && "اختيارهم" in steps[1].meaning)
        assertTrue(steps[3].meaning, "90%" in steps[3].meaning)
    }

    @Test fun a_device_is_described_not_dumped() {
        val now = Instant.parse("2026-11-17T10:00:00Z")
        val watching = AdminDevice("abcdef0123456789abcdef0123456789", Instant.parse("2026-11-17T09:57:00Z"), "2.0.4", "a11y=1,svc=1,act=1,dis=1")
        assertEquals("يراقب الآن", FleetOverview.deviceState(watching, now))
        assertEquals("متصل، المتابعة متوقفة · خدمة الوصول مطفأة",
            FleetOverview.deviceState(watching.copy(lastHeartbeat = "a11y=0,svc=0,act=0"), now))
        assertEquals("غير متصل", FleetOverview.deviceState(watching.copy(lastSeen = Instant.parse("2026-11-17T08:00:00Z")), now))
        // 0207: the switch on with the licence ended (abdo hamid, 2026-12-03) is not monitoring, from an older server too.
        assertEquals("متصل، المتابعة متوقفة", FleetOverview.deviceState(watching.copy(lastHeartbeat = "a11y=1,svc=1,act=1,lic=0"), now))
        assertEquals("منذ 3 د", FleetOverview.ago(watching.lastSeen, now))
        assertEquals("منذ 2 س", FleetOverview.ago(Instant.parse("2026-11-17T08:00:00Z"), now))
    }

    @Test fun a_server_before_0093_still_loads() {
        val old = overview("""{"response_ms":{"p50":110,"p90":300,"samples":40},"funnel":[],"devices":[]}""")
        assertEquals(null, old.states); assertEquals(null, old.pipeline)
        assertEquals(FleetOverview.Tone.NONE, FleetOverview.headline(old).second)
    }

    @Test fun the_page_shows_states_and_diagnoses_a_tapped_device_without_raw_heartbeats() {
        val page = File("src/main/java/app/sabbaq/ui/admin/AdminTelemetrySection.kt").readText()
        assertTrue("FleetOverview.headline(result)" in page && "FleetOverview.steps(p)" in page)
        assertTrue("onDiagnose = { id -> supportId = id; search() }" in page)
        assertFalse("the raw heartbeat is not the device line", "device.lastHeartbeat ?:" in page)
    }
}
