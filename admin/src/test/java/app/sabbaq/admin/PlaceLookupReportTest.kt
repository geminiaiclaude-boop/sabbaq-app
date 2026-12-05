package app.sabbaq.admin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** «مكان الوجهة على الجوال» (0119): the shares and the lookup time read from the server's sums. */
class PlaceLookupReportTest {
    private fun parse(s: String) = PlaceLookupReport.parse(Json.parseToJsonElement(s) as JsonObject)

    @Test fun shares_are_of_the_new_addresses_and_time_of_the_lookups() {
        val r = parse("""{"ok":true,"days":7,"drivers":2,"total":{"ex":11,"fz":1,"cd":1,"no":7,"t1":40,"t5":6,"t20":1,"tx":3},
            "cities":[{"city":"riyadh","drivers":1,"ex":10,"fz":1,"cd":1,"no":2,"t1":38,"t5":4,"t20":1,"tx":0},
                      {"city":"unknown","drivers":1,"ex":1,"fz":0,"cd":0,"no":5,"t1":2,"t5":2,"t20":0,"tx":3}]}""")
        assertEquals(20, r.total.addresses)
        assertEquals("exact and code are firm", 60, r.total.firmPct)
        assertEquals(35, r.total.nonePct)
        assertEquals(92, r.total.fastPct)
        assertEquals(2, r.cities.size)
        assertTrue(PlaceLookupReport.cityLabel("unknown") != "unknown")
        assertEquals("riyadh", PlaceLookupReport.cityLabel("riyadh"))
    }

    @Test fun nothing_measured_never_divides_by_zero_and_a_refusal_is_a_failure() {
        val r = parse("""{"ok":true,"days":7,"drivers":0,"total":{},"cities":[]}""")
        assertEquals(0, r.total.firmPct + r.total.fastPct + r.total.nonePct)
        assertThrows(IllegalStateException::class.java) { parse("""{"ok":false}""") }
    }

    // The phone's words and the server's patterns name the same fields.
    @Test fun the_server_reads_every_word_the_phone_sends() {
        val sql = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
            .map { java.io.File(it, "supabase/migrations/0119_place_lookup_report.sql") }.first { it.isFile }.readText()
        listOf("ex", "fz", "cd", "no", "t1", "t5", "t20", "tx").forEach { assertTrue(it, "(?:^|,)$it=" in sql) }
        assertTrue("'place_lookup'" in sql)
    }
}
