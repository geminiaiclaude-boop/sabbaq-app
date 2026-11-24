package app.sabbaq.admin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Owner, 2026-11-17: «عند بحث بمعرفة الدعم او السايق الإدارة لا تعرف السايق لوحة الإدارة تعرض فقط سطر عام». The
 * diagnosis names the driver (0093) and, without telemetry, says where that driver stopped instead of a general line.
 */
class DiagnosisNamesTheDriverTest {
    private fun diagnose(text: String) = AdminDiagnostics.from(Json.parseToJsonElement(text) as JsonObject)
    private val driver = """"driver":{"id":"93000000-0000-0000-0000-000000000002","name":"سالم","phone":"+966500000093","status":"active",
        "plan":"trial","journey":{"step":"a11y_off","checks":{"no_report":true,"no_disclosure":true,"a11y_off":false}}}"""

    @Test fun the_driver_is_named_with_where_they_stopped() {
        val d = diagnose("""{"driver_has_telemetry":false,$driver,"events":[],"funnel":[]}""")
        assertEquals("سالم", d.driver?.name)
        assertEquals("a11y_off", d.driver?.journey?.step)
        assertTrue(d.cause, d.cause.startsWith("سالم متوقف عند: ") && StuckDrivers.stepLabel("a11y_off") in d.cause)
        assertEquals(StuckDrivers.advice("a11y_off"), d.advice)
    }

    @Test fun a_support_id_no_device_sent_is_named_as_such() {
        val d = diagnose("""{"correlation_id":"0123456789abcdef0123456789abcdef","driver":null,"device_seen":null,"events":[],"funnel":[]}""")
        assertTrue(d.cause, "لا يخص أي جهاز" in d.cause)
    }

    @Test fun telemetry_still_decides_when_there_is_some_and_an_old_server_keeps_its_line() {
        val withEvents = diagnose("""{$driver,"device_seen":"2026-11-17T10:00:00Z","events":[{"stage":"GATE_BLOCKED","reason_code":"service_paused","occurred_at":"2026-11-17T10:00:00Z"}],
            "funnel":[{"stage":"GATE_BLOCKED","reason_code":"service_paused","count":3}]}""")
        assertEquals("المتابعة متوقفة في سبّاق", withEvents.cause)
        assertEquals("سالم", withEvents.driver?.name)
        val old = diagnose("""{"driver_has_telemetry":false,"events":[],"funnel":[]}""")
        assertEquals("لا توجد بيانات تشخيص من جهاز هذا المستخدم", old.cause)
    }

    @Test fun the_page_shows_the_driver_first_with_their_page() {
        val page = File("src/main/java/app/sabbaq/ui/admin/AdminTelemetrySection.kt").readText()
        assertTrue("DiagnosedDriverCard(d, result, open)" in page)
        assertTrue("AdminTelemetrySection(session, consume, open)" in File("src/main/java/app/sabbaq/ui/admin/AdminPanel.kt").readText())
        assertTrue("AdminRequest.OpenDriver(d.id)" in File("src/main/java/app/sabbaq/ui/admin/AdminDriverTools.kt").readText())
    }
}
