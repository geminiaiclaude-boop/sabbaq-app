package app.sabbaq.admin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The waits card reads admin_timing_report (0110) as the server writes it, and says when nothing is measured yet. */
class TimingReportTest {
    private val body = """{"days":7,"in_force":{"price_hold_ms":120,"bolt_price_hold_ms":150,"destination_hold_ms":250},"autotune":true,
        "apps":[{"provider":"jeeny","taps":60,"drivers":3,"price_waits":60,"price_arrivals":60,"price_p50":44.5,"price_p90":56,"price_p95":57.55,
        "destination_waits":0,"destination_arrivals":0,"destination_p50":null,"destination_p90":null,"destination_p95":null,
        "zone_waits":0,"reread_waits":0,"read_p50":20,"read_p90":20,"reads_p90":2,"smart_delay_taps":0,"tap_p50":150,"tap_p90":150,
        "price_hold_ms":120,"destination_hold_ms":250,"price_hold_tuned":80,"destination_hold_tuned":null}]}"""

    @Test fun the_server_answer_is_read_field_by_field() {
        val r = TimingReport.parse(Json.parseToJsonElement(body) as JsonObject)
        val a = r.apps.single()
        assertEquals(7, r.days)
        assertTrue(r.autotune)
        assertEquals(listOf(60L, 3L, 60L, 60L), listOf(a.taps, a.drivers, a.priceWaits, a.priceArrivals))
        assertEquals(57.55, a.priceP95!!, 0.001)
        assertEquals(120L, a.priceHoldMs)
        assertEquals(80L, a.priceHoldTuned)
        assertEquals(null, a.destinationHoldTuned)
    }

    @Test fun every_wait_has_its_row_and_the_tuned_value_shows_where_measured() {
        val a = TimingReport.parse(Json.parseToJsonElement(body) as JsonObject).apps.single()
        val rows = TimingReport.rows(a)
        assertTrue(rows.any { (_, v) -> "120" in v })
        assertTrue("the tuned fare wait", rows.any { (_, v) -> "80" in v })
        assertEquals("two readiness rows and the reads row, and no arrival row for a destination never waited for", 11, rows.size)
        assertTrue(rows.none { (k, _) -> k == "متى ظهرت الوجهة" })
    }

    @Test fun an_empty_report_says_the_new_build_sends_the_numbers() {
        val r = TimingReport.parse(Json.parseToJsonElement("""{"days":7,"apps":[],"autotune":true}""") as JsonObject)
        assertTrue(r.apps.isEmpty())
        assertTrue(TimingReport.note(r).isNotBlank())
        assertTrue(TimingReport.note(r) != TimingReport.note(r.copy(apps = listOf(TimingReport.parse(Json.parseToJsonElement(body) as JsonObject).apps.single()))))
    }
}
