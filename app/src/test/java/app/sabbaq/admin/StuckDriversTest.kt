package app.sabbaq.admin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Stuck drivers» (0086): every step the server names is said in words with what to tell the driver, in step order. */
class StuckDriversTest {
    @Test fun every_step_has_words_and_advice() {
        val sql = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.map { java.io.File(it, "supabase/migrations/0086_admin_stuck_drivers.sql") }
            .first { it.isFile }.readText()
        val steps = Regex("then '([a-z0-9_]+)'").findAll(sql).map { it.groupValues[1] }.toSet() + "no_accept"
        assertEquals(StuckDrivers.STEPS.toSet(), steps)
        for (s in StuckDrivers.STEPS) {
            assertTrue(s, StuckDrivers.stepLabel(s) != s)
            assertTrue(s, StuckDrivers.advice(s).isNotBlank())
        }
    }

    @Test fun the_list_is_read_and_counted_by_step() {
        val list = StuckDrivers.parse(Json.parseToJsonElement("""[
            {"id":"a","full_name":"أ","phone":"+966500000001","step":"a11y_off","created_at":"2026-11-12T10:00:00Z"},
            {"id":"b","full_name":null,"phone":null,"step":"no_report"},
            {"id":"c","step":"a11y_off"}]""") as JsonArray)
        assertEquals(3, list.size)
        assertEquals(listOf("no_report" to 1, "a11y_off" to 2), StuckDrivers.counts(list))
    }
}
