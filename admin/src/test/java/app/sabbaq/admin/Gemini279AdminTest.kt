package app.sabbaq.admin

import app.sabbaq.support.SupportDelivery
import app.sabbaq.support.SupportMessage
import app.sabbaq.support.SupportSender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Gemini's unified review (279 items), the administration app. */
class Gemini279AdminTest {
    private val repo = File("..").canonicalFile
    private fun src(path: String) = File(repo, path).readText()

    /** #29 (audit 23 C-04): the driver's read mark is read and shown by the administration alone. */
    @Test fun n29_the_drivers_read_mark_is_the_administrations() {
        assertEquals(5_000L, AdminSupportRead.at("1970-01-01T00:00:05Z"))
        assertNull(AdminSupportRead.at("yesterday"))
        assertNull(AdminSupportRead.at(null))
        assertTrue(AdminSupportRead.readByDriver(SupportMessage("a", SupportSender.ADMIN, "x", 4_000), 5_000))
        assertFalse(AdminSupportRead.readByDriver(SupportMessage("b", SupportSender.ADMIN, "x", 6_000), 5_000))
        assertFalse("a driver's message is never «read by the driver»",
            AdminSupportRead.readByDriver(SupportMessage("c", SupportSender.DRIVER, "x", 1_000), 5_000))
        assertFalse(AdminSupportRead.readByDriver(SupportMessage("d", SupportSender.ADMIN, "x", 1_000, SupportDelivery.SENDING), 5_000))
        assertFalse(AdminSupportRead.readByDriver(SupportMessage("e", SupportSender.ADMIN, "x", 1_000), null))
        val shared = src("client/src/main/java/app/sabbaq/support/SupportConversation.kt")
        assertFalse(shared.contains("driver_read_at") || shared.contains("driverReadAt"))
    }
}

/** #35 (0178): the timing card shows the tap's whole time from the ride app's event, and nothing for builds without it. */
class Gemini279TimingE2eTest {
    private fun report(extra: String) = TimingReport.parse(kotlinx.serialization.json.Json.parseToJsonElement(
        """{"days":7,"apps":[{"provider":"jeeny","taps":40,"drivers":3,"tap_p50":250,"tap_p90":880$extra}]}""") as kotlinx.serialization.json.JsonObject)

    @Test fun n35_the_event_to_tap_line() {
        val with = report(",\"e2e_taps\":30,\"e2e_p50\":270,\"e2e_p90\":910").apps.single()
        assertEquals(30L, with.e2eTaps)
        assertTrue(TimingReport.rows(with).any { it.second.contains("270") && it.second.contains("910") })
        val without = report("").apps.single()
        assertEquals(0L, without.e2eTaps)
        assertEquals(TimingReport.rows(without).size + 1, TimingReport.rows(with).size)
    }
}
