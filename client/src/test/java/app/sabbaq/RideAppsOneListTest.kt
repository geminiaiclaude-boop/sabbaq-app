package app.sabbaq

import app.sabbaq.core.RideAppsReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Audit 06 P-06: the ride apps are one list. The server's private.ride_apps() (0142), the engine-autoheal function's
 * RIDE_APPS and the phone's providers name the same apps, and every server function's own list is held equal to
 * private.ride_apps() by supabase/tests/ride_apps_one_list_test.sql.
 */
class RideAppsOneListTest {
    private val words = Regex("""'([a-z0-9_]+)'|"([a-z0-9_]+)"""")
    private fun names(text: String) = words.findAll(text).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toList()

    @Test fun server_edge_and_phone_name_the_same_ride_apps() {
        val sql = File("../supabase/migrations/0142_audit_open_items.sql").readText()
        val server = names(Regex("""private\.ride_apps\(\)[^$]*\$\$ select array\[([^\]]+)]""").find(sql)!!.groupValues[1])
        val edge = File("../supabase/functions/engine-autoheal/index.ts").readText()
        assertEquals(server, RideAppsReport.PROVIDERS.map { it.first })
        // Gemini 279 #44: the Edge function keeps no copy; it checks the shape and the database decides the names.
        assertFalse("RIDE_APPS" in edge || "jeeny|bolt|petra" in edge || "\"jeeny\"" in edge)
        assertTrue("PROVIDER_SHAPE.test(provider)" in edge)
        // No live server function writes the list out: each reads private.ride_apps() (0180).
        val once = File("../supabase/migrations/0180_ride_apps_once.sql").readText()
        assertTrue(once.contains("= any (private.ride_apps())") && once.contains("p_provider <> all (private.ride_apps())"))
        assertTrue("\\ir ride_apps_one_list_test.sql" in File("../supabase/tests/device_transfer_test.sql").readText())
    }
}
