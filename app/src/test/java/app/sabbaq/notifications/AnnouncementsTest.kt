package app.sabbaq.notifications

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The announcements board (0068): the phone's rules are the server's, and each announcement shows once. */
class AnnouncementsTest {
    private val sql = File("../supabase/migrations/0068_announcements.sql").readText()

    @Test fun the_icons_and_pages_are_the_servers() {
        val errors = sql.substringAfter("private.announcement_errors").substringBefore("end \$\$;")
        val icons = Regex("""p_icon, ''\) not in \(([^)]*)\)""").find(errors)!!.groupValues[1]
        assertEquals(Announcements.ICONS, Regex("'([a-z]+)'").findAll(icons).map { it.groupValues[1] }.toList())
        val pages = Regex("""v_url in \(([^)]*)\)""").find(errors)!!.groupValues[1]
        assertEquals(Announcements.APP_PAGES, Regex("'([a-z:]+)'").findAll(pages).map { it.groupValues[1] }.toList())
        assertTrue("three buttons", errors.contains("> 3") && Announcements.MAX_BUTTONS == 3)
        assertTrue("limits", errors.contains("between 1 and 80") && errors.contains("> 800") && errors.contains("between 1 and 30"))
    }

    @Test fun only_https_links_and_sabbaq_pages_open() {
        assertTrue(Announcements.validUrl("https://wa.me/966500000000"))
        assertTrue(Announcements.validUrl("https://sabbaq.app/offer?x=1"))
        assertTrue(Announcements.validUrl("app:account"))
        assertFalse(Announcements.validUrl("http://sabbaq.app"))
        assertFalse(Announcements.validUrl("javascript:alert(1)"))
        assertFalse(Announcements.validUrl("intent://scan/#Intent;end"))
        assertFalse(Announcements.validUrl("https://localhost"))
        assertFalse(Announcements.validUrl("app:wallet"))
        assertFalse(Announcements.validUrl("https://a.com/b c"))
    }

    @Test fun a_bad_announcement_is_dropped_never_shown_half() {
        val list = Announcements.parse("""[
            {"id":3,"title":"عرض","body":"خصم https://sabbaq.app","icon":"discount","buttons":[{"label":"اشترك","url":"app:account"}]},
            {"id":2,"title":"x","body":"","icon":"skull","buttons":[]},
            {"id":1,"title":"y","body":"","icon":"info","buttons":[{"label":"z","url":"javascript:x"}]},
            {"title":"no id"}]""")
        assertEquals(listOf(3L), list.map { it.id })
        assertEquals("app:account", list[0].buttons[0].url)
        assertEquals(emptyList<Announcement>(), Announcements.parse("not json"))
    }

    @Test fun the_newest_unseen_one_shows_and_a_seen_one_never_again() {
        val a = Announcement(5, "a", "", "campaign", emptyList())
        val b = Announcement(4, "b", "", "campaign", emptyList())
        assertEquals(5L, Announcements.next(listOf(a, b), emptySet())?.id)
        assertEquals(4L, Announcements.next(listOf(a, b), setOf(5L))?.id)
        assertNull(Announcements.next(listOf(a, b), setOf(4L, 5L)))
    }

    @Test fun the_editor_reports_what_the_server_would_refuse() {
        assertEquals("bad_title", Announcements.error("  ", "", "campaign", emptyList()))
        assertEquals("bad_icon", Announcements.error("t", "", "skull", emptyList()))
        assertEquals("bad_buttons", Announcements.error("t", "", "gift", List(4) { AnnouncementButton("x", "app:account") }))
        assertEquals("bad_button_label", Announcements.error("t", "", "gift", listOf(AnnouncementButton(" ", "app:account"))))
        assertEquals("bad_button_url", Announcements.error("t", "", "gift", listOf(AnnouncementButton("x", "http://a.com"))))
        assertNull(Announcements.error("t", "b".repeat(800), "gift", listOf(AnnouncementButton("x", "https://a.com"))))
        assertEquals("bad_body", Announcements.error("t", "b".repeat(801), "gift", emptyList()))
    }
}
