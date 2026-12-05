package app.sabbaq.admin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Owner, 2026-11-16: the driver's page says where the driver stopped and what is left, with the way on for WhatsApp;
 * every expired subscription renews at once; and an announcement can go to one driver.
 */
class DriverJourneyTest {
    private fun obj(text: String) = Json.parseToJsonElement(text) as JsonObject

    @Test fun the_journey_reads_each_step_and_what_is_left() {
        val j = StuckDrivers.journey(obj("""{"step":"a11y_off","last_seen":"2026-11-16T10:00:00+00:00","checks":{"no_report":true,
            "no_disclosure":true,"a11y_off":false,"no_access":true,"no_conditions":true,"not_started":false,"stopped":false,
            "no_offers":false,"no_accept":false}}"""))!!
        assertEquals("a11y_off", j.step)
        assertEquals(listOf("a11y_off", "not_started", "stopped", "no_offers", "no_accept"), j.remaining)
        assertTrue(j.done["no_disclosure"] == true)
        assertNull("no answer for an unknown driver", StuckDrivers.journey(null))
        assertNull(StuckDrivers.journey(obj("""{"step":"ok"}""")))
    }

    @Test fun every_step_is_said_in_words_with_the_way_on_for_the_driver() {
        StuckDrivers.STEPS.forEach { step ->
            assertNotEquals(step, StuckDrivers.doneLabel(step))
            val message = StuckDrivers.driverMessage(step, "سالم")
            assertTrue(message, "سالم" in message)
            assertNotEquals("each step has its own way on: $step", StuckDrivers.driverMessage("unknown", "سالم"), message)
        }
    }

    @Test fun the_driver_page_and_the_list_carry_the_three_tools() {
        val page = File("src/main/java/app/sabbaq/ui/admin/AdminDriversSection.kt").readText()
        assertTrue("DriverJourneyCard(session, driverId, r.name, r.phone, reload, prefetch?.journey)" in page)
        assertTrue("DriverAnnouncementCard(session, driverId, r.name)" in page)
        assertTrue("RenewExpiredDialog(" in page)
        assertTrue(app.sabbaq.ui.admin.AdminAnnouncements.audienceLabel("driver") in setOf("سائق واحد", "One driver"))
        val migration = File("../supabase/migrations/0092_driver_journey_renew_targeted.sql").readText()
        listOf("admin_driver_journey", "admin_renew_expired", "admin_announce_to_driver").forEach { fn ->
            assertTrue(fn, "function public.$fn" in migration)
        }
    }
}
