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
        val edgeApps = names(Regex("""export const RIDE_APPS = \[([^\]]+)]""").find(edge)!!.groupValues[1])
        assertEquals(server, edgeApps)
        assertEquals(server, RideAppsReport.PROVIDERS.map { it.first })
        // The Edge function checks the provider against that list, not a pattern of its own.
        assertTrue("(RIDE_APPS as readonly string[]).includes(provider)" in edge)
        assertFalse("jeeny|bolt|petra" in edge)
        assertTrue("\\ir ride_apps_one_list_test.sql" in File("../supabase/tests/device_transfer_test.sql").readText())
    }
}
