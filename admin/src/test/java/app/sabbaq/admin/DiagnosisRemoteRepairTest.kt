package app.sabbaq.admin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Review admin #33, #40: a reading failure prescribed an app update (against AGENTS.md rule 11: a screen profile
 * published in shadow fixes it remotely) and every cause said «جيني» whatever the ride app.
 */
class DiagnosisRemoteRepairTest {
    private val json = Json { ignoreUnknownKeys = true }
    private fun diagnose(funnel: String, events: String) =
        AdminDiagnostics.from(json.parseToJsonElement("""{"driver_has_telemetry":true,"funnel":[$funnel],"events":[$events]}""") as JsonObject)
    private fun row(stage: String, count: Int, reason: String? = null) =
        """{"stage":"$stage","count":$count,"reason_code":${reason?.let { "\"$it\"" } ?: "null"}}"""

    @Test fun an_offer_not_parsed_is_a_remote_repair_named_for_its_ride_app() {
        val events = """{"stage":"OFFER_NOT_PARSED","reason_code":"no_minutes","occurred_at":"2026-11-20T10:00:00Z","provider":"bolt","target_app_version":"5.12.0"}"""
        val d = diagnose(listOf(row("PACKAGE_SEEN", 9), row("OFFER_NOT_PARSED", 6, "no_minutes")).joinToString(","), events)
        assertEquals(AdminAction.REMOTE, d.action)
        assertTrue(d.advice, "إصلاح محرك سبّاق: bolt 5.12.0" in d.advice)
        assertFalse("no update is prescribed", "يلزم تحديث" in d.advice || "يلزم إصلاح في التطبيق" in d.advice)
        assertEquals("bolt", d.events.first().provider)
    }

    @Test fun a_crash_still_needs_an_update() {
        val events = """{"stage":"APP_CRASH","reason_code":"npe","occurred_at":"2026-11-20T10:00:00Z"}"""
        assertEquals(AdminAction.UPDATE, diagnose(row("APP_CRASH", 1, "npe"), events).action)
    }

    @Test fun the_timeline_names_the_events_ride_app() {
        val s = File("src/main/java/app/sabbaq/ui/admin/AdminTelemetrySection.kt").readText()
        assertFalse("\" · جيني \"" in s)
        assertTrue("AdminAction.REMOTE ->" in s)
    }
}
