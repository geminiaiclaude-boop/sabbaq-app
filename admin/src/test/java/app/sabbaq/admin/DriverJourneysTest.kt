package app.sabbaq.admin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** «رحلة السائق» (0118): the stages are counted from the list itself, as the card counts, and every number opens its drivers. */
class DriverJourneysTest {
    private fun parse(s: String) = DriverJourneys.parse(Json.parseToJsonElement(s) as JsonObject)

    private val report = parse("""{"ok":true,"scope":"new","days":30,"median_hours_to_accept":12.5,"drivers":[
        {"id":"a","full_name":"سالم","phone":"966500000001","created_at":"2026-11-20T10:00:00Z","status":"active",
         "access":true,"app_on":true,"disclosure":true,"a11y":false,"conditions":false,"monitoring":false,"saw_offer":false,"continuing":false,"step":"a11y_off"},
        {"id":"b","full_name":"Omar","phone":"966500000002","created_at":"2026-11-21T10:00:00Z","status":"active",
         "access":true,"app_on":true,"disclosure":true,"a11y":false,"step":"a11y_off",
         "contact_at":"2026-11-21T12:00:00Z","contact_channel":"whatsapp","contact_step":"a11y_off","contacts":1},
        {"id":"c","full_name":null,"created_at":"2026-11-19T10:00:00Z","status":"pending","access":false,"step":"no_report"},
        {"id":"d","full_name":"Ali","status":"active","access":true,"app_on":true,"disclosure":true,"a11y":true,"conditions":true,"monitoring":true,
         "saw_offer":true,"first_accept":"2026-11-20T00:00:00Z","continuing":true,"step":"ok"},
        {"id":"e","full_name":"Banned","status":"banned","access":true,"step":"no_report"},
        {"id":"f","full_name":"Gap","status":"active","access":true,"app_on":false,"monitoring":true,"step":"something_new"},
        {"full_name":"no id"}]}""")

    @Test fun the_answer_is_read_and_an_unknown_step_is_never_clear() {
        assertEquals(6, report.drivers.size)
        assertEquals(12.5, report.medianHoursToAccept!!, 1e-9)
        assertEquals("no_report", report.drivers.first { it.id == "f" }.step)
        assertEquals("whatsapp", report.drivers.first { it.id == "b" }.contactChannel)
        assertThrows(IllegalStateException::class.java) { parse("""{"ok":false,"error":"bad_scope"}""") }
    }

    @Test fun a_driver_reaches_a_stage_only_through_every_stage_before_it() {
        assertEquals("a11y", DriverJourneys.stoppedBefore(report.drivers.first { it.id == "a" }))
        assertEquals("access", DriverJourneys.stoppedBefore(report.drivers.first { it.id == "c" }))
        assertNull("accepting steadily: nothing missing", DriverJourneys.stoppedBefore(report.drivers.first { it.id == "d" }))
        assertEquals("a later stage without an earlier one does not count, as the card counts",
            "app_on", DriverJourneys.stoppedBefore(report.drivers.first { it.id == "f" }))
    }

    @Test fun each_stage_counts_who_reached_it_and_who_stopped_right_before_it() {
        val stages = DriverJourneys.stages(report.drivers)
        assertEquals(DriverJourneys.STAGES, stages.map { it.stage })
        assertEquals(listOf(6, 5, 3, 3, 1, 1, 1, 1, 1, 1), stages.map { it.reached })
        assertEquals(listOf(0, 1, 2, 0, 2, 0, 0, 0, 0, 0), stages.map { it.stoppedBefore })
        stages.zipWithNext().forEach { (a, b) -> assertEquals("reached = next reached + stopped before next", a.reached, b.reached + b.stoppedBefore) }
        assertEquals(50, stages[2].reachedPct)
        assertEquals("a tie names the earlier stage", "app_on", DriverJourneys.biggestStop(report.drivers)?.stage)
        assertNull(DriverJourneys.biggestStop(emptyList()))
        assertTrue(DriverJourneys.stages(emptyList()).all { it.reachedPct == 0 && it.reached == 0 })
    }

    @Test fun every_number_opens_its_drivers() {
        DriverJourneys.stages(report.drivers).drop(1).forEach { s ->
            assertEquals(s.stage, s.stoppedBefore, DriverJourneys.filter(report.drivers, s.stage, "").size)
        }
        assertFalse("those accepting steadily are not in «not complete»", DriverJourneys.filter(report.drivers, null, "").any { it.id == "d" })
        assertEquals(listOf("b", "a"), DriverJourneys.filter(report.drivers, "a11y", "").map { it.id })
        assertEquals(listOf("b"), DriverJourneys.filter(report.drivers, null, "omar").map { it.id })
        assertEquals("a local number finds the international one", listOf("b"), DriverJourneys.filter(report.drivers, null, "0500000002").map { it.id })
        assertEquals(emptyList<String>(), DriverJourneys.filter(report.drivers, null, "05").map { it.id })
    }

    @Test fun guidance_goes_by_the_step_in_the_way_and_never_to_a_banned_account() {
        val groups = DriverJourneys.guideGroups(report.drivers)
        assertEquals(listOf("no_report", "a11y_off"), groups.map { it.first })
        assertEquals(listOf("c", "f"), groups.first().second.map { it.id })
        assertFalse(groups.flatMap { it.second }.any { it.id == "e" || it.id == "d" })
        StuckDrivers.STEPS.forEach { s ->
            assertTrue(s, DriverJourneys.guideAction(s) in AdminRepository.notificationActions().keys)
            assertTrue(s, StuckDrivers.guidance(s).length in 2..500)
        }
        assertTrue(DriverJourneys.guideTitle().length in 2..80)
    }

    @Test fun every_stage_is_said_in_words_with_what_to_do() {
        DriverJourneys.STAGES.forEach { assertTrue(it, DriverJourneys.stageLabel(it) != it) }
        DriverJourneys.STAGES.drop(1).forEach { assertTrue(it, DriverJourneys.stageHint(it).isNotBlank()) }
    }

    // The stages and the server: the page reads every flag the server answers, and the card's six stages keep its rules.
    @Test fun the_page_reads_every_stage_the_server_sends() {
        val sql = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
            .map { java.io.File(it, "supabase/migrations/0118_driver_journey_page.sql") }.first { it.isFile }.readText()
        listOf("access", "app_on", "disclosure", "a11y", "conditions", "monitoring", "saw_offer", "first_accept", "continuing", "step").forEach {
            assertTrue(it, "'$it'," in sql)
        }
    }
}
