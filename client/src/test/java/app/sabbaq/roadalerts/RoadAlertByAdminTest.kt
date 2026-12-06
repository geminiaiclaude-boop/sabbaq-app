package app.sabbaq.roadalerts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The administration's road alert (0219) is read as such; a server before it sends nothing and the alert is a driver's. */
class RoadAlertByAdminTest {
    private fun row(extra: String) = """{"id":"a1","category":"checkpoint","lat":24.7,"lng":46.6,"place_name":"King Fahd Rd","note":null,
        "still_there_count":0,"gone_count":0,"status":"active","created_at":"2026-12-06T10:00:00Z","expires_at":"2026-12-06T13:00:00Z",
        "mine":false,"my_vote":null$extra}"""

    @Test fun the_administrations_alert_is_marked() {
        val list = RoadAlerts.parse("[" + row(",\"by_admin\":true") + "]")
        assertEquals(1, list.size)
        assertTrue(list[0].byAdmin)
        assertFalse(list[0].mine)
    }

    @Test fun an_older_server_sends_a_drivers_alert() {
        assertFalse(RoadAlerts.parse("[" + row("") + "]").single().byAdmin)
        assertFalse(RoadAlerts.parse("[" + row(",\"by_admin\":false") + "]").single().byAdmin)
    }
}
