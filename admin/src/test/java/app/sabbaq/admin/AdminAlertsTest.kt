package app.sabbaq.admin

import app.sabbaq.ui.admin.HomeTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** 0208: the administration's notices — the server's list, each opening its place, kept whatever the phone did. */
class AdminAlertsTest {
    private val body = """{"items":[
        {"id":"a1","title":"نسخة تطبيق رحلات تحتاج إصلاحًا","body":"jeeny 24.1.1","kind":"warning","target":"autoheal",
         "category":"autoheal","read":false,"created_at":"2026-12-03 10:00:00.123+00"},
        {"id":"a2","title":"مهمة مجدولة متوقفة: cron_watch","body":"x","kind":"warning","target":"system","category":"system",
         "read":true,"created_at":"2026-12-03T09:00:00Z"},
        {"id":"a3","title":"ملاحظة","body":"x","kind":"info","target":null,"category":"something","read":false,"created_at":null}],
        "unread":{"autoheal":1,"other":1,"all":2},"has_more":true}"""

    @Test fun parses_the_servers_page() {
        val page = AdminAlerts.parse(body)
        assertEquals(listOf("a1", "a2", "a3"), page.items.map { it.id })
        assertEquals(Instant.parse("2026-12-03T10:00:00.123Z"), page.items[0].createdAt)
        assertFalse(page.items[0].read)
        assertEquals("an unknown kind is «other»", "other", page.items[2].category)
        assertEquals(2, page.unread["all"])
        assertTrue(page.hasMore)
    }

    @Test fun each_notice_opens_its_place() {
        val page = AdminAlerts.parse(body)
        assertEquals(HomeTarget.StatsCard(AdminDeepLink.STATS_AUTOHEAL), AdminDeepLink.targetFor(AdminAlerts.destination(page.items[0])))
        assertEquals(HomeTarget.StatsCard(AdminDeepLink.STATS_SERVER), AdminDeepLink.targetFor(AdminAlerts.destination(page.items[1])))
        assertNull("a notice of no place opens the notices page", AdminDeepLink.targetFor(AdminAlerts.destination(page.items[2])))
        // A named target with its details still opens the card (autoheal:bolt:6.1).
        assertEquals("autoheal", AdminAlerts.destination(page.items[0].copy(target = "autoheal:bolt:6.1")))
    }

    @Test fun an_older_server_names_the_place_by_the_title() {
        val noTarget = AdminAlerts.parse(body).items[0].copy(target = null)
        assertEquals("autoheal", AdminAlerts.destination(noTarget))
        assertEquals("payments", AdminDeepLink.targetOf("أُلغي تحويل مقبول"))
        assertEquals("drivers", AdminDeepLink.targetOf("سائق سبّاق عنده متوقف منذ ساعات"))
        assertEquals(HomeTarget.StuckDrivers, AdminDeepLink.targetFor("drivers"))
    }

    @Test fun the_page_follows_the_server_kinds() {
        // The server's private.admin_notice_categories() and «other», in order.
        assertEquals(listOf("autoheal", "engine", "payments", "support", "drivers", "system", "agents", "other"), AdminAlerts.CATEGORIES)
        // The latest server list (0210 added the agents' notices).
        val migration = listOf(java.io.File("supabase/migrations/0210_marketing_agents.sql"), java.io.File("../supabase/migrations/0210_marketing_agents.sql"))
            .first { it.exists() }.readText()
        assertTrue(migration.contains("array['autoheal', 'engine', 'payments', 'support', 'drivers', 'system', 'agents']"))
        assertEquals("agents", AdminDeepLink.targetOf("عمولة وكيل جديدة"))
        assertEquals(HomeTarget.Agents, AdminDeepLink.targetFor("agents"))
    }

    @Test fun ago_in_whole_units() {
        val now = Instant.parse("2026-12-03T12:00:00Z")
        assertEquals(0 to 5L, AdminAlerts.ago(now.minusSeconds(300), now))
        assertEquals(1 to 3L, AdminAlerts.ago(now.minusSeconds(3 * 3600), now))
        assertEquals(2 to 2L, AdminAlerts.ago(now.minusSeconds(2 * 86400), now))
        assertNull(AdminAlerts.ago(null, now))
    }
}
